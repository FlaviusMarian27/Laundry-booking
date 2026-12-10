# Laundry Booking integration report

## Scope and verification

The frontend runs on the `frontend-interface` branch. Changes are limited to `web-client/`. The integration follows the actual Spring controllers, request and response DTOs, service rules, Flyway migrations, Kafka listeners, and agent implementation. The architecture diagram, Stage 2 PDF, OpenAPI snapshot, and service documentation provided the intended flows.

**Verified** in the matrix means the client behaviour was exercised in Chrome against HTTP fixtures routed through Vite. Unit tests cover the centralized API client, booking state and time calculations. **Implemented** means there is working client code whose listed interaction had no specific browser assertion. **Unverified live** applies to all integrations requiring the real services. **Blocked** means the service lacks the required contract or authorization. **N/A** identifies service or operator workflows.

| Feature | Backend service and contract | Intended UI role | Starting point | Final frontend coverage | Status |
| --- | --- | --- | --- | --- | --- |
| Identity, sign-in, session lifecycle | Core account and session endpoints | Student, admin | Role selection | Unified sign-in, persistent student registration, server-side roles, protected navigation and logout | See [account verification](../core-service/AUTHENTICATION.md#verification) |
| Student profile | Core `GET /auth/profile`, `PUT /auth/profile` and PostgreSQL | Student | Local editor | Registration prefills names and email. Profile details and photo are saved under the signed-in account | See [account verification](../core-service/AUTHENTICATION.md#verification) |
| Inventory and machine status | Core `GET /machines` | Both | Fixed inventory | Live equipment cards and inventory table with type, building and maintenance status | Verified |
| Available time windows | Core `GET /machines/{id}/bookings` | Both | Local hourly slots blocked an entire machine when reserved | Derives open windows from active bookings, one-hour suggestions, custom UTC intervals, device schedule filter | Verified |
| Create booking | Core `POST /bookings` | Student | Local only | Validated confirmed writes, 409 feedback and refresh | Verified |
| Booking list, detail, history | Core `GET /bookings?userId=`, `GET /bookings/{id}` | Student, admin | Local only | Own active and past reservations, detail reads, admin lookup by user and booking, active overview across machines | Verified |
| Start booking | Core `POST /bookings/{id}/start` | Student | Missing | Current time window and `CREATED` state control the action, with server feedback and refresh | Verified |
| Cancel booking | Core `POST /bookings/{id}/cancel` | Student, admin | Local status and reason | Confirmation dialog, mutation guard, refresh and history | Verified |
| Reschedule, cancellation reasons | Core has create and cancel only, with reason recorded in Kafka by the backend | Student | Local move and custom reason | Replacement entry point keeps the original until the student explicitly cancels it after confirming a new reservation | Entry point verified. Atomic move and custom reasons blocked |
| No-show and student activity | Core scheduler and `GET /bookings?userId=` | Student, admin | Missing | Current state, history, activity page and in-page notices on refreshed status changes | Status display and refreshed change notice verified. Scheduler timing unverified live |
| Fault reporting | Core `POST /faults` | Student | Missing | Machine picker and 500-character description | Verified |
| Fault history | Core `GET /faults?machineId=` | Admin | Empty placeholder | Real per-machine fault reports with reporter ID and timestamp | Verified |
| Feedback | Core `POST /feedback`, `GET /feedback` | Student submits, admin reviews | Placeholder | 2,000-character form, recent seven-day count, raw entries with timestamps | Verified. Generated summary blocked |
| Browse proposals | Core `GET /proposals[?status=]`, `GET /proposals/{id}` | Admin | Local empty list | Status filters, target, reason, severity, creation and decision metadata | Verified |
| Approve and reject proposals | Core `POST /proposals/{id}/approve` and `/reject` | Admin | Local status change | Confirm decisions with the authenticated administrator, refresh proposals and equipment | Verified |
| Maintenance opening and closing | Core maintenance approval and `POST /machines/{id}/maintenance/close` | Admin | Missing | Open through approval, display effect on eligible bookings and close from inventory | Verified against fixture effects. Core transaction and Kafka events unverified live |
| Penalty approval | Core proposal decision | Admin | Local placeholder | Displays the recorded decision. Core has no enforcement | Verified rejection. Approval code shared with maintenance. Enforcement blocked |
| Device projection | Notification `GET /machines` | Admin/operator | Missing | Aggregate status, fault count and last fault time through a narrow proxy route | Verified |
| Booking and proposal copies | Notification `GET /bookings`, `GET /proposals` | Operator | Missing | Service diagnostic projections contain unscoped records. Browser operational views use Core | N/A |
| Notification delivery | Notification Kafka listeners and log-only `Notifier` | Student, admin | Missing | Booking state changes and action feedback are visible from Core. No inbox, delivery channel, or reminder scheduler exposed | Delivery blocked |
| System status | Core inventory reachability and MCP `GET /actuator/health/readiness` | Admin/operator | Missing | Displays inventory reachability, readiness, and temporary errors | Verified for success, failure and retry |
| Other operational endpoints | Core Swagger UI and OpenAPI JSON/YAML, MCP Actuator health/liveness/info | Operator | None | Remain operational endpoints. The frontend consumes readiness for replay visibility | N/A |
| Agent execution and MCP tools | Python CLI/scheduler, MCP Streamable HTTP `/mcp`, Core `POST /proposals` | Service/operator | Missing | Admins receive pending proposals in the Core registry. Students see maintenance and booking changes after approval | Browser receives proposal fixtures. Actual agent run unverified live. Chat blocked |
| User management, inventory CRUD, operating hours and global booking history | Core has no matching user, device CRUD, opening-hour or global history endpoints | Admin | Missing | Active bookings across machines, history by known user ID, maintenance controls | Unsupported operations blocked |

## API contracts and rules

Core uses JSON and returns UTC ISO instants. Application errors carry HTTP status and a ProblemDetail message. The frontend shows the error, refreshes relevant state on an unsuccessful mutation, and avoids automatic write retries after a timeout.

| Read or write | Input | Response and implemented rules |
| --- | --- | --- |
| `GET /machines` | None | `{id,name,type,building,status}[]`. Types `WASHER` and `DRYER`. Technical status `AVAILABLE` or `MAINTENANCE` |
| `GET /machines/{id}/bookings` | Machine ID | `CREATED` and `STARTED` bookings ending after the server clock |
| `POST /machines/{id}/maintenance/close` | Machine ID, no body | Updated machine. Valid from `MAINTENANCE` |
| `POST /bookings` | `{userId,machineId,startTime,endTime}` | 201 and booking. Existing user and available machine, start in the future, end after start, same-machine overlapping active states rejected by PostgreSQL |
| `GET /bookings?userId=`, `GET /bookings/{id}` | User or booking ID | List or single `{id,userId,machineId,startTime,endTime,status,startedAt}`. States `CREATED`, `STARTED`, `CANCELLED`, `NO_SHOW` |
| `POST /bookings/{id}/start` and `/cancel` | Booking ID, no body | Updated booking. Both require `CREATED`. Start checks the actual slot. The independent no-show scheduler defaults to ten minutes of grace and a 60-second polling delay |
| `POST /faults`, `GET /faults?machineId=` | `{machineId,reportedBy,description}` for writes, known machine ID for reads | Single or list `{id,machineId,reportedBy,description,reportedAt}`. Report text is required and capped at 500 characters. Reporting leaves the machine's technical status unchanged |
| `POST /feedback`, `GET /feedback` | `{userId,message}` for writes | Single or list `{id,userId,message,submittedAt}`. Text is required and capped at 2,000 characters |
| `GET /proposals[?status=]`, `GET /proposals/{id}` | Optional `PENDING`, `APPROVED`, or `REJECTED`, or proposal ID | List or single `{id,kind,targetId,reason,severity,status,createdAt,decidedBy,decidedAt}` |
| `POST /proposals/{id}/approve`, `/reject` | Proposal ID, `{decidedBy}` | Updated proposal. Core uses the authenticated administrator and locks the pending proposal. Maintenance approval marks the machine under maintenance and cancels eligible `CREATED` bookings. Already-started cycles continue. Penalty approval records a decision |
| `POST /proposals` | `{kind,targetId,reason,severity}` | Agent/MCP write, 201 and proposal. One pending proposal per kind and target. Maintenance needs severity and an available machine. Penalty defaults to `MEDIUM`. Reasons are capped at 500 characters |
| Notification `GET /machines` | None | `{machineId,status,faultCount,lastFaultAt}[]`. This is a Kafka projection, available only for machines observed in relevant events |
| MCP `GET /actuator/health/readiness` | None | Actuator status, including 503 while readiness conditions fail |

### Background workflows and documentation differences

- Core writes to PostgreSQL, uses Flyway's seeded IDs (admin 1, student 2), and publishes domain events after commit. Topics are `bookings.events` (created, cancelled, started, no-show), `devices.events` (fault, maintenance opened/closed), `feedback.events` (submitted), and `proposals.events` (created, approved, rejected). Kafka delivery is asynchronous. A commit can succeed before a failed publish.
- Notification consumes booking, device and proposal events, rebuilds its in-memory copies on startup, and logs messages for relevant live events. The Stage 2 PDF and root README describe delivery and scheduling as intended behaviour. There is no browser notification API, email, WebSocket, push, or reminder implementation in the checked source.
- MCP projects all four topics and exposes `ping`, `get_bookings`, `get_noshows`, `get_device_errors`, `propose_maintenance`, and `propose_penalty`. The latter two create pending Core records. Readiness reports its replay progress. The Python agent analyzes the previous local day, validates selected candidates, and maintains a SQLite journal for scheduled runs and proposal writes. Explicit execution is required for writes. The agent has no client-facing chat, and Vite routes only MCP readiness.
- The Core README describes start as limited to the grace period. `BookingService.start` directly checks `startTime <= now < endTime`. The no-show scheduler can remove eligibility independently. Reporting a fault records an event and does not directly open maintenance. `BookingResponse` has no cancellation reason or completion state. The browser moves expired `CREATED`/`STARTED` rows into history while retaining their server status.
- Core lacks user management, schedule configuration, machine CRUD, global booking history and penalty enforcement. The Compose file runs dependencies and optional services, while Core and Vite run on the host. There is no real hardware integration or payment flow.

### Frontend decisions and blockers

- The application opens one sign-in form. The Core session supplies identity and roles, and Core enforces ownership and access on protected operations. See [account and service boundaries](../core-service/AUTHENTICATION.md).
- Equipment availability comes from Core schedule gaps. One-hour suggestions and custom intervals are offered. The UI displays the browser's time zone and sends ISO UTC dates. Core determines the final result when competing writes race.
- Old mock booking records remain in browser storage and are not imported, since their machine IDs and statuses have no reliable mapping to Core. The profile uses Core. A replacement workflow does not modify the old booking and requires a separate cancellation. True rescheduling needs one atomic Core operation with the overlap and version checks. Custom cancellation reasons need a Core request and response contract.
- No-show messages and booking activity show observed Core state; cross-session delivery would require an authenticated user-scoped notification endpoint or stream. Admin booking history uses known user IDs, since Core has no global history or user directory. The feedback count is derived from timestamps and the list contains raw messages.
- The browser makes no MCP tool calls and contains no agent credentials. Operational diagnostics include the machine projection and MCP readiness only.

## Files and dependencies

| Change | Files |
| --- | --- |
| Application roles, navigation, layout and accessibility | `index.html`, `src/App.jsx`, `src/App.css`, `src/ui.jsx`, `src/display.js` |
| Student equipment, activity, profile integration, forms and booking workflows | `src/StudentDashboard.jsx`, `src/BookingPage.jsx`, `src/reservationState.js` |
| Admin operations | `src/AdminDashboard.jsx` |
| API, polling, status feedback and local proxy | `src/api.js`, `src/hooks.js`, `vite.config.js`, `.env.example` |
| Automated checks | `package.json`, `src/api.test.js`, `src/reservationState.test.js` |
| Removed unused frontend mock modules | `src/bookingStorage.js`, `src/equipment.js`, `src/useLaundryData.js` |
| Run instructions and integration report | `README.md`, `INTEGRATION.md` |

No frontend dependencies or lockfile changes were required. PDF.js and Playwright Core ran from temporary tooling outside the checkout for document inspection and browser verification.

## Verification results

| Check | Result |
| --- | --- |
| `npm run build` | Passed |
| `npm run lint` | Passed |
| `npm test` | 8 passed |
| Browser (Chrome, production build with Vite preview) | Passed against HTTP fixtures for role navigation, student booking/detail/start/cancel/history, validation and 409 recovery, fault and feedback forms, local profile save, admin inventory and reservation filters/lookup/cancel, fault and feedback review, proposal filtering/details/approval/rejection, maintenance close, projection and readiness diagnostics. No uncaught browser errors |
| Responsive browser checks | No page-level horizontal overflow at 320, 390, 768 and 1280 px in exercised inventory/booking/admin table views |
| Real service end-to-end | Unverified. Core, notifications, MCP, PostgreSQL and Kafka were unreachable on their local ports. Available Java was 8 and Docker was unavailable. Fixtures validate browser and proxy behaviour only |

## Manual presentation checklist

Use the [local setup](README.md) with synthetic data.

1. Sign in as a student. Show the real washer/dryer inventory and building labels. Open a device, select a future slot, and save it. Show the booking detail and date/time. Try the same slot and show that the schedule blocks it or that a stale request returns a readable conflict.
2. Open a booking and choose another interval. Create the replacement, show both records, then cancel the original from the list and find it in **Istoric**. Use **Am început** on a booking during its slot. For a no-show demonstration, use the shortened scheduler settings from the [service demo](../docs/mcp-agent-demo.md) and refresh **Activitate**.
3. Submit a fault and feedback as the student. Sign out and authenticate as an administrator. Find the report with the device filter and the message in **Feedback**.
4. Open **Rezervări**, show the active schedule by equipment, then look up user 2 and a specific reservation ID. Optionally cancel a synthetic `CREATED` booking from the admin view.
5. Produce one pending maintenance proposal and one penalty proposal with the documented MCP Inspector demo. Show the pending filter and proposal details. Reject the penalty. Keep a future booking on the maintenance device, approve maintenance, then verify the machine status and cancellation in the student history.
6. Close maintenance in **Echipamente** and confirm the student can once again view slots for the device. Open **Sistem** and show Core reachability, MCP readiness and the notification machine projection. Show notification logs in the separate service terminal.
7. Demonstrate the agent separately using the documented dry run or configured execution mode. Return to the proposal view for any pending records that were produced.
8. At a narrow viewport, verify that student navigation and slot controls remain usable and admin tables can scroll. Log out and confirm that the next role opens its own home view.
