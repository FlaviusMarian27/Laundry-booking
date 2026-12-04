# Laundry Booking agent

The agent runs manually. Dry-run is the default with either the deterministic mock or OpenRouter. Explicit execute mode can submit validated proposals through MCP with OpenRouter. Core creates them as PENDING for administrative review.

## Setup and run

Use CPython 3.12. From the repository root in PowerShell:

```powershell
cd agent
py -3.12 -m venv .venv
.\.venv\Scripts\python.exe -m pip install -e .
.\.venv\Scripts\python.exe -m unittest discover -s tests -v
.\.venv\Scripts\python.exe -m agent
.\.venv\Scripts\python.exe -m agent --dry-run
```

On Linux or macOS, use `python3.12 -m venv .venv` and `.venv/bin/python`. Start an MCP Server with a ready read model before running an analysis against live data. The agent connects through the official MCP SDK over Streamable HTTP. It verifies `ping` and the read tool schemas, then calls `get_device_errors` for each configured building and `get_noshows` once. Session setup and individual tool or discovery requests each have a 10-second timeout.

Exit codes are 0 for a completed run (including zero proposals), 1 for an incomplete analysis or an unconfirmed execute run, and 2 for invalid configuration or options. Standard output contains the JSON report, including each attempted or locally blocked write in `write_results`. Local reports include target IDs for review.

## Environment variables

| Variable | Default | Behavior |
| --- | --- | --- |
| `MCP_URL` | `http://127.0.0.1:8083/mcp` | Streamable HTTP endpoint |
| `LLM_PROVIDER` | `mock` | Set to `openrouter` to use real inference |
| `LLM_BASE_URL` | `https://openrouter.ai/api/v1` | Official HTTPS endpoint, enforced to protect the key |
| `LLM_MODEL` | `baidu/ernie-5.5-flash-preview:free` | Explicit free OpenRouter model, unused by mock |
| `LLM_API_KEY` | unset | Required for OpenRouter, unused by mock |
| `AGENT_BUILDINGS` | `A,B` | Comma-separated development building names. Set explicitly for other inventories |
| `AGENT_TIMEZONE` | `Europe/Bucharest` | IANA timezone for calendar-day boundaries |
| `AGENT_RUN_TIME` | `08:00` | Local time reserved for a future scheduler. Runs are manual |
| `AGENT_FAULT_THRESHOLD` | `2` | Minimum distinct faults per machine, configurable upward |
| `AGENT_NOSHOW_THRESHOLD` | `2` | Minimum distinct no-shows per user, configurable upward |
| `AGENT_MAX_PROPOSALS` | `5` | Maximum proposals per run, configurable from 1 to 5 |
| `AGENT_MAX_LLM_CALLS` | `3` | Maximum provider calls per run, configurable from 1 to 3 |
| `AGENT_JOURNAL_PATH` | `agent/.agent-state/writes.sqlite3` | Keep one durable local SQLite journal per deployment and reuse it across runs |

Configuration comes from the process environment. Python does not load the repository `.env` file. In PowerShell, enter the OpenRouter key at a masked prompt and remove it when finished.

```powershell
$env:LLM_PROVIDER = 'openrouter'
$key = Read-Host 'OpenRouter API key' -AsSecureString
$env:LLM_API_KEY = [System.Net.NetworkCredential]::new('', $key).Password
try {
    .\.venv\Scripts\python.exe -m agent --dry-run
} finally {
    Remove-Item Env:LLM_API_KEY
    $key.Dispose()
}
```

In the same configured environment, `python -m agent --execute` opts into writes. The CLI rejects combining it with `--dry-run` and rejects execute with the mock provider.

