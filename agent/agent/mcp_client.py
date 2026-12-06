import asyncio
from collections.abc import AsyncIterator, Awaitable
from contextlib import AsyncExitStack, asynccontextmanager
from datetime import datetime
from typing import Literal, TypeVar

from mcp import Client
from mcp.types import CallToolResult, TextContent, Tool
from pydantic import BaseModel, Field, ValidationError

from .models import Fault, FaultsResult, Kind, NoShow, NoShowsResult, Severity, TargetId, WireTimestamp
from .policy import Proposal

T = TypeVar("T")
TIMEOUT_SECONDS = 10
READ_CONTRACTS = {
    "get_device_errors": ({"since", "building"}, "deviceErrors"),
    "get_noshows": ({"since"}, "noShows"),
}
WRITE_CONTRACTS = {
    "propose_maintenance": {"device_id": "integer", "reason": "string", "severity": "string"},
    "propose_penalty": {"user_id": "integer", "reason": "string"},
}
KNOWN_REJECTIONS = (
    "LOCAL_PENDING_PROPOSAL", "PROPOSAL_CONFLICT", "READ_MODEL_NOT_READY",
    "TARGET_NOT_FOUND", "CORE_REQUEST_REJECTED", "INVALID_ARGUMENT",
)


class McpReadError(Exception):
    """A fixed error code safe for logs and the dry-run report."""


class ProposalWriteError(Exception):
    def __init__(self, code: str, *, uncertain: bool):
        super().__init__(code)
        self.uncertain = uncertain


class ProposalConfirmation(BaseModel):
    proposal_id: TargetId = Field(alias="proposalId")
    kind: Kind
    target_id: TargetId = Field(alias="targetId")
    reason: str = Field(strict=True)
    severity: Severity
    status: Literal["PENDING"]
    created_at: WireTimestamp = Field(alias="createdAt")


async def _request(operation: Awaitable[T]) -> T:
    try:
        async with asyncio.timeout(TIMEOUT_SECONDS):
            return await operation
    except TimeoutError:
        raise McpReadError("MCP_TIMEOUT") from None
    except Exception:
        raise McpReadError("MCP_PROTOCOL_OR_TRANSPORT_ERROR") from None


def _check_contract(tools: dict[str, Tool], *, writes: bool = False) -> None:
    try:
        ping = tools["ping"].input_schema
        if ping.get("type") != "object" or ping.get("properties") or ping.get("required"):
            raise ValueError
        for name, (arguments, field) in READ_CONTRACTS.items():
            tool = tools[name]
            schema = tool.input_schema
            properties = schema["properties"]
            if (
                schema["type"] != "object"
                or set(schema["required"]) != arguments
                or not all(properties[arg]["type"] == "string" for arg in arguments)
                or tool.output_schema["type"] != "object"
                or tool.output_schema["properties"][field]["type"] != "array"
            ):
                raise ValueError
        if writes:
            for name, arguments in WRITE_CONTRACTS.items():
                tool = tools[name]
                schema = tool.input_schema
                props = schema["properties"]
                output = tool.output_schema
                if (
                    schema["type"] != "object"
                    or set(schema["required"]) != arguments.keys()
                    or any(props[arg].get("type") != kind for arg, kind in arguments.items()
                           if arg != "severity")
                    or ("severity" in arguments
                        and not {"LOW", "MEDIUM"} <= set(props["severity"]["enum"]))
                    or output["type"] != "object"
                    or not {"proposalId", "kind", "targetId", "reason", "severity", "status",
                            "createdAt"} <= output["properties"].keys()
                ):
                    raise ValueError
    except (KeyError, TypeError, ValueError):
        raise McpReadError("MCP_INCOMPATIBLE_TOOLS") from None


def _check_error(result: CallToolResult) -> None:
    if result.is_error:
        if any(isinstance(item, TextContent) and "READ_MODEL_NOT_READY:" in item.text
               for item in result.content):
            raise McpReadError("READ_MODEL_NOT_READY")
        raise McpReadError("MCP_TOOL_ERROR")


