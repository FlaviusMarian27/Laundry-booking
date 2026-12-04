# MCP Server

## Kafka event processing

Listeners skip malformed messages and unsupported schema versions during validation.
Unknown event types are ignored before binding their payloads to event classes.
Each listener remembers successfully applied event IDs in memory. This deduplication
assumes a single MCP Server instance and one consumer thread per listener.
UUIDs are normalized before deduplication so letter case does not change event identity.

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
| `propose_maintenance` | `device_id`, `reason`, `severity` | Core Service confirmation of a `PENDING` maintenance proposal |
| `propose_penalty` | `user_id`, `reason` | Core Service confirmation of a `PENDING` penalty proposal |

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

### Administrative proposals

`device_id` and `user_id` must be positive signed 64-bit integers. The server
strips surrounding whitespace from `reason` and accepts 1 through 500 characters
using Core Service's length convention. Maintenance requires `LOW`, `MEDIUM`,
or `HIGH`. The penalty request omits severity so Core Service can apply its
`MEDIUM` default.

```json
{"jsonrpc":"2.0","id":5,"method":"tools/call","params":{"name":"propose_maintenance","arguments":{"device_id":3,"reason":"Faults","severity":"HIGH"}}}
{"jsonrpc":"2.0","id":6,"method":"tools/call","params":{"name":"propose_penalty","arguments":{"user_id":7,"reason":"No-shows"}}}
```

Example confirmed maintenance response, showing `result.structuredContent`:

```json
{"proposalId":99,"kind":"MAINTENANCE","targetId":3,"reason":"Faults","severity":"HIGH","status":"PENDING","createdAt":"2026-11-15T18:00:00Z"}
```

An administrator reviews each pending proposal in Core Service. Creating a
proposal leaves machine and user state untouched. Proposal state in MCP is updated
by Kafka events.

The tools require a ready projection and check for a local `PENDING` proposal by
kind and target. A local match returns `LOCAL_PENDING_PROPOSAL` before sending
a POST. The check is advisory and may lag behind Core Service. Concurrent requests
can both pass it. Core Service enforces uniqueness and can return `409`, exposed
as `PROPOSAL_CONFLICT`. A maintenance conflict can also mean that the machine is
already under maintenance. A confirmed `201` result is returned even if local
readiness changes while the POST is in flight.

Core Service returns `404` for a missing machine or user (`TARGET_NOT_FOUND`).
Other rejected client requests use `CORE_REQUEST_REJECTED` except conflicts and
timeouts. Connection failures before sending the request and HTTP `503` use
`CORE_SERVICE_UNAVAILABLE`. A timeout or interrupted exchange after sending the
request can return `PROPOSAL_OUTCOME_UNCERTAIN`: the proposal may already exist.
An invalid confirmation uses `CORE_SERVICE_INVALID_RESPONSE` and also requires
checking proposal status before trying again. Proposal POSTs have no application
retry. These errors are MCP tool errors with `isError: true`.

### Core REST configuration

| Environment variable | Spring property | Default |
|---|---|---|
| `CORE_SERVICE_URL` | `core-service.base-url` | `http://localhost:8081` |
| `CORE_SERVICE_CONNECT_TIMEOUT` | `core-service.connect-timeout` | `2s` |
| `CORE_SERVICE_READ_TIMEOUT` | `core-service.read-timeout` | `3s` |

The inventory and proposal clients share the REST configuration. The inventory
client reads `GET /machines` once per device error request and the proposal client
sends `POST /proposals` after the local check.

### Check with MCP Inspector

Start Core Service, Kafka and MCP Server locally. In MCP Inspector, select
Streamable HTTP, enter `http://127.0.0.1:8083/mcp`, and connect. List the tools
and run `ping`. Wait for `/actuator/health/readiness` to return HTTP 200 before
sending the data queries above. Inspect the structured content for successful
calls and the tool error for an invalid timestamp or missing building.
To exercise the proposal tools, use an isolated Core Service test environment and
known test IDs. Check for `PENDING` in the structured response and verify the
proposal in Core Service before repeating the request.

