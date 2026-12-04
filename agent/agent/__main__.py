import argparse
import asyncio
import json
import logging
from dataclasses import asdict
from datetime import UTC, datetime

import httpx2
from pydantic import ValidationError

from .config import Settings
from .mcp_client import McpReadError, connect
from .openrouter import OpenRouterProvider
from .providers import DecisionProvider, MockProvider
from .workflow import RunReport, analyze, previous_day
from .writes import execute_proposals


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
    args = parser.parse_args(argv)
    logging.basicConfig(level=logging.INFO, format="%(levelname)s %(message)s")
    for name in ("mcp", "httpx2", "httpx", "httpcore"):
        logging.getLogger(name).setLevel(logging.CRITICAL + 1)
    try:
        settings = Settings.from_env()
    except ValidationError as error:
        failures = ", ".join(sorted({str(item["loc"][0]) for item in error.errors(include_input=False)}))
        logging.error("Invalid configuration fields: %s", failures)
        return 2
    if args.execute and settings.llm_provider == "mock":
        logging.error("EXECUTE_REQUIRES_OPENROUTER")
        return 2
    with httpx2.Client(trust_env=False, transport=httpx2.HTTPTransport(retries=0)) as client:
        provider = OpenRouterProvider(settings, client) if settings.llm_provider == "openrouter" else MockProvider()
        report = asyncio.run(run(settings, provider, execute=args.execute))
    logging.info("Mode %s, analysis %s, provider %s", report.mode, report.analysis_status, report.provider)
    print(render_report(report))
    return 0 if (report.analysis_status == "complete" and not report.rejections
                 and all(result["status"] == "confirmed" for result in report.write_results)) else 1


def render_report(report: RunReport) -> str:
    data = asdict(report)
    data["provider_decisions"] = [decision.model_dump() for decision in report.provider_decisions]
    return json.dumps(data, default=lambda value: value.isoformat(), indent=2)


if __name__ == "__main__":
    raise SystemExit(main())
