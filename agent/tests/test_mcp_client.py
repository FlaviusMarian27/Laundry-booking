import asyncio
import unittest
from datetime import UTC, datetime
from unittest.mock import AsyncMock, Mock, patch

from mcp.types import CallToolResult, ListToolsResult, TextContent, Tool

from agent.mcp_client import McpReadError, McpReader, connect

SINCE = datetime(2026, 12, 3, tzinfo=UTC)


def tool(name, required=(), result=None):
    properties = {key: {"type": "string"} for key in required}
    output = {"type": "object", "properties": {result: {"type": "array"}}} if result else None
    return Tool(name=name, input_schema={"type": "object", "properties": properties,
                                         "required": list(required)}, output_schema=output)


class McpTests(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        self.client = Mock(call_tool=AsyncMock(), list_tools=AsyncMock())
        self.reader = McpReader(self.client)
        self.client.list_tools.return_value = ListToolsResult(tools=[
            tool("ping"), tool("get_device_errors", ("since", "building"), "deviceErrors"),
            tool("get_noshows", ("since",), "noShows"), tool("propose_penalty"),
        ])

    async def test_session_and_structured_reads(self):
        self.client.call_tool.side_effect = [
            CallToolResult(content=[TextContent(type="text", text="pong")]),
            CallToolResult(content=[], structured_content={"deviceErrors": []}),
            CallToolResult(content=[], structured_content={"noShows": []}),
        ]
        context = AsyncMock()
        context.__aenter__.return_value = self.client
        with patch("agent.mcp_client.Client", return_value=context):
            async with connect("http://127.0.0.1:8083/mcp") as reader:
                self.assertEqual(await reader.faults(SINCE, "A"), [])
                self.assertEqual(await reader.no_shows(SINCE), [])
        context.__aexit__.assert_awaited_once()
        self.assertEqual([call.args[0] for call in self.client.call_tool.await_args_list],
                         ["ping", "get_device_errors", "get_noshows"])

    async def test_contract_mismatch(self):
        self.client.call_tool.return_value = CallToolResult(
            content=[TextContent(type="text", text="pong")])
        self.client.list_tools.return_value.tools[1] = tool("get_device_errors", ("since",))
        with self.assertRaisesRegex(McpReadError, "^MCP_INCOMPATIBLE_TOOLS$"):
            await self.reader.verify()

    async def test_readiness_and_sanitized_tool_errors(self):
        for message, code in [
            ("READ_MODEL_NOT_READY: sensitive backend message", "READ_MODEL_NOT_READY"),
            ("Internal: sensitive backend message", "MCP_TOOL_ERROR"),
        ]:
            with self.subTest(code=code):
                self.client.call_tool.return_value = CallToolResult(
                    is_error=True, content=[TextContent(type="text", text=message)])
                with self.assertRaisesRegex(McpReadError, f"^{code}$"):
                    await self.reader.no_shows(SINCE)

    async def test_invalid_payload_and_transport_failure(self):
        self.client.call_tool.return_value = CallToolResult(content=[], structured_content={
            "noShows": [{"bookingId": "123", "userId": 2, "noShowAt": "2026-12-03T08:00:00Z"}],
        })
        with self.assertRaisesRegex(McpReadError, "^MCP_INVALID_RESPONSE$"):
            await self.reader.no_shows(SINCE)
        self.client.call_tool.side_effect = OSError("sensitive URL")
        with self.assertRaisesRegex(McpReadError, "^MCP_PROTOCOL_OR_TRANSPORT_ERROR$"):
            await self.reader.no_shows(SINCE)

    async def test_request_timeout(self):
        async def stall(*args):
            await asyncio.Event().wait()

        self.client.call_tool.side_effect = stall
        with patch("agent.mcp_client.TIMEOUT_SECONDS", 0.01):
            with self.assertRaisesRegex(McpReadError, "^MCP_TIMEOUT$"):
                await self.reader.no_shows(SINCE)