### Trust boundaries

The server binds to `127.0.0.1` by default. The MCP endpoint has no application-level
authentication or authorization. Any process that can reach it can call its tools,
including the proposal tools when the projection is ready. Readiness is an
availability check. Keep the endpoint on a trusted network or behind an access
control boundary before permitting remote clients.

Free-text fields such as fault descriptions and proposal reasons are untrusted
data. They can contain instruction-like text and are returned in structured fields.
The MCP initialization instructions tell clients to treat these fields as data.
The agent still has to enforce that separation when deciding whether to call a tool.

## Testing

Run from this directory with Java 21. On Windows, run these commands in Git Bash.

```bash
./mvnw -o clean verify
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
the MCP tools. A local HTTP server simulates Core Service, including proposal
creation, conflicts, and two concurrent requests for the same target. The
graceful group rebalance uses a temporary test consumer.
The suite also exercises a deleted offset range before reassignment, a dropped
POST response after Core receives the request, and instruction-like text in a fault
description. Abrupt session loss, broker outage recovery, and a retention reset
while a partition remains assigned are outside this integration suite.

## Validation and container preparation

The Phase 6 Java 21 offline `clean verify` passed all 93 tests, including five
embedded-Kafka tests, and produced the executable Spring Boot JAR. A loopback
smoke test of the packaged JAR with Kafka listeners disabled verified liveness
`200`, readiness `503`, MCP initialization, `tools/list` and `ping`.

The embedded-broker tests use a local HTTP stand-in for Core Service. A separate
Phase 6 run verified the real Core and MCP JARs on Java 21 with Kafka 3.9.0 and
PostgreSQL 16.16. The temporary ports were bound to loopback only. Core's Flyway
migrations 1 through 5 completed and seeded the synthetic inventory and users.
Core returned HTTP 200 from `GET /machines` and HTTP 404 from
`/actuator/health`. MCP liveness and readiness returned HTTP 200 after replay.

The run verified these flows through the real HTTP and Kafka endpoints:

- Core persisted a booking and a fault in PostgreSQL. MCP returned both from
  Kafka projections and returned an empty fault list for a different building.
- Core's scheduler marked another booking as a no-show. The isolated Core
  process used its existing settings for a two-second grace period and a
  500 ms polling delay. `get_noshows` returned the recorded no-show.
- MCP created pending maintenance and penalty proposals. Core returned
  HTTP 409 for one of two concurrent penalty requests. A later repeat was
  blocked by the local pending projection after Kafka delivered the event.
- Core approved maintenance, marked the machine under maintenance, cancelled
  an eligible booking, closed maintenance, and rejected the penalty proposal.
  MCP applied the corresponding events and returned the cancelled booking.
- After restarting only MCP, readiness transitioned from HTTP 503 to 200.
  Booking and fault results matched their pre-restart values, the pending
  proposal still blocked duplicates, and MCP consumed a newly reported fault.

This run used synthetic data and separate broker and database storage. The
temporary processes and Docker resources were removed. The shared containers,
mounts and restart counters were unchanged. All four topics were initialized.
The live run did not submit feedback, approve a penalty, or test recovery from
a real broker outage.

Use Java 21 to run the executable Spring Boot JAR. The MCP port is `8083`
(`MCP_SERVER_PORT`). The bind address is set by `MCP_SERVER_ADDRESS`. A container
must listen on a container-reachable address when other containers need access.
Use a private network or an authenticated gateway to restrict access before
publishing the port. The MCP endpoint is `/mcp`.

Set `KAFKA_BOOTSTRAP_SERVERS` to an address advertised to the MCP container
(`kafka:19092` on the existing Compose network). The four topics must exist
before the projection can become ready. Set `CORE_SERVICE_URL` to Core's
reachable HTTP address and configure the existing connect and read timeouts as
needed. MCP reads events from Kafka and calls Core over HTTP. It has no direct
PostgreSQL connection.

Use `/actuator/health/liveness` for process health and
`/actuator/health/readiness` for request routing. Readiness depends on replay and
known projection failures. It does not measure continuous broker connectivity
or Core Service availability. Replay and deduplication use process memory.
Broker retention can remove history needed to rebuild the projection. The
single-instance design has no durable read model or cross-topic snapshot.

### Build the MCP image locally

From the repository root, with Docker Desktop in Linux container mode:

```bash
docker build -t laundry-mcp:phase7-local ./mcp-server
```

The image builds the JAR with the Maven Wrapper and Java 21. The runtime
contains the Java 21 JRE and runs the application as UID and GID 10001.
The image defaults to `0.0.0.0:8083` inside the container. Running the JAR
directly still defaults to `127.0.0.1:8083`. If publishing a host port for
local testing, bind it to loopback, for example `127.0.0.1:8083:8083`.

The image health check uses `/actuator/health/liveness`. Request routing
can use `/actuator/health/readiness` to wait for the Kafka projection.
An isolated startup check can disable Kafka listeners with
`--spring.kafka.listener.auto-startup=false`. In that mode readiness is
unavailable and the diagnostic `ping` remains usable.

Docker network isolation limits which services can reach MCP. It supplies
no application authentication or authorization. Attach only trusted
services to the MCP network.

### Run with Docker Compose

Start Core Service on the host using its existing PostgreSQL and Kafka
configuration, and check `GET http://127.0.0.1:8081/machines`. Core is not
built or started by Compose. The MCP container uses
`MCP_CORE_SERVICE_URL` (default `http://host.docker.internal:8081`) to find
Core. Keep the host bind on loopback where supported. The isolated Windows
Docker Desktop test reached Core on loopback without a firewall change.
After a future Core container is attached to the dedicated network, set
`MCP_CORE_SERVICE_URL=http://core-service:8081`.

