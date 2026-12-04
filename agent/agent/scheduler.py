import asyncio
import logging
from collections.abc import Awaitable, Callable
from datetime import UTC, date, datetime, time, timedelta
from typing import TypeVar
from zoneinfo import ZoneInfo

from .config import Settings
from .writes import WriteJournal, analysis_lock

T = TypeVar("T")
RECHECK_SECONDS = 60


def scheduled_at(day: date, clock_time: time, zone: ZoneInfo) -> datetime | None:
    """Use the first occurrence of an overlap and the first valid minute after a gap."""
    wall = datetime.combine(day, clock_time)
    while wall.date() == day:
        instant = wall.replace(tzinfo=zone, fold=0).astimezone(UTC)
        if instant.astimezone(zone).replace(tzinfo=None) == wall:
            return instant
        wall += timedelta(minutes=1)
    return None


def next_slot(now: datetime, clock_time: time, zone: ZoneInfo) -> datetime:
    day = now.astimezone(zone).date()
    while True:
        slot = scheduled_at(day, clock_time, zone)
        if slot is not None and slot > now:
            return slot
        day += timedelta(days=1)


async def wait_for_stop(stop: asyncio.Event, seconds: float) -> None:
    try:
        await asyncio.wait_for(stop.wait(), timeout=seconds)
    except TimeoutError:
        pass


async def until_stopped(operation: Awaitable[T], stop: asyncio.Event) -> T | None:
    task = asyncio.ensure_future(operation)
    stopping = asyncio.create_task(stop.wait())
    try:
        done, _ = await asyncio.wait((task, stopping), return_when=asyncio.FIRST_COMPLETED)
        if task in done:
            return task.result()
        return None
    finally:
        for running in (task, stopping):
            if not running.done():
                running.cancel()
        await asyncio.gather(task, stopping, return_exceptions=True)


async def run_daily(
    settings: Settings,
    execute: bool,
    analyze_at: Callable[[datetime], Awaitable[int]],
    stop: asyncio.Event,
    *,
    now: Callable[[], datetime] = lambda: datetime.now(UTC),
    wait: Callable[[asyncio.Event, float], Awaitable[None]] = wait_for_stop,
) -> None:
    zone = ZoneInfo(settings.timezone)
    mode = "execute" if execute else "dry-run"
    checked_day = None
    logging.info("Scheduler started in %s mode. Missed dates before today will not be replayed.", mode)
    while not stop.is_set():
        current = now()
        day = current.astimezone(zone).date()
        due = scheduled_at(day, settings.run_time, zone)
        if day != checked_day and due is not None and current >= due:
            with analysis_lock(settings.journal_path) as acquired:
                if acquired and not stop.is_set():
                    current = now()
                    if current.astimezone(zone).date() != day or current < due:
                        continue
                    checked_day = day
                    journal = WriteJournal(settings.journal_path)
                    if journal.claim_day(day, due, current, mode):
                        logging.info("Daily analysis claimed for %s", day.isoformat())
                        try:
                            result = await until_stopped(analyze_at(current), stop)
                            state = "interrupted" if result is None else ("complete" if result == 0 else "failed")
                        except asyncio.CancelledError:
                            journal.finish_day(day, "interrupted", now())
                            raise
                        except Exception:
                            logging.error("DAILY_ANALYSIS_FAILED")
                            state = "failed"
                        journal.finish_day(day, state, now())
                        logging.info("Daily analysis %s for %s", state, day.isoformat())
                    else:
                        logging.info("Daily analysis already claimed for %s", day.isoformat())

        current = now()
        if current.astimezone(zone).date() != day:
            continue
        delay = (next_slot(current, settings.run_time, zone) - current).total_seconds()
        if not stop.is_set():
            await wait(stop, min(delay, RECHECK_SECONDS))
