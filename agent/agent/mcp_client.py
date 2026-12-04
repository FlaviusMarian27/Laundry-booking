import asyncio
from collections.abc import AsyncIterator, Awaitable
from contextlib import AsyncExitStack, asynccontextmanager
from datetime import datetime
from typing import TypeVar

from mcp import Client
from mcp.types import CallToolResult, TextContent, Tool
from pydantic import ValidationError

from .models import Fault, FaultsResult, NoShow, NoShowsResult

T = TypeVar("T")
TIMEOUT_SECONDS = 10
READ_CONTRACTS = {
    "get_device_errors": ({"since", "building"}, "deviceErrors"),
    "get_noshows": ({"since"}, "noShows"),
}


class McpReadError(Exception):
    """A fixed error code safe for logs and the dry-run report."""


async def _request(operation: Awaitable[T]) -> T:
    try:
        async with asyncio.timeout(TIMEOUT_SECONDS):
            return await operation
    except TimeoutError:
        raise McpReadError("MCP_TIMEOUT") from None
    except Exception:
        raise McpReadError("MCP_PROTOCOL_OR_TRANSPORT_ERROR") from None


def _check_contract(tools: dict[str, Tool]) -> None:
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
    except (KeyError, TypeError, ValueError):
        raise McpReadError("MCP_INCOMPATIBLE_TOOLS") from None


def _check_error(result: CallToolResult) -> None:
    if result.is_error:
        if any(isinstance(item, TextContent) and "READ_MODEL_NOT_READY:" in item.text
               for item in result.content):
            raise McpReadError("READ_MODEL_NOT_READY")
        raise McpReadError("MCP_TOOL_ERROR")


class McpReader:
    def __init__(self, client: Client):
        self._client = client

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
                _check_contract(tools)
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


@asynccontextmanager
async def connect(url: str) -> AsyncIterator[McpReader]:
    try:
        async with AsyncExitStack() as stack:
            client = await _request(stack.enter_async_context(Client(url)))
            reader = McpReader(client)
            await reader.verify()
            yield reader
    except McpReadError:
        raise
    except Exception:
        raise McpReadError("MCP_SESSION_ERROR") from None
