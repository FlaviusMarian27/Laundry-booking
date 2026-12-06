import asyncio
import sqlite3
import tempfile
import unittest
from contextlib import asynccontextmanager, closing
from pathlib import Path
from unittest.mock import AsyncMock, patch

import httpx2
from mcp.types import CallToolResult, TextContent

from agent.__main__ import main, run
from agent.config import Settings
from agent.mcp_client import McpReader, ProposalConfirmation, ProposalWriteError
from agent.openrouter import OpenRouterProvider
from agent.policy import Proposal
from agent.workflow import RunReport
from agent.writes import WriteJournal, execute_proposals
import test_mcp_client
import test_openrouter
from test_policy import fault
from test_workflow import Reader, WINDOW

MAINT = Proposal("MAINTENANCE", 1, "Two faults", "LOW")
PENALTY = Proposal("PENALTY", 2, "Two no-shows", None)


def confirmation(proposal):
    return {"proposalId": 10, "kind": proposal.kind, "targetId": proposal.target_id, "reason": proposal.reason,
            "severity": proposal.severity or "MEDIUM", "status": "PENDING", "createdAt": "2026-12-03T08:00:00Z"}


class WriteTests(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.path = Path(temporary.name) / "writes.sqlite3"

    def report(self, **kw):
        return RunReport(WINDOW, proposed_actions=[MAINT, PENALTY],
                         **({"mode": "execute", "analysis_status": "complete"} | kw))

    async def test_complete_mode_only(self):
        writer = AsyncMock()
        await execute_proposals(self.report(mode="dry-run"), writer, self.path)
        await execute_proposals(self.report(analysis_status="incomplete"), writer, self.path)
        writer.submit.assert_not_awaited()
        self.assertFalse(self.path.exists())

    async def test_uncertain_stops_run_and_blocks_target_after_restart(self):
        writer = AsyncMock()
        writer.submit.side_effect = ProposalWriteError("MCP_TIMEOUT", uncertain=True)
        report = self.report()
        await execute_proposals(report, writer, self.path)
        writer.submit.assert_awaited_once_with(MAINT)
        self.assertEqual(report.write_results[0]["status"], "uncertain")
        report = self.report()
        writer.reset_mock(side_effect=True)
        writer.submit.return_value = ProposalConfirmation.model_validate(confirmation(PENALTY))
        await execute_proposals(report, writer, self.path)
        writer.submit.assert_awaited_once_with(PENALTY)
        self.assertEqual([r["status"] for r in report.write_results], ["blocked", "confirmed"])

    async def test_started_before_interruption_blocks_after_restart(self):
        writer = AsyncMock()
        writer.submit.side_effect = asyncio.CancelledError
        with self.assertRaises(asyncio.CancelledError):
            await execute_proposals(self.report(), writer, self.path)
        self.assertIsNone(WriteJournal(self.path).begin(MAINT))
        with closing(sqlite3.connect(self.path)) as db:
            self.assertEqual(db.execute("SELECT state FROM operations").fetchone(), ("started",))

    async def test_duplicates_and_confirmed_proposal(self):
        for code in ("LOCAL_PENDING_PROPOSAL", "PROPOSAL_CONFLICT"):
            with self.subTest(code=code):
                writer = AsyncMock()
                writer.submit.side_effect = [ProposalWriteError(code, uncertain=False),
                                             ProposalConfirmation.model_validate(confirmation(PENALTY))]
                report = self.report()
                await execute_proposals(report, writer, self.path)
                self.assertEqual(writer.submit.await_count, 2)
                self.assertEqual([x["status"] for x in report.write_results], ["rejected", "confirmed"])

    async def test_openrouter_http_dry_run_never_submits(self):
        fixture = test_openrouter.OpenRouterTests()
        fixture.setUp()
        cfg = fixture.settings.model_copy(update={"journal_path": self.path})
        reader = Reader({"A": [fault(1, 120333), fault(2, 120333)]})
        reader.submit = AsyncMock()

        @asynccontextmanager
        async def connection(url, *, writes):
            self.assertFalse(writes)
            yield reader

        with patch("agent.__main__.connect", connection), httpx2.Client(
            transport=httpx2.MockTransport(fixture.request)
        ) as client:
            report = await run(cfg, OpenRouterProvider(cfg, client), now=WINDOW.end)
        self.assertEqual(report.analysis_status, "complete")
        self.assertEqual(report.proposed_actions[0].target_id, 120333)
        self.assertNotIn(b"120333", fixture.requests[-1].content)
        self.assertEqual(report.write_results, [])
        reader.submit.assert_not_awaited()
        self.assertFalse(self.path.exists())

    def test_cli_guards(self):
        with patch.dict("os.environ", {"LLM_PROVIDER": "mock"}, clear=True):
            self.assertEqual(main(["--execute"]), 2)
            with self.assertRaises(SystemExit) as result:
                main(["--execute", "--dry-run"])
            self.assertEqual(result.exception.code, 2)


class McpWriteTests(unittest.IsolatedAsyncioTestCase):
    async def reader(self):
        fixture = test_mcp_client.McpTests()
        fixture.setUp()
        proposals = ["proposalId", "kind", "targetId", "reason", "severity", "status", "createdAt"]
        for name, args in [("propose_maintenance", ("device_id", "reason", "severity")),
                           ("propose_penalty", ("user_id", "reason"))]:
            spec = test_mcp_client.tool(name, args, "unused")
            props = spec.input_schema["properties"]
            props[args[0]]["type"] = "integer"
            if "severity" in props:
                props["severity"]["enum"] = ["LOW", "MEDIUM", "HIGH"]
            spec.output_schema["properties"] = dict.fromkeys(proposals, {})
            fixture.client.list_tools.return_value.tools = [
                existing for existing in fixture.client.list_tools.return_value.tools if existing.name != name
            ] + [spec]
        fixture.client.call_tool.return_value = CallToolResult(content=[TextContent(type="text", text="pong")])
        reader = McpReader(fixture.client, writes=True)
        await reader.verify()
        fixture.client.call_tool.reset_mock()
        return reader, fixture.client

    async def test_confirmation_and_penalty_request(self):
        reader, client = await self.reader()
        client.call_tool.return_value = CallToolResult(content=[], structured_content=confirmation(PENALTY))
        result = await reader.submit(PENALTY)
        self.assertEqual((result.proposal_id, result.status), (10, "PENDING"))
        client.call_tool.assert_awaited_once_with("propose_penalty", {"user_id": 2, "reason": "Two no-shows"})

    async def test_invalid_missing_mismatched_confirmation_is_uncertain(self):
        reader, client = await self.reader()
        for data in (None, confirmation(MAINT) | {"targetId": 3}, confirmation(MAINT) | {"status": "APPROVED"}):
            with self.subTest(data=data):
                client.call_tool.reset_mock()
                client.call_tool.return_value = CallToolResult(content=[], structured_content=data)
                with self.assertRaises(ProposalWriteError) as error:
                    await reader.submit(MAINT)
                self.assertTrue(error.exception.uncertain)
                client.call_tool.assert_awaited_once()

    async def test_error_codes_and_disconnected_write(self):
        reader, client = await self.reader()
        for code, uncertain in [("LOCAL_PENDING_PROPOSAL", False), ("PROPOSAL_CONFLICT", False),
                                ("PROPOSAL_OUTCOME_UNCERTAIN", True)]:
            client.call_tool.reset_mock()
            client.call_tool.return_value = CallToolResult(
                is_error=True, content=[TextContent(type="text", text=f"{code}: do not log this")])
            with self.assertRaisesRegex(ProposalWriteError, f"^{code}$") as error:
                await reader.submit(MAINT)
            self.assertEqual(error.exception.uncertain, uncertain)
            client.call_tool.assert_awaited_once()
        client.call_tool.reset_mock()
        client.call_tool.side_effect = OSError("disconnected")
        with self.assertRaises(ProposalWriteError) as error:
            await reader.submit(MAINT)
        self.assertTrue(error.exception.uncertain)
        client.call_tool.assert_awaited_once()

    async def test_unverified_client_refuses_write(self):
        client = AsyncMock()
        with self.assertRaisesRegex(ProposalWriteError, "^MCP_WRITES_DISABLED$"):
            await McpReader(client).submit(MAINT)
        client.call_tool.assert_not_awaited()