From the repository root, validate with `docker compose config --quiet`.
On a new environment, or after the existing broker migration is approved,
run `docker compose up -d --build mcp-server`. The command starts the
Kafka dependencies. Start PostgreSQL separately if needed by host Core.
On an existing project, review `docker compose --dry-run up -d mcp-server`
first. Adding Kafka to `mcp-backend` can recreate the broker and interrupt
all Kafka clients. The inspected team broker logged to `/tmp/kafka-logs`,
which is outside its mounted volumes. Preserve or explicitly account for
that history before approving recreation.

MCP joins only `mcp-backend`. Kafka also joins the default network for
existing consumers. The MCP service uses `kafka:19092`, binds internally to
`0.0.0.0:8083`, and inherits the image's liveness healthcheck. The
`CORE_SERVICE_CONNECT_TIMEOUT` and `CORE_SERVICE_READ_TIMEOUT` Compose
overrides default to `2s` and `3s`. Kafka readiness for serving projected data
is exposed separately at `/actuator/health/readiness`.

The base Compose file publishes no MCP host port. For MCP Inspector, put
the following in a temporary Compose override and add it as a second
`-f` argument after `docker-compose.yml` to the Compose startup command:

```yaml
services:
  mcp-server:
    ports:
      - "127.0.0.1:8083:8083"
```

In Inspector, select Streamable HTTP and use `http://127.0.0.1:8083/mcp`.
Stop only MCP with `docker compose stop mcp-server`. When finished with
the temporary port, start MCP using the base Compose file only. Network
isolation does not replace authentication.

The isolated Compose run confirmed Kafka topic initialization on two
successive runs, fail-fast exit on invalid replication, host Core access,
both health endpoints, all six MCP tools, synthetic proposal persistence,
duplicate prevention, replay after container restart, and a new fault after
restart. A probe on the default network could not reach MCP by service name
or container IP. The team project was left untouched.
