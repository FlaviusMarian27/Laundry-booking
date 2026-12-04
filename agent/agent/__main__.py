import asyncio
import json
import logging
from dataclasses import asdict
from datetime import UTC, datetime

from pydantic import ValidationError

from .config import Settings
from .mcp_client import McpReadError, connect
from .providers import MockProvider
from .workflow import RunReport, analyze, previous_day


async def run(settings: Settings) -> RunReport:
    window = previous_day(datetime.now(UTC), settings.timezone)
    try:
        async with connect(str(settings.mcp_url)) as reader:
            return await analyze(reader, MockProvider(), settings, window)
    except McpReadError as error:
        return RunReport(window, rejections=[str(error)])


def main() -> int:
    logging.basicConfig(level=logging.INFO, format="%(levelname)s %(message)s")
    for name in ("mcp", "httpx2", "httpx", "httpcore"):
        logging.getLogger(name).setLevel(logging.CRITICAL + 1)
    try:
        settings = Settings.from_env()
    except ValidationError as error:
        failures = ", ".join(sorted({str(item["loc"][0]) for item in error.errors(include_input=False)}))
        logging.error("Invalid configuration fields: %s", failures)
        return 2
    report = asyncio.run(run(settings))
    logging.info("Dry-run analysis: %s; provider: mock", report.analysis_status)
    print(render_report(report))
    return 0 if report.analysis_status == "complete" else 1


def render_report(report: RunReport) -> str:
    data = asdict(report)
    data["simulated_decisions"] = [decision.model_dump() for decision in report.simulated_decisions]
    return json.dumps(data, default=lambda value: value.isoformat(), indent=2)


if __name__ == "__main__":
    raise SystemExit(main())
