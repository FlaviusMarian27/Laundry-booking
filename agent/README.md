# Laundry Booking agent

Phase 8.1 provides a manual, read-only dry-run with a deterministic mock provider. It shows which proposals would be created. It never submits them or performs real LLM inference.

## Setup and run

Use CPython 3.12. From the repository root in PowerShell:

```powershell
cd agent
py -3.12 -m venv .venv
.\.venv\Scripts\python.exe -m pip install -e .
.\.venv\Scripts\python.exe -m unittest discover -s tests -v
.\.venv\Scripts\python.exe -m agent
```

On Linux or macOS, use `python3.12 -m venv .venv` and `.venv/bin/python`. Start an MCP Server with a ready read model before running an analysis against live data. The agent connects through the official MCP SDK over Streamable HTTP. It verifies `ping` and the read tool schemas, then calls `get_device_errors` for each configured building and `get_noshows` once. Session setup and individual tool or discovery requests each have a 10-second timeout.

Exit codes are 0 for a complete analysis (including zero proposals), 1 for an incomplete analysis, and 2 for invalid configuration. Standard output contains the JSON report for each analysis. Local reports include target IDs for review and should be handled as local operational data.

## Environment variables

| Variable | Default | Behavior |
| --- | --- | --- |
| `MCP_URL` | `http://127.0.0.1:8083/mcp` | Streamable HTTP endpoint |
| `LLM_PROVIDER` | `mock` | Only supported provider in this stage |
| `LLM_MODEL` | `liquid/lfm-3-1.7b:free` | Configurable OpenRouter candidate for Phase 8.2, unused by mock |
| `LLM_API_KEY` | unset | Optional in mock mode, unused and excluded from reports |
| `AGENT_BUILDINGS` | `A,B` | Comma-separated development building names. Set explicitly for other inventories |
| `AGENT_TIMEZONE` | `Europe/Bucharest` | IANA timezone for calendar-day boundaries |
| `AGENT_RUN_TIME` | `08:00` | Local time reserved for a future scheduler. Runs are manual |
| `AGENT_FAULT_THRESHOLD` | `2` | Minimum distinct faults per machine, configurable upward |
| `AGENT_NOSHOW_THRESHOLD` | `2` | Minimum distinct no-shows per user, configurable upward |
| `AGENT_MAX_PROPOSALS` | `5` | Maximum proposals per run, configurable from 1 to 5 |
| `AGENT_MAX_LLM_CALLS` | `3` | Maximum provider calls per run, configurable from 1 to 3 |

Configuration comes from the process environment. The eligible model candidate is documented by OpenRouter as free and supporting JSON-schema output. Phase 8.2 will use its OpenAI-compatible API with a free model, strict local validation, and no paid fallback. Free model availability can change. [OpenRouter model documentation](https://openrouter.ai/liquid/lfm-3-1.7b%3Afree?view=api)

## Decision policy and completeness

The analysis covers yesterday in the configured timezone, from local midnight inclusive to today's local midnight exclusive. Both cutoffs are converted to UTC separately, including on 23-hour and 25-hour days. MCP applies the lower bound. The agent applies both bounds to the returned records.

The agent deduplicates faults by `faultId` and no-shows by `bookingId`. Two distinct faults permit at most LOW severity and three or more permit MEDIUM. HIGH is excluded. No-shows can produce a penalty proposal without severity. Results are limited to one proposal per kind and target. The mock selects eligible candidates deterministically up to the configured cap. Tests can configure it to omit candidates.

The provider receives ephemeral references, kinds, counts, and severity caps. Target identifiers remain local, user-supplied descriptions are discarded, and the agent generates reasons from verified counts. Invalid references, duplicate selections, invalid severity, or a provider response exceeding the proposal budget invalidate the run. The provider receives at most 50 candidates per call. If reviewing all batches would exceed the call budget, the analysis reports this and makes zero provider calls.

A failed required read or conflicting event identifier marks the analysis incomplete and suppresses all proposals. A successful empty collection is valid. The report represents one run across multiple reads. Its completeness flag describes successful collection and evaluation, while records can arrive late and each call observes the local projection separately. Readiness does not guarantee that the needed Kafka history was retained. Fault building filters use Core's current inventory as exposed by MCP.

The Phase 8.1 smoke test used the existing MCP JAR on an isolated loopback port with Kafka listeners disabled. Session initialization, tool discovery, ping, and the readiness error path worked over Streamable HTTP. Successful reads with populated data were tested with fixtures.

For example, a complete simulation with two distinct faults for a synthetic machine can produce:

```json
{
  "interval": {"start": "2026-12-02T22:00:00+00:00", "end": "2026-12-03T22:00:00+00:00"},
  "mode": "dry-run",
  "provider": "mock (simulation)",
  "analysis_status": "complete",
  "faults": 2,
  "no_shows": 0,
  "eligible_candidates": 1,
  "provider_calls": 1,
  "simulated_decisions": [{"ref": "candidate_1", "severity": "LOW"}],
  "omitted_candidates": 0,
  "proposed_actions": [
    {"kind": "MAINTENANCE", "target_id": 123456, "reason": "2 distinct faults were reported in the analysis window.", "severity": "LOW"}
  ],
  "rejections": []
}
```
