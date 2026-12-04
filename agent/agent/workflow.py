import asyncio
from dataclasses import dataclass, field
from datetime import UTC, datetime, time, timedelta
from typing import Protocol
from zoneinfo import ZoneInfo

from pydantic import ValidationError

from .config import Settings
from .mcp_client import McpReadError
from .models import Decision, Decisions, Fault, NoShow
from .openrouter import ProviderError
from .policy import Proposal, find_candidates, validate_decisions
from .providers import DecisionProvider

BATCH_SIZE = 50


class Reader(Protocol):
    async def faults(self, since: datetime, building: str) -> list[Fault]: ...
    async def no_shows(self, since: datetime) -> list[NoShow]: ...


@dataclass(frozen=True)
class Window:
    start: datetime
    end: datetime

    def contains(self, timestamp: datetime) -> bool:
        return self.start <= timestamp < self.end


def previous_day(now: datetime, timezone: str) -> Window:
    if now.utcoffset() is None:
        raise ValueError("Current time must have an explicit offset")
    zone = ZoneInfo(timezone)
    today = now.astimezone(zone).date()
    start = datetime.combine(today - timedelta(days=1), time.min, zone)
    end = datetime.combine(today, time.min, zone)
    return Window(start.astimezone(UTC), end.astimezone(UTC))


@dataclass
class RunReport:
    interval: Window
    mode: str = "dry-run"
    provider: str = "mock (simulation)"
    analysis_status: str = "incomplete"
    faults: int = 0
    no_shows: int = 0
    eligible_candidates: int = 0
    provider_calls: int = 0
    provider_decisions: list[Decision] = field(default_factory=list)
    omitted_candidates: int = 0
    proposed_actions: list[Proposal] = field(default_factory=list)
    rejections: list[str] = field(default_factory=list)
    write_results: list[dict[str, str | int]] = field(default_factory=list)


async def analyze(
    reader: Reader, provider: DecisionProvider, settings: Settings, interval: Window,
) -> RunReport:
    report = RunReport(interval)
    faults: dict[int, Fault] = {}
    for building in settings.buildings:
        try:
            records = await reader.faults(interval.start, building)
        except McpReadError as error:
            report.rejections.append(f"get_device_errors: {error}")
            continue
        for fault in records:
            if interval.contains(fault.reported_at):
                if faults.setdefault(fault.fault_id, fault) != fault:
                    report.rejections.append("conflicting_fault_id")

    no_shows: dict[int, NoShow] = {}
    try:
        records = await reader.no_shows(interval.start)
    except McpReadError as error:
        report.rejections.append(f"get_noshows: {error}")
    else:
        for record in records:
            if interval.contains(record.no_show_at):
                if no_shows.setdefault(record.booking_id, record) != record:
                    report.rejections.append("conflicting_booking_id")

    report.faults = len(faults)
    report.no_shows = len(no_shows)
    if report.rejections:
        return report

    candidates = find_candidates(list(faults.values()), list(no_shows.values()), settings)
    report.eligible_candidates = len(candidates)
    batch_count = (len(candidates) + BATCH_SIZE - 1) // BATCH_SIZE
    if batch_count > settings.max_llm_calls:
        report.rejections.append("provider_call_limit_exceeded")
        return report

    proposals = []
    decisions = []
    for start in range(0, len(candidates), BATCH_SIZE):
        remaining = settings.max_proposals - len(proposals)
        if remaining == 0:
            break
        batch = candidates[start:start + BATCH_SIZE]
        report.provider_calls += 1
        inference = asyncio.create_task(
            asyncio.to_thread(provider.decide, tuple(item.summary for item in batch), remaining)
        )
        try:
            raw = await asyncio.shield(inference)
        except asyncio.CancelledError:
            # The worker may still be reading HTTP. Keep the client and analysis lock alive.
            await asyncio.gather(inference, return_exceptions=True)
            raise
        except ProviderError as error:
            report.rejections.append(str(error))
            return report
        except Exception:
            report.rejections.append("provider_failed")
            return report
        try:
            selections = Decisions.model_validate(raw).proposals
        except ValidationError:
            report.rejections.append("invalid_provider_response")
            return report
        approved, errors = validate_decisions(selections, batch, remaining)
        if errors:
            report.rejections.extend(errors)
            return report
        decisions.extend(selections)
        proposals.extend(approved)

    report.provider_decisions = decisions
    report.proposed_actions = proposals
    report.omitted_candidates = len(candidates) - len(decisions)
    report.analysis_status = "complete"
    return report
