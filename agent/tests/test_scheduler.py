import asyncio
import sqlite3
import tempfile
import unittest
from contextlib import closing
from datetime import UTC, date, datetime, time
from pathlib import Path
from unittest.mock import patch
from zoneinfo import ZoneInfo

from agent.__main__ import main
from agent.config import Settings
from agent.scheduler import next_slot, run_daily, scheduled_at
from agent.writes import WriteJournal, analysis_lock


class CalendarTests(unittest.TestCase):
    def test_next_slot_and_timezone(self):
        now = datetime(2026, 12, 4, 5, 59, tzinfo=UTC)
        self.assertEqual(next_slot(now, time(8), ZoneInfo("Europe/Bucharest")),
                         datetime(2026, 12, 4, 6, tzinfo=UTC))
        self.assertEqual(next_slot(now, time(8), ZoneInfo("America/New_York")),
                         datetime(2026, 12, 4, 13, tzinfo=UTC))

    def test_spring_gap_and_fall_overlap(self):
        zone = ZoneInfo("Europe/Bucharest")
        self.assertEqual(scheduled_at(date(2026, 3, 29), time(3, 30), zone),
                         datetime(2026, 3, 29, 1, tzinfo=UTC))
        first = datetime(2026, 10, 25, 0, 30, tzinfo=UTC)
        self.assertEqual(scheduled_at(date(2026, 10, 25), time(3, 30), zone), first)
        self.assertEqual(next_slot(first, time(3, 30), zone),
                         datetime(2026, 10, 26, 1, 30, tzinfo=UTC))


class SchedulerTests(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.path = Path(directory.name) / "journal.sqlite3"
        self.settings = Settings(journal_path=self.path)
        self.stop = asyncio.Event()
        self.calls = []
        self.current = datetime(2026, 12, 4, 6, tzinfo=UTC)

    def now(self):
        return self.current

    def rows(self):
        with closing(sqlite3.connect(self.path)) as db:
            return db.execute("SELECT local_date, mode, state FROM daily_runs ORDER BY local_date").fetchall()

    async def tick(self, analyze=None, wait=None):
        self.stop.clear()

        async def sample(now):
            self.calls.append(now)
            return 0

        async def finish(stop, seconds):
            self.assertGreater(seconds, 0)
            stop.set()

        await run_daily(self.settings, False, analyze or sample, self.stop,
                        now=self.now, wait=wait or finish)

    async def test_restart_before_and_after_schedule(self):
        self.current = self.current.replace(hour=5)
        await self.tick()
        self.assertEqual(self.calls, [])
        self.current = self.current.replace(hour=6, minute=45)
        await self.tick()
        await self.tick()
        self.assertEqual(self.calls, [self.current])
        self.assertEqual(self.rows(), [("2026-12-04", "dry-run", "complete")])

    async def test_missed_days_are_not_backfilled_and_failure_is_not_retried(self):
        await self.tick()
        self.current = self.current.replace(day=7)
        async def failure(now):
            self.calls.append(now)
            return 1
        await self.tick(analyze=failure)
        await self.tick()
        self.assertEqual([x.day for x in self.calls], [4, 7])
        self.assertEqual(self.rows(), [("2026-12-04", "dry-run", "complete"), ("2026-12-07", "dry-run", "failed")])

    async def test_stop_cancels_analysis_and_prevents_replay(self):
        entered = asyncio.Event()
        cancelled = asyncio.Event()

        async def running(now):
            entered.set()
            try:
                await asyncio.Future()
            finally:
                cancelled.set()

        task = asyncio.create_task(self.tick(analyze=running))
        await entered.wait()
        self.stop.set()
        await task
        self.assertTrue(cancelled.is_set())
        await self.tick()
        self.assertEqual(self.calls, [])
        self.assertEqual(self.rows(), [("2026-12-04", "dry-run", "interrupted")])

    async def test_lock_excludes_another_run_then_allows_a_claim(self):
        with analysis_lock(self.path) as acquired:
            self.assertTrue(acquired)
            await self.tick()
            self.assertEqual(self.calls, [])
        await self.tick()
        self.assertEqual(self.calls, [self.current])

    async def test_stops_while_waiting_for_future_slot(self):
        self.current = self.current.replace(hour=5)
        waiting = asyncio.Event()

        async def wait(stop, seconds):
            waiting.set()
            await stop.wait()

        task = asyncio.create_task(self.tick(wait=wait))
        await waiting.wait()
        self.stop.set()
        await task
        self.assertEqual(self.calls, [])

    async def test_restart_after_hard_stop_keeps_started_claim(self):
        day = date(2026, 12, 4)
        journal = WriteJournal(self.path)
        self.assertTrue(journal.claim_day(day, self.current, self.current, "execute"))
        await self.tick()
        self.assertEqual(self.calls, [])
        self.assertEqual(self.rows(), [("2026-12-04", "execute", "started")])


class ScheduledCliTests(unittest.TestCase):
    def test_openrouter_without_key_returns_sanitized_configuration_error(self):
        with patch.dict("os.environ", {"LLM_PROVIDER": "openrouter"}, clear=True):
            with self.assertLogs(level="ERROR") as logged, patch("agent.__main__.serve") as serve:
                self.assertEqual(main(["--schedule"]), 2)
            self.assertIn("LLM_API_KEY", logged.output[0])
            serve.assert_not_called()

    def test_mock_scheduled_execute_rejected_before_start(self):
        with patch.dict("os.environ", {"LLM_PROVIDER": "mock"}, clear=True):
            with patch("agent.__main__.serve") as serve:
                self.assertEqual(main(["--schedule", "--execute"]), 2)
                serve.assert_not_called()

    def test_schedule_defaults_to_dry_run(self):
        with patch.dict("os.environ", {"LLM_PROVIDER": "mock"}, clear=True):
            with patch("agent.__main__.serve", return_value=0) as serve:
                self.assertEqual(main(["--schedule"]), 0)
                self.assertTrue(serve.call_args.kwargs["schedule"])
                self.assertFalse(serve.call_args.kwargs["execute"])
