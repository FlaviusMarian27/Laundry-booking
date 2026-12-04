# Laundry Booking agent

The agent runs manually or on a daily schedule. Dry-run is the default with either the deterministic mock or OpenRouter. Explicit execute mode can submit validated proposals through MCP with OpenRouter. Core creates them as PENDING for administrative review.

## Setup and run

Use CPython 3.12. From the repository root in PowerShell:

```powershell
cd agent
py -3.12 -m venv .venv
.\.venv\Scripts\python.exe -m pip install -r requirements.lock -e .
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
| `AGENT_RUN_TIME` | `08:00` | Daily time in the configured local timezone |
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

## Daily scheduling

- `python -m agent --schedule` runs a daily dry-run.
- `python -m agent --schedule --execute` explicitly enables scheduled proposals and requires OpenRouter.
- Each slot analyzes the preceding local calendar day. For a clock gap, the scheduler uses the first valid minute that day after the configured time. For a repeated local time, it uses the first occurrence.
- Starting before today's slot waits for it. Starting after today's slot claims today's analysis if it has no recorded claim. Earlier missed slots are skipped. A failed or interrupted slot remains recorded for operator review and is never retried automatically. The same daily claim covers both scheduled modes. Manual runs do not consume it.
- SQLite stores daily claims and outcomes alongside write intents. An OS lock beside the database serializes manual and scheduled analysis across processes sharing the same local path and filesystem. The lock is released on process exit. Leave the sidecar file in place, keep the same journal path after restart, and do not share the database over a network filesystem. Separate journals or hosts do not coordinate.
- SIGINT and SIGTERM wake a sleeping scheduler and cancel the active analysis. An in-flight provider HTTP worker is allowed to finish before the client and lock are released. An interrupted write keeps its prior `started` intent and requires reconciliation. An abrupt kill can also leave the daily claim at `started`, which blocks replay for that date.



## Decision policy and completeness

The analysis covers yesterday in the configured timezone, from local midnight inclusive to today's local midnight exclusive. Both cutoffs are converted to UTC separately, including on 23-hour and 25-hour days. MCP applies the lower bound. The agent applies both bounds to the returned records.

The agent deduplicates faults by `faultId` and no-shows by `bookingId`. Two distinct faults permit at most LOW severity and three or more permit MEDIUM. HIGH is excluded. No-shows can produce a penalty proposal without severity. Results are limited to one proposal per kind and target. The mock selects eligible candidates deterministically up to the configured cap. Tests can configure it to omit candidates.

The provider receives ephemeral references, kinds, counts, and severity caps. Target identifiers remain local, user-supplied descriptions are discarded, and the agent generates reasons from verified counts. Invalid references, duplicate selections, invalid severity, or a provider response exceeding the proposal budget invalidate the run. The provider receives at most 50 candidates per call. If reviewing all batches would exceed the call budget, the analysis reports this and makes zero provider calls.

A failed required read or conflicting event identifier marks the analysis incomplete and suppresses all proposals. A successful empty collection is valid. The report represents one run across multiple reads. Its completeness flag describes successful collection and evaluation, while records can arrive late and each call observes the local projection separately. Readiness does not guarantee that the needed Kafka history was retained. Fault building filters use Core's current inventory as exposed by MCP.

## Controlled writes and reconciliation

Before enabling writes in a deployment, verify the expected day's retained history and event delivery independently of MCP readiness. Confirm the MCP endpoint, building list, authorized operator, and durable journal path. Keep the journal on a protected local disk and share the same path across processes operating on that deployment. Review dry-run results and establish who will reconcile an interrupted write before enabling scheduled execute.

Execute validates the MCP write tool schemas before submission. Requests proceed sequentially. Every MCP success must return a PENDING proposal with the expected kind, target, reason and severity. A Core penalty proposal confirms the default MEDIUM severity. Duplicate results are reported with `LOCAL_PENDING_PROPOSAL` or `PROPOSAL_CONFLICT`. A timeout, connection loss, ambiguous server error or invalid confirmation blocks further writes in that run. MCP write requests have no automatic retry.

A durable SQLite transaction records a `started` intent before submission. An uncertain result leaves `uncertain`, and an interrupted process leaves `started`. Both states block future submissions for that kind and target, including after a restart. Confirmed and definitively rejected operations remain recorded. This protection applies to processes using that journal. It does not provide distributed exactly-once delivery.

To reconcile, stop all agent writers sharing the journal. Inspect the `operations` table in the local journal and use the authorized administrative UI or Core REST API to verify the kind, target, creation time and status. If the matching proposal is confirmed, update that exact journal row to `confirmed` and record its `proposal_id`. If authorized investigation conclusively establishes that no proposal was created, mark the row `rejected`. Set `finished_at` and preserve the row in either case. Leave unresolved rows blocked. Never reset or delete the journal to bypass reconciliation.

## Docker Compose

From the repository root, build with `docker build -t laundry-agent:local ./agent`. The image runs as UID/GID 10001, defaults to `--schedule` in dry-run and stores state under `/var/lib/laundry-agent`. Compose mounts the dedicated `agent-state` volume there. A host bind mount requires permissions for UID/GID 10001. Inject `LLM_API_KEY` at runtime, never at build time.

The optional `agent` profile keeps the agent off during a normal infrastructure startup. OpenRouter requires a key when the agent starts. Compose can parse the configuration and run the other services with the key unset.

For a new isolated development deployment, set the runtime key and use `docker compose --profile agent up -d agent`. For an existing deployment with a healthy MCP container on the same Compose project network, use `docker compose --profile agent up -d --no-deps agent` to avoid applying changes to dependencies. Use `docker compose --profile agent logs -f agent` to follow the scheduler and `docker compose --profile agent stop agent` for graceful shutdown. Preserve the named volume.

The existing Kafka service has no dedicated persistent volume configured. Recreating the broker may lose its event history and prevent MCP from reconstructing a complete read model. Before any full Compose rollout on that deployment, verify the broker's storage and plan migration or backup with the team.

The MCP image's healthcheck tests liveness. The agent also discovers tools and requires successful projection reads. In particular, `READ_MODEL_NOT_READY` produces an incomplete analysis with no writes even when MCP liveness is healthy. The agent publishes no ports and uses HTTPS for OpenRouter through the bridge's outbound access. Agent code uses MCP for system data and has no Kafka or PostgreSQL client or credentials. The requested `mcp-backend` bridge also contains Kafka, so shared-network reachability is separate from application access. Tighter network enforcement would require separating the agent-facing network or applying network policy. Network placement is not authentication. Restrict Docker access because authorized Docker operators can inspect runtime environment variables and the journal.

## Validation

The automated Python suite uses simulated OpenRouter HTTP responses and an injected clock for scheduler tests. The Phase 8.1 smoke test verified session setup, discovery, ping and readiness errors with a loopback MCP process and its Kafka listeners disabled.

The Phase 8.2 end-to-end run used separate PostgreSQL 16 and Kafka 3.9.0 containers and loopback instances of Core and MCP. A deterministic provider was injected only in the test harness. Core emitted two synthetic faults and two no-shows. The agent aggregated both groups, produced an empty write result in dry-run, then created one LOW maintenance proposal and one MEDIUM penalty proposal in execute. Core confirmed both as PENDING, and MCP rejected both repeat submissions with `LOCAL_PENDING_PROPOSAL`. The temporary containers and their volumes were removed. The subsequent live OpenRouter validation used synthetic data. ERNIE passed 3/3 scenarios at 4,096 output tokens, with USD 0 reported for every call and latencies of 2.346 s, 2.449 s, and 13.779 s. This sample is too small to establish long-term stability.

The final Phase 8.3 Docker image measured 57,018,942 bytes on the tested platform and ran Python 3.12.16 as UID/GID 10001, with no published ports or injected credentials. In an internal test network, the mock scheduler produced a dry-run with two candidates and zero writes against a synthetic MCP fixture. Both containers stopped through SIGTERM with exit code 0. Recreating the agent on the same volume preserved its completed day and a synthetic started write intent. The daily analysis did not repeat. The temporary containers, network and volume were removed. The final Compose configuration was validated with and without the agent profile and with the OpenRouter key unset, without starting the shared stack. In an isolated container without the key, OpenRouter mode exited with code 2 and a sanitized configuration error. All 44 Python tests passed.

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
