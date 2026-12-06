from collections import Counter
from dataclasses import dataclass

from .config import Settings
from .models import CandidateSummary, Decision, Fault, Kind, NoShow, Severity


@dataclass(frozen=True)
class Candidate:
    target_id: int
    summary: CandidateSummary


@dataclass(frozen=True)
class Proposal:
    kind: Kind
    target_id: int
    reason: str
    severity: Severity | None


def find_candidates(faults: list[Fault], no_shows: list[NoShow], settings: Settings) -> list[Candidate]:
    candidates = []
    for kind, counts, threshold in (
        ("MAINTENANCE", Counter(f.machine_id for f in faults), settings.fault_threshold),
        ("PENALTY", Counter(n.user_id for n in no_shows), settings.noshow_threshold),
    ):
        for target, count in sorted(counts.items()):
            if count < threshold:
                continue
            severity = None
            if kind == "MAINTENANCE":
                severity = "LOW" if count == 2 else "MEDIUM"
            candidates.append(Candidate(target, CandidateSummary(
                ref=f"candidate_{len(candidates) + 1}", kind=kind, event_count=count,
                max_severity=severity,
            )))
    return candidates


def validate_decisions(
    decisions: list[Decision], candidates: list[Candidate], limit: int,
) -> tuple[list[Proposal], list[str]]:
    if len(decisions) > limit:
        return [], ["proposal_limit_exceeded"]
    by_ref = {candidate.summary.ref: candidate for candidate in candidates}
    seen = set()
    proposals = []
    errors = []
    for decision in decisions:
        candidate = by_ref.get(decision.ref)
        if candidate is None:
            errors.append("unknown_candidate")
            continue
        if decision.ref in seen:
            errors.append("duplicate_candidate")
            continue
        seen.add(decision.ref)
        summary = candidate.summary
        if summary.kind == "MAINTENANCE":
            allowed = {"LOW"} if summary.max_severity == "LOW" else {"LOW", "MEDIUM"}
            if decision.severity not in allowed:
                errors.append("invalid_maintenance_severity")
                continue
            reason = f"{summary.event_count} distinct faults were reported in the analysis window."
        else:
            if decision.severity is not None:
                errors.append("penalty_severity_not_allowed")
                continue
            reason = f"{summary.event_count} distinct no-shows were recorded in the analysis window."
        proposals.append(Proposal(summary.kind, candidate.target_id, reason, decision.severity))
    return ([], errors) if errors else (proposals, [])
