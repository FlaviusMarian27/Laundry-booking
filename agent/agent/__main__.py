import argparse
import asyncio
import json
import logging
import signal
import sqlite3
from dataclasses import asdict
from datetime import UTC, datetime

import httpx2
from pydantic import ValidationError

from .config import Settings
from .mcp_client import McpReadError, connect
from .openrouter import OpenRouterProvider
from .providers import DecisionProvider, MockProvider
from .scheduler import run_daily, until_stopped
from .workflow import RunReport, analyze, previous_day
from .writes import analysis_lock, execute_proposals


async def run(settings: Settings, provider: DecisionProvider, *, execute: bool = False,
              now: datetime | None = None) -> RunReport:
    window = previous_day(now or datetime.now(UTC), settings.timezone)
    mode = "execute" if execute else "dry-run"
    label = "OpenRouter" if settings.llm_provider == "openrouter" else "mock (simulation)"
    report = RunReport(window, mode=mode, provider=label)
    if execute and settings.llm_provider != "openrouter":
        report.rejections.append("EXECUTE_REQUIRES_OPENROUTER")
        return report
    try:
        async with connect(str(settings.mcp_url), writes=execute) as reader:
            report = await analyze(reader, provider, settings, window)
            report.mode = mode
            report.provider = label
            if execute:
                await execute_proposals(report, reader, settings.journal_path)
    except McpReadError as error:
        report.rejections.append(str(error))
    return report


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Review Laundry Booking candidates")
    modes = parser.add_mutually_exclusive_group()
    modes.add_argument("--dry-run", action="store_true", help="Preview proposals (default)")
    modes.add_argument("--execute", action="store_true", help="Submit validated proposals to MCP")
    parser.add_argument("--schedule", action="store_true", help="Run daily at the configured local time")
    args = parser.parse_args(argv)
    logging.basicConfig(level=logging.INFO, format="%(levelname)s %(message)s")
    for name in ("mcp", "httpx2", "httpx", "httpcore"):
        logging.getLogger(name).setLevel(logging.CRITICAL + 1)
    try:
        settings = Settings.from_env()
    except ValidationError as error:
        failures = ", ".join(sorted({
            str(item["loc"][0]) if item["loc"] else "OpenRouter settings (LLM_MODEL, LLM_API_KEY)"
            for item in error.errors(include_input=False)
        }))
        logging.error("Invalid configuration fields: %s", failures)
        return 2
    if args.execute and settings.llm_provider == "mock":
        logging.error("EXECUTE_REQUIRES_OPENROUTER")
        return 2
    try:
        return asyncio.run(serve(settings, schedule=args.schedule, execute=args.execute))
    except (OSError, sqlite3.Error):
        logging.error("AGENT_STATE_UNAVAILABLE")
        return 1


async def serve(settings: Settings, *, schedule: bool, execute: bool) -> int:
    stop = asyncio.Event()
    loop = asyncio.get_running_loop()
    previous_handlers = {}

    def request_shutdown(signum, frame):
        loop.call_soon_threadsafe(stop.set)

    async def analyze_at(now: datetime) -> int:
        with httpx2.Client(trust_env=False, transport=httpx2.HTTPTransport(retries=0)) as client:
            provider = OpenRouterProvider(settings, client) if settings.llm_provider == "openrouter" else MockProvider()
            report = await run(settings, provider, execute=execute, now=now)
        return report_result(report)

    try:
        for event in (signal.SIGINT, signal.SIGTERM):
            previous_handlers[event] = signal.signal(event, request_shutdown)
        if schedule:
            await run_daily(settings, execute, analyze_at, stop)
            return 0
        with analysis_lock(settings.journal_path) as acquired:
            if not acquired:
                logging.error("ANALYSIS_ALREADY_ACTIVE")
                return 1
            result = await until_stopped(analyze_at(datetime.now(UTC)), stop)
            return 130 if result is None else result
    finally:
        for event, previous in previous_handlers.items():
            signal.signal(event, previous)


def report_result(report: RunReport) -> int:
    logging.info("Mode %s, analysis %s, provider %s", report.mode, report.analysis_status, report.provider)
    print(render_report(report), flush=True)
    return 0 if (report.analysis_status == "complete" and not report.rejections
                 and all(result["status"] == "confirmed" for result in report.write_results)) else 1


def render_report(report: RunReport) -> str:
    data = asdict(report)
    data["provider_decisions"] = [decision.model_dump() for decision in report.provider_decisions]
    return json.dumps(data, default=lambda value: value.isoformat(), indent=2)


if __name__ == "__main__":
    raise SystemExit(main())