OpenRouter's catalog lists the default model at zero input and output price with JSON Schema support. For each run with candidates, the agent checks the configured `:free` model, all catalog price fields, and structured-output capabilities before the first inference. The request names one model, requires supported parameters, disables provider fallback and sets zero price ceilings. There are no automatic inference retries or mock fallback. The client's connect timeout is five seconds and its read timeout is 45 seconds. Inference requests are limited to 16 KiB, responses to 64 KiB, output to 4,096 tokens and the public catalog to 4 MiB. Authentication, permission, rate limit, timeout, invalid response and service failures appear as sanitized error codes. Check model availability before operating the agent. [OpenRouter model documentation](https://openrouter.ai/baidu/ernie-5.5-flash-preview%3Afree?view=api)

## Decision policy and completeness

The analysis covers yesterday in the configured timezone, from local midnight inclusive to today's local midnight exclusive. Both cutoffs are converted to UTC separately, including on 23-hour and 25-hour days. MCP applies the lower bound. The agent applies both bounds to the returned records.

The agent deduplicates faults by `faultId` and no-shows by `bookingId`. Two distinct faults permit at most LOW severity and three or more permit MEDIUM. HIGH is excluded. No-shows can produce a penalty proposal without severity. Results are limited to one proposal per kind and target. The mock selects eligible candidates deterministically up to the configured cap. Tests can configure it to omit candidates.

The provider receives ephemeral references, kinds, counts, and severity caps. Target identifiers remain local, user-supplied descriptions are discarded, and the agent generates reasons from verified counts. Invalid references, duplicate selections, invalid severity, or a provider response exceeding the proposal budget invalidate the run. The provider receives at most 50 candidates per call. If reviewing all batches would exceed the call budget, the analysis reports this and makes zero provider calls.

A failed required read or conflicting event identifier marks the analysis incomplete and suppresses all proposals. A successful empty collection is valid. The report represents one run across multiple reads. Its completeness flag describes successful collection and evaluation, while records can arrive late and each call observes the local projection separately. Readiness does not guarantee that the needed Kafka history was retained. Fault building filters use Core's current inventory as exposed by MCP.

## Controlled writes and reconciliation

Before enabling writes in a deployment, verify the expected day's retained history and event delivery independently of MCP readiness. Confirm the MCP endpoint, building list, authorized operator, and durable journal path. Keep the journal on a protected local disk and share the same path across processes operating on that deployment. Scheduling is outside this phase.

Execute validates the MCP write tool schemas before submission. Requests proceed sequentially. Every MCP success must return a PENDING proposal with the expected kind, target, reason and severity. A Core penalty proposal confirms the default MEDIUM severity. Duplicate results are reported with `LOCAL_PENDING_PROPOSAL` or `PROPOSAL_CONFLICT`. A timeout, connection loss, ambiguous server error or invalid confirmation blocks further writes in that run. MCP write requests have no automatic retry.

A durable SQLite transaction records a `started` intent before submission. An uncertain result leaves `uncertain`, and an interrupted process leaves `started`. Both states block future submissions for that kind and target, including after a restart. Confirmed and definitively rejected operations remain recorded. This protection applies to processes using that journal. It does not provide distributed exactly-once delivery.

To reconcile, stop all agent writers sharing the journal. Inspect the `operations` table in the local journal and use the authorized administrative UI or Core REST API to verify the kind, target, creation time and status. If the matching proposal is confirmed, update that exact journal row to `confirmed` and record its `proposal_id`. If authorized investigation conclusively establishes that no proposal was created, mark the row `rejected`. Set `finished_at` and preserve the row in either case. Leave unresolved rows blocked. Never reset or delete the journal to bypass reconciliation.

## Validation

The automated Python suite uses simulated OpenRouter HTTP responses. The Phase 8.1 smoke test verified session setup, discovery, ping and readiness errors with a loopback MCP process and its Kafka listeners disabled.

The Phase 8.2 end-to-end run used separate PostgreSQL 16 and Kafka 3.9.0 containers and loopback instances of Core and MCP. A deterministic provider was injected only in the test harness. Core emitted two synthetic faults and two no-shows. The agent aggregated both groups, produced an empty write result in dry-run, then created one LOW maintenance proposal and one MEDIUM penalty proposal in execute. Core confirmed both as PENDING, and MCP rejected both repeat submissions with `LOCAL_PENDING_PROPOSAL`. The temporary containers and their volumes were removed. The subsequent live OpenRouter validation used synthetic data. ERNIE passed 3/3 scenarios at 4,096 output tokens, with USD 0 reported for every call and latencies of 2.346 s, 2.449 s, and 13.779 s. This sample is too small to establish long-term stability.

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
  "provider_decisions": [{"ref": "candidate_1", "severity": "LOW"}],
  "omitted_candidates": 0,
  "proposed_actions": [
    {"kind": "MAINTENANCE", "target_id": 123456, "reason": "2 distinct faults were reported in the analysis window.", "severity": "LOW"}
  ],
  "rejections": [],
  "write_results": []
}
```
