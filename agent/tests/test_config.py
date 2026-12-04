import unittest
from datetime import UTC, datetime, timedelta

from pydantic import ValidationError

from agent.config import Settings
from agent.workflow import previous_day


class ConfigTests(unittest.TestCase):
    def test_defaults_and_overrides(self):
        defaults = Settings.from_env({})
        self.assertEqual(defaults.buildings, ("A", "B"))
        self.assertIsNone(defaults.llm_api_key)
        self.assertEqual(defaults.llm_provider, "mock")
        cfg = Settings.from_env({"AGENT_BUILDINGS": " North , South ", "AGENT_MAX_PROPOSALS": "2",
                                 "LLM_API_KEY": "test-key", "LLM_MODEL": "custom:free"})
        self.assertEqual(cfg.buildings, ("North", "South"))
        self.assertEqual(cfg.max_proposals, 2)
        self.assertEqual(cfg.llm_model, "custom:free")
        self.assertNotIn("test-key", repr(cfg))
        self.assertNotIn("llm_api_key", cfg.model_dump())

    def test_invalid_configuration(self):
        for key, value in {
            "MCP_URL": "http://name:password@localhost/mcp",
            "LLM_PROVIDER": "openrouter",
            "LLM_MODEL": " ",
            "AGENT_BUILDINGS": "A,a",
            "AGENT_TIMEZONE": "not-a-zone",
            "AGENT_RUN_TIME": "25:00",
            "AGENT_FAULT_THRESHOLD": "1",
            "AGENT_NOSHOW_THRESHOLD": "abc",
            "AGENT_MAX_PROPOSALS": "6",
            "AGENT_MAX_LLM_CALLS": "4",
        }.items():
            with self.subTest(key=key), self.assertRaises(ValidationError):
                Settings.from_env({key: value})


class WindowTests(unittest.TestCase):
    def test_normal_day_and_boundaries(self):
        window = previous_day(datetime(2026, 12, 4, 12, tzinfo=UTC), "Europe/Bucharest")
        self.assertEqual(window.start, datetime(2026, 12, 2, 22, tzinfo=UTC))
        self.assertEqual(window.end - window.start, timedelta(days=1))
        self.assertTrue(window.contains(window.start))
        self.assertFalse(window.contains(window.end))
        self.assertFalse(window.contains(window.start - timedelta(microseconds=1)))

    def test_dst(self):
        for month, day, hours in [(3, 30, 23), (10, 26, 25)]:
            with self.subTest(month=month):
                window = previous_day(datetime(2026, month, day, 9, tzinfo=UTC), "Europe/Bucharest")
                self.assertEqual(window.end - window.start, timedelta(hours=hours))
                self.assertIs(window.start.tzinfo, UTC)
