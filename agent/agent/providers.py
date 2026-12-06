from typing import Protocol

from .models import CandidateSummary


class DecisionProvider(Protocol):
    def decide(self, candidates: tuple[CandidateSummary, ...], limit: int) -> object:
        """Return JSON-compatible decisions for local validation."""
        ...


class MockProvider:
    def __init__(self, selected_refs: frozenset[str] | None = None):
        self._selected_refs = selected_refs

    def decide(self, candidates: tuple[CandidateSummary, ...], limit: int) -> object:
        selected = [
            {"ref": item.ref, "severity": item.max_severity}
            for item in candidates
            if self._selected_refs is None or item.ref in self._selected_refs
        ]
        return {"proposals": selected[:limit]}
