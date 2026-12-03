# MCP Server

## Kafka event processing

Listeners skip malformed messages and unsupported schema versions during validation.
Unknown event types are ignored before binding their payloads to event classes.
Each listener remembers successfully applied event IDs in memory. This deduplication
assumes a single MCP Server instance and one consumer thread per listener.

Retryable listener exceptions receive up to three retries with a one-second delay
between attempts. Spring Kafka's non-retryable exceptions go directly to recovery.
Recovery logs the topic, partition, offset and exception type, then allows
consumption to continue. A skipped event can leave the local read model incomplete.
For example, dropping a creation event can leave later transitions without the
entity they need to update. Recovery does not forward records to a dead-letter topic.

## Replay and readiness

On each process start, the four consumers seek to the beginning of their assigned
partitions and capture each partition's end offset as a fixed replay target.
These targets represent the next offsets, so an empty partition is complete
after its initial seek. Successful dispatch advances the in-memory checkpoint
to the next offset, including for duplicates and ignored unknown event types.
Partition-idle callbacks check the consumer position after dispatch to account
for trailing offset gaps. Live events continue after reaching the targets.

The local projection and checkpoints stay in memory during rebalances. Losing
or revoking a partition makes the read model unavailable. A reassigned partition
seeks to its last processed position and retains its target. A newly seen
partition gets its own target. An unavailable checkpoint compromises readiness.
The Kafka client uses `earliest` to resolve a position for new consumer groups
before Spring Kafka invokes the explicit seek callback. An automatic offset reset
while a partition remains assigned can skip history removed by the broker.

`/actuator/health/readiness` requires Spring Boot readiness, ownership of all
known partitions on the four topics, completion of all replay targets, and
an uncompromised read model. An unreadable envelope, a rejected known event,
a missing prerequisite entity, or an exhausted record recovery makes the
projection unready for the remainder of the process. A restart attempts to
rebuild from retained events and cannot restore history already removed by Kafka.

`/actuator/health/liveness` tracks application liveness independently. The MCP
endpoint and diagnostic ping remain available during replay. Tools that depend
on the local read model can use the readiness checks in `ReadModelQueries`.

## Local queries

- Bookings use `createdAt >= since` for all statuses.
- No-shows use `noShowAt >= since` for bookings that recorded a no-show, including
  bookings whose current status changed.
- Faults use `reportedAt >= since`. The filtered overload accepts machine IDs
  from the caller. An empty set matches no machines. The unfiltered overload
  includes every machine. A future caller can resolve buildings via Core
  Service's `GET /machines`.
- A pending-proposal lookup matches the proposal kind and target ID. It serves
  as a local advisory check. Core Service enforces uniqueness when accepting
  proposals.

All time comparisons use UTC instants and inclusive boundaries. Temporal query
results are unmodifiable lists ordered by the relevant timestamp and then by ID, both
ascending. Filtering covers only data available in the local projection, whose
reconstruction depends on retained Kafka history.

Each query checks readiness before and after collecting its result and throws
`IllegalStateException` if either check fails. Store entries are immutable and
ConcurrentHashMap traversal is weakly consistent. A result can reflect updates
from different instants. The checks cannot detect a transient readiness change
between them or a change after the final check. They offer no atomic snapshot
across entries or topics.

## MCP tools

The server exposes Streamable HTTP at `http://127.0.0.1:8083/mcp`.

| Tool | Required arguments | Structured response |
|---|---|---|
| `ping` | None | Diagnostic text |
| `get_bookings` | `since` | `{ "bookings": [...] }`, filtered by creation time across all statuses |
| `get_noshows` | `since` | `{ "noShows": [...] }`, filtered by recorded no-show time |
| `get_device_errors` | `since`, `building` | `{ "deviceErrors": [...] }`, filtered by report time and building |

`since` must be an ISO 8601 timestamp with an explicit UTC offset or `Z`.
The lower bound is inclusive. `building` must be non-blank. The server
compares the entire identifier after stripping surrounding whitespace, using
locale-independent case normalization. Values such as `*` and `all` are
literal identifiers. Fault results report the authoritative building value from
Core Service's current inventory. A machine may have been in a different
building when the fault was originally reported.

Example `tools/call` requests after initializing the MCP session:

```json
{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"get_bookings","arguments":{"since":"2026-11-15T20:00:00+02:00"}}}
{"jsonrpc":"2.0","id":3,"method":"tools/call","params":{"name":"get_noshows","arguments":{"since":"2026-11-15T18:00:00Z"}}}
{"jsonrpc":"2.0","id":4,"method":"tools/call","params":{"name":"get_device_errors","arguments":{"since":"2026-11-15T18:20:00Z","building":"Wing B"}}}
```

Example fault response, showing `result.structuredContent`:

```json
{
  "deviceErrors": [
    {
      "faultId": 15,
      "machineId": 3,
      "machineName": "Washer 03",
      "building": "Wing B",
      "reportedBy": 7,
      "description": "Water does not drain",
      "reportedAt": "2026-11-15T18:20:00Z"
    }
  ]
}
```

A valid query with no matches returns an empty array in its structured response.
Booking results omit transition fields that have no recorded value.
Tool errors use MCP `isError: true` and text. Schema failures report the
invalid or missing parameter. Other validation failures use `INVALID_ARGUMENT`.
`READ_MODEL_NOT_READY` means the local projection is unavailable.
`CORE_SERVICE_UNAVAILABLE` indicates an HTTP or connectivity failure.
`CORE_SERVICE_INVALID_RESPONSE` indicates invalid inventory data.
`INTERNAL_ERROR` indicates an unexpected operation failure. Error messages
exclude the inventory response body, internal URLs, and stack traces.

All three data tools require readiness. Device errors also check readiness
before contacting Core Service. The diagnostic `ping` works independently.

### Core machine inventory

| Environment variable | Spring property | Default |
|---|---|---|
| `CORE_SERVICE_URL` | `core-service.base-url` | `http://localhost:8081` |
| `CORE_SERVICE_CONNECT_TIMEOUT` | `core-service.connect-timeout` | `2s` |
| `CORE_SERVICE_READ_TIMEOUT` | `core-service.read-timeout` | `3s` |

The REST client reads `GET /machines` once per device error request.

### Check with MCP Inspector

Start Core Service, Kafka and MCP Server locally. In MCP Inspector, select
Streamable HTTP, enter `http://127.0.0.1:8083/mcp`, and connect. List the tools
and run `ping`. Wait for `/actuator/health/readiness` to return HTTP 200 before
sending the data queries above. Inspect the structured content for successful
calls and the tool error for an invalid timestamp or missing building.

## Testing

Run from this directory with Java 21. On Windows, run these commands in Git Bash.

```bash
./mvnw test
./mvnw -Dtest=KafkaIntegrationTest test
./mvnw package
```

The integration class shares one embedded KRaft broker. Each test creates its own
topics and consumer groups through the `mcp.kafka.namespace` prefix and starts
the MCP application on a random local HTTP port. The production default prefix
is empty. The tests use no external broker, Core Service, PostgreSQL, or Docker.
Faults and replay delays are injected by a test-only booking store.

The broker tests cover event projection, validation, deduplication, retry and
offset commits, context restart, group rebalance, the Actuator endpoints and
the MCP ping. The graceful group rebalance uses a temporary test consumer.
Abrupt session loss and broker outage are outside this integration suite.
