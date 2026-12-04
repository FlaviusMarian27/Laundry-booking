import unittest

from pydantic import ValidationError

from agent.config import Settings
from agent.models import Decision, Decisions, Fault, NoShow
from agent.policy import find_candidates, validate_decisions

TIMESTAMP = "2026-12-03T08:00:00Z"


def fault(event, target=10, timestamp=TIMESTAMP):
    return Fault.model_validate({"faultId": event, "machineId": target, "reportedAt": timestamp,
                                 "description": "Untrusted fault text"})


def no_show(event, target=20, timestamp=TIMESTAMP):
    return NoShow.model_validate({"bookingId": event, "userId": target, "noShowAt": timestamp})


class PolicyTests(unittest.TestCase):
    def test_thresholds_and_severity_caps(self):
        faults = [fault(1, 1), fault(2, 2), fault(3, 2),
                  fault(4, 3), fault(5, 3), fault(6, 3)]
        no_shows = [no_show(1), no_show(2), no_show(3, 21)]
        candidates = find_candidates(faults, no_shows, Settings())
        self.assertEqual([(c.target_id, c.summary.max_severity) for c in candidates],
                         [(2, "LOW"), (3, "MEDIUM"), (20, None)])
        raised = Settings(fault_threshold=3, noshow_threshold=3)
        self.assertEqual([c.target_id for c in find_candidates(faults, no_shows, raised)], [3])

    def test_rejects_unknown_duplicate_and_excess_severity(self):
        candidates = find_candidates([fault(1), fault(2)], [], Settings())
        low = Decision(ref="candidate_1", severity="LOW")
        for decisions, error in [
            ([Decision(ref="invented", severity="LOW")], "unknown_candidate"),
            ([low, low], "duplicate_candidate"),
            ([Decision(ref="candidate_1", severity="MEDIUM")], "invalid_maintenance_severity"),
        ]:
            with self.subTest(error=error):
                self.assertEqual(validate_decisions(decisions, candidates, 5), ([], [error]))
        self.assertEqual(validate_decisions([low, low], candidates, 1), ([], ["proposal_limit_exceeded"]))

    def test_invalid_structured_output(self):
        for response in [{"proposals": [{"ref": "a", "severity": "HIGH"}]},
                         {"proposals": [{"ref": "a"}]},
                         {"proposals": [], "targetId": 99}]:
            with self.subTest(response=response), self.assertRaises(ValidationError):
                Decisions.model_validate(response)
