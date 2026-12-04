import json
import unittest
from datetime import UTC, datetime
from unittest.mock import Mock

from agent.__main__ import render_report
from agent.config import Settings
from agent.mcp_client import McpReadError
from agent.providers import MockProvider
from agent.workflow import analyze, previous_day
from test_policy import fault, no_show

WINDOW = previous_day(datetime(2026, 12, 4, 12, tzinfo=UTC), "Europe/Bucharest")


class Reader:
    def __init__(self, buildings=None, no_shows=()):
        self.buildings = buildings or {}
        self.records = no_shows
        self.calls = []

    async def faults(self, since, building):
        self.calls.append(("get_device_errors", since, building))
        records = self.buildings.get(building, [])
        if isinstance(records, Exception):
            raise records
        return records

    async def no_shows(self, since):
        self.calls.append(("get_noshows", since))
        return self.records


class WorkflowTests(unittest.IsolatedAsyncioTestCase):
    async def test_dedup_bounds_privacy_and_dry_run(self):
        start, end = WINDOW.start.isoformat(), WINDOW.end.isoformat()
        reader = Reader({"A": [fault(1, 123456, start), fault(2, 123456), fault(3, 123456, end)],
                         "B": [fault(1, 123456, start)]},
                        [no_show(1, 654321), no_show(1, 654321), no_show(2, 654321)])
        provider = Mock(wraps=MockProvider())
        report = await analyze(reader, provider, Settings(), WINDOW)
        self.assertEqual(reader.calls, [("get_device_errors", WINDOW.start, "A"),
                                       ("get_device_errors", WINDOW.start, "B"),
                                       ("get_noshows", WINDOW.start)])
        self.assertEqual((report.faults, report.no_shows, report.eligible_candidates), (2, 2, 2))
        payloads = [x.model_dump() for x in provider.decide.call_args.args[0]]
        for payload in payloads:
            self.assertEqual(set(payload), {"ref", "kind", "event_count", "max_severity"})
        for sensitive in ("123456", "654321", "Untrusted fault text"):
            self.assertNotIn(sensitive, json.dumps(payloads))
        output = json.loads(render_report(report))
        self.assertEqual(output["analysis_status"], "complete")
        self.assertEqual(output["mode"], "dry-run")
        self.assertEqual(set(p["target_id"] for p in output["proposed_actions"]), {123456, 654321})

    async def test_partial_read_or_conflicting_id_fails_closed(self):
        for second in (McpReadError("READ_MODEL_NOT_READY"), [fault(1, 88)]):
            provider = Mock()
            reader = Reader({"A": [fault(1), fault(2)], "B": second})
            report = await analyze(reader, provider, Settings(), WINDOW)
            self.assertEqual(report.analysis_status, "incomplete")
            self.assertEqual(len(reader.calls), 3)
            self.assertEqual(report.proposed_actions, [])
            provider.decide.assert_not_called()

    async def test_no_candidates_and_mock_may_omit(self):
        provider = Mock(wraps=MockProvider(frozenset()))
        report = await analyze(Reader(), provider, Settings(), WINDOW)
        provider.decide.assert_not_called()
        self.assertEqual(report.analysis_status, "complete")
        report = await analyze(Reader({"A": [fault(1), fault(2)]}), provider, Settings(), WINDOW)
        self.assertEqual(report.omitted_candidates, 1)
        self.assertEqual(report.proposed_actions, [])

    async def test_call_budget_and_proposal_budget(self):
        faults = [fault(target * 2 + i, target) for target in range(1, 52) for i in range(2)]
        provider = Mock(wraps=MockProvider())
        reader = Reader({"A": faults})
        report = await analyze(reader, provider, Settings(max_llm_calls=1), WINDOW)
        self.assertEqual(report.rejections, ["provider_call_limit_exceeded"])
        provider.decide.assert_not_called()
        report = await analyze(reader, provider, Settings(), WINDOW)
        self.assertEqual(len(report.proposed_actions), 5)
        self.assertEqual(report.provider_calls, 1)

    async def test_invalid_provider_cannot_emit_proposals(self):
        for payload, code in [
            ({"proposals": [{"ref": "unknown", "severity": "LOW"}]}, "unknown_candidate"),
            ({"proposals": [{"ref": "candidate_1", "severity": "HIGH"}]}, "invalid_provider_response"),
        ]:
            with self.subTest(code=code):
                provider = Mock()
                provider.decide.return_value = payload
                report = await analyze(Reader({"A": [fault(1), fault(2)]}), provider, Settings(), WINDOW)
                self.assertEqual(report.analysis_status, "incomplete")
                self.assertEqual(report.proposed_actions, [])
                self.assertEqual(report.rejections, [code])