class McpReader:
    def __init__(self, client: Client, *, writes: bool = False):
        self._client = client
        self._writes_enabled = writes
        self._write_verified = False

    async def verify(self) -> None:
        ping = await _request(self._client.call_tool("ping", {}))
        _check_error(ping)
        if not any(isinstance(item, TextContent) and item.text.strip() for item in ping.content):
            raise McpReadError("MCP_INVALID_RESPONSE")
        tools = {}
        cursor = None
        visited = set()
        for _ in range(10):
            page = await _request(self._client.list_tools(cursor=cursor))
            for tool in page.tools:
                if tool.name in tools:
                    raise McpReadError("MCP_INCOMPATIBLE_TOOLS")
                tools[tool.name] = tool
            cursor = page.next_cursor
            if cursor is None:
                _check_contract(tools, writes=self._writes_enabled)
                self._write_verified = self._writes_enabled
                return
            if cursor in visited:
                break
            visited.add(cursor)
        raise McpReadError("MCP_INVALID_TOOL_LIST")

    async def faults(self, since: datetime, building: str) -> list[Fault]:
        result = await _request(self._client.call_tool(
            "get_device_errors", {"since": since.isoformat(), "building": building},
        ))
        _check_error(result)
        try:
            return FaultsResult.model_validate(result.structured_content).faults
        except ValidationError:
            raise McpReadError("MCP_INVALID_RESPONSE") from None

    async def no_shows(self, since: datetime) -> list[NoShow]:
        result = await _request(self._client.call_tool("get_noshows", {"since": since.isoformat()}))
        _check_error(result)
        try:
            return NoShowsResult.model_validate(result.structured_content).no_shows
        except ValidationError:
            raise McpReadError("MCP_INVALID_RESPONSE") from None

    async def submit(self, proposal: Proposal) -> ProposalConfirmation:
        if not self._write_verified:
            raise ProposalWriteError("MCP_WRITES_DISABLED", uncertain=False)
        args = {"reason": proposal.reason}
        if proposal.kind == "MAINTENANCE":
            tool = "propose_maintenance"
            args.update(device_id=proposal.target_id, severity=proposal.severity)
        else:
            tool = "propose_penalty"
            args["user_id"] = proposal.target_id
        try:
            result = await _request(self._client.call_tool(tool, args))
        except McpReadError as error:
            raise ProposalWriteError(str(error), uncertain=True) from None
        if result.is_error:
            for code in (*KNOWN_REJECTIONS, "PROPOSAL_OUTCOME_UNCERTAIN",
                         "CORE_SERVICE_INVALID_RESPONSE", "CORE_SERVICE_UNAVAILABLE"):
                if any(isinstance(item, TextContent) and f"{code}:" in item.text
                       for item in result.content):
                    raise ProposalWriteError(code, uncertain=code not in KNOWN_REJECTIONS)
            raise ProposalWriteError("MCP_UNCONFIRMED_PROPOSAL", uncertain=True)
        try:
            confirmed = ProposalConfirmation.model_validate(result.structured_content)
            if (confirmed.kind != proposal.kind or confirmed.target_id != proposal.target_id
                    or confirmed.reason != proposal.reason
                    or confirmed.severity != (proposal.severity or "MEDIUM")):
                raise ValueError
            return confirmed
        except ValueError:
            raise ProposalWriteError("MCP_INVALID_PROPOSAL_CONFIRMATION", uncertain=True) from None


@asynccontextmanager
async def connect(url: str, *, writes: bool = False) -> AsyncIterator[McpReader]:
    try:
        async with AsyncExitStack() as stack:
            client = await _request(stack.enter_async_context(Client(url, input_required_max_rounds=0)))
            reader = McpReader(client, writes=writes)
            await reader.verify()
            yield reader
    except McpReadError:
        raise
    except Exception:
        raise McpReadError("MCP_SESSION_ERROR") from None
