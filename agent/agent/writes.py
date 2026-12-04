import errno
import os
import sqlite3
from contextlib import closing, contextmanager
from datetime import UTC, date, datetime
from pathlib import Path
from typing import Protocol

from .mcp_client import ProposalConfirmation, ProposalWriteError
from .policy import Proposal
from .workflow import RunReport

if os.name == "nt":
    import msvcrt
else:
    import fcntl


@contextmanager
def analysis_lock(path: Path):
    """Keep the sidecar inode stable and let the OS release locks on process exit."""
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.with_name(path.name + ".lock").open("a+b") as lock:
        try:
            if os.name == "nt":
                msvcrt.locking(lock.fileno(), msvcrt.LK_NBLCK, 1)
            else:
                fcntl.flock(lock.fileno(), fcntl.LOCK_EX | fcntl.LOCK_NB)
        except OSError as error:
            if error.errno not in (errno.EACCES, errno.EAGAIN):
                raise
            yield False
        else:
            yield True


class Writer(Protocol):
    async def submit(self, proposal: Proposal) -> ProposalConfirmation: ...


class WriteJournal:
    """Durably reserve each target before calling MCP."""

    def __init__(self, path: Path):
        self._path = path
        path.parent.mkdir(parents=True, exist_ok=True)
        with closing(self._connect()) as db, db:
            db.execute("""
                CREATE TABLE IF NOT EXISTS operations (
                    id INTEGER PRIMARY KEY,
                    kind TEXT NOT NULL,
                    target_id INTEGER NOT NULL,
                    state TEXT NOT NULL CHECK(state IN ('started', 'uncertain', 'confirmed', 'rejected')),
                    started_at TEXT NOT NULL,
                    finished_at TEXT,
                    proposal_id INTEGER
                )
            """)
            db.execute("""
                CREATE UNIQUE INDEX IF NOT EXISTS unresolved_target ON operations(kind, target_id)
                WHERE state IN ('started', 'uncertain')
            """)
            db.execute("""
                CREATE TABLE IF NOT EXISTS daily_runs (
                    local_date TEXT PRIMARY KEY,
                    mode TEXT NOT NULL,
                    state TEXT NOT NULL CHECK(state IN ('started', 'complete', 'failed', 'interrupted')),
                    scheduled_at TEXT NOT NULL,
                    started_at TEXT NOT NULL,
                    finished_at TEXT
                )
            """)

    def _connect(self) -> sqlite3.Connection:
        db = sqlite3.connect(self._path, timeout=5)
        db.execute("PRAGMA synchronous=FULL")
        return db

    def begin(self, proposal: Proposal) -> int | None:
        with closing(self._connect()) as db, db:
            cursor = db.execute("""
                INSERT INTO operations(kind, target_id, state, started_at)
                VALUES (?, ?, 'started', ?)
                ON CONFLICT(kind, target_id) WHERE state IN ('started', 'uncertain') DO NOTHING
            """, (proposal.kind, proposal.target_id, datetime.now(UTC).isoformat()))
            return cursor.lastrowid if cursor.rowcount == 1 else None

    def finish(self, operation: int, state: str, proposal_id: int | None = None) -> None:
        with closing(self._connect()) as db, db:
            cursor = db.execute("""
                UPDATE operations SET state = ?, finished_at = ?, proposal_id = ?
                WHERE id = ? AND state = 'started'
            """, (state, datetime.now(UTC).isoformat(), proposal_id, operation))
            if cursor.rowcount != 1:
                raise sqlite3.DatabaseError("Write journal state changed")

    def claim_day(self, day: date, due: datetime, now: datetime, mode: str) -> bool:
        with closing(self._connect()) as db, db:
            return db.execute("""
                INSERT INTO daily_runs(local_date, mode, state, scheduled_at, started_at)
                VALUES (?, ?, 'started', ?, ?)
                ON CONFLICT(local_date) DO NOTHING
            """, (day.isoformat(), mode, due.isoformat(), now.isoformat())).rowcount == 1

    def finish_day(self, day: date, state: str, now: datetime) -> None:
        with closing(self._connect()) as db, db:
            if db.execute("""
                UPDATE daily_runs SET state = ?, finished_at = ?
                WHERE local_date = ? AND state = 'started'
            """, (state, now.isoformat(), day.isoformat())).rowcount != 1:
                raise sqlite3.DatabaseError("Daily run journal state changed")


async def execute_proposals(report: RunReport, writer: Writer, path: Path) -> None:
    if report.mode != "execute" or report.analysis_status != "complete" or not report.proposed_actions:
        return
    try:
        journal = WriteJournal(path)
        for proposal in report.proposed_actions:
            target = {"kind": proposal.kind, "target_id": proposal.target_id}
            operation = journal.begin(proposal)
            if operation is None:
                report.write_results.append(target | {"status": "blocked", "code": "UNRESOLVED_LOCAL_WRITE"})
                continue
            try:
                confirmed = await writer.submit(proposal)
            except ProposalWriteError as error:
                state = "uncertain" if error.uncertain else "rejected"
                report.write_results.append(target | {"status": state, "code": str(error)})
                journal.finish(operation, state)
                if error.uncertain or str(error) == "READ_MODEL_NOT_READY":
                    return
            except Exception:
                report.write_results.append(target | {"status": "uncertain", "code": "MCP_UNCONFIRMED_PROPOSAL"})
                journal.finish(operation, "uncertain")
                return
            else:
                report.write_results.append(target | {"status": "confirmed", "proposal_id": confirmed.proposal_id})
                journal.finish(operation, "confirmed", confirmed.proposal_id)
    except (OSError, sqlite3.Error):
        report.rejections.append("WRITE_JOURNAL_ERROR")
