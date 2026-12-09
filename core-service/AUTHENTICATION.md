# Laundry Booking accounts

Students register with a first name, last name, email and a matching password confirmation. Core stores both names separately and assigns the student role. Students and administrators use the same Romanian login form, and Core returns the authenticated role. Browser refresh restores the session, and both dashboards return to login after logout.

## Restart on Windows PowerShell

In the terminal already running Core, press **Ctrl+C**. Keep the existing database and Kafka environment for that terminal. From `core-service`, run:

```powershell
$env:SPRING_PROFILES_ACTIVE = 'local'
.\mvnw.cmd spring-boot:run
```

Flyway applies pending migrations through V7 to the existing PostgreSQL database on startup. The local profile configures the seeded administrator as `admin` / `admin`. If you already use additional Spring profiles, include `local` in the comma-separated list. Leave your Docker services and existing frontend running. To start Vite from a new terminal at the repository root, use `Set-Location web-client` followed by `npm run dev`.

If the Windows wrapper cannot find its Maven distribution, run the same Maven Wrapper through Git Bash with your existing PowerShell environment and JDK 21:

```powershell
& "$env:ProgramFiles\Git\bin\bash.exe" ./mvnw spring-boot:run
```

## API and data changes

| API | Access and result |
| --- | --- |
| `GET /auth/csrf` | Returns a session-bound request token. Include it in `X-CSRF-TOKEN` on browser POST and PUT requests. |
| `POST /auth/register` | Takes `firstName`, `lastName`, `email`, `password`, and `passwordConfirmation`. Returns 201, 400 for invalid input, or 409 for a duplicate email. |
| `POST /auth/login` | Takes `identifier` and `password`. Returns `{id,name,role}` and the session cookie, or 401 for incorrect credentials. Students sign in by email. |
| `GET /auth/session` | Returns the signed-in identity or 401. |
| `POST /auth/logout` | Invalidates the session, clears the cookie, and returns 204. |
| `GET /auth/profile`, `PUT /auth/profile` | Student session only. Returns the signed-in student's names, email, optional username and profile details. Updates accept names, faculty, specialization, academic year, dorm and photo. The session determines the account ID and email stays read-only. |
| `GET /machines/{id}/availability` | Authenticated busy intervals with start and end times. Full machine schedules remain on the existing administrator-only `/machines/{id}/bookings` route. |
| Booking, fault and feedback writes | The existing requests retain their actor fields. Core checks those fields against the session and uses the authenticated ID for writes. Students can list, view, start and cancel only their own bookings. |
| Administrator methods | Core restricts full schedules, fault and feedback review, proposal reads and decisions, and maintenance closure to administrator sessions. A decision derives `decidedBy` from the session even if the body supplies a different value. |

V6 adds nullable `username` and `password_hash`, plus `local_demo` and case-insensitive unique indexes. Earlier migrations and reference IDs stay in place. The local-profile seed configures the existing administrator row only while it has no username and password. Its salted PBKDF2 hash survives subsequent starts. Demo administrator login requires the local profile and a loopback connection. Existing seeded users without credentials remain in the database with their booking history.

V7 stores separate names and editable student profile details in PostgreSQL. Older registrations stored only the combined name. V7 keeps that value and initially splits it at the first space. Students can correct compound names in **Profil**. Optional details from the previous browser profile appear as a draft when the server profile has no supplemental details. **Salvează profilul** copies the draft into the signed-in account.

Spring Security enforces authorization and CSRF checks. Login rotates the servlet session ID, and the cookie is HttpOnly and SameSite=Lax. Sessions expire after 30 minutes of inactivity and are invalidated when Core restarts. Account credentials, profile data and bookings persist in PostgreSQL. For an HTTPS deployment, enable `SERVER_SERVLET_SESSION_COOKIE_SECURE=true`, configure deployment-appropriate origins, and provision an administrator separately. The frontend stores neither passwords nor session tokens in browser storage.

### Existing service boundaries

The local profile retains legacy MCP proposal ingestion at Core `POST /proposals` for cookie-free non-browser callers. There is no service-level identity on that path. Browser and session callers require administrator authorization. Proposal reads, approvals and rejections require administrator authorization in every profile. Legacy ingestion is disabled outside `local` pending a service credential for MCP. The agent, MCP server and assistant panel implementation were outside this change.

The notification service's raw copies keep their existing access model. Core authorizes the application's booking views. The notification projections expose operational data on port 8082 and should stay on a trusted network. Neither service's operational endpoints should be shared alongside the local demo credentials.

## Changes by file

| Area | Files |
| --- | --- |
| Core account flow | `auth/AccountController.java`, `auth/AccountService.java`, `auth/StudentProfileUpdate.java`, `auth/AccountPrincipal.java`, `auth/SecurityConfig.java`, `auth/LocalAdminSeed.java` |
| Storage and configuration | `model/User.java`, `repository/UserRepository.java`, `resources/db/migration/V6__account_credentials.sql`, `resources/db/migration/V7__student_profiles.sql`, `resources/application.yaml`, `config/WebConfig.java` |
| Core role and ownership enforcement | `controller/BookingController.java`, `controller/MachineController.java`, `controller/FaultController.java`, `controller/FeedbackController.java`, `controller/ProposalController.java`, `service/BookingService.java` |
| Dependency | `pom.xml` adds Spring Boot's managed Spring Security starter for session security, CSRF, route authorization, and password hashing. Java and Maven Wrapper settings are unchanged. |
| Backend checks | `CoreServiceApplicationTests.java`, `scripts/smoke-test.ps1` |
| Frontend account flow | `src/AccountAccess.jsx`, `src/App.jsx`, `src/App.css`, `src/routes.js`, `src/api.js`, `src/api.test.js` |
| Frontend dashboard and profile | `src/AdminDashboard.jsx`, `src/StudentDashboard.jsx`, `src/StudentDashboard.css`, `src/StudentProfile.jsx`, `src/BookingPage.jsx`, `src/profileStorage.js` |
| Documentation | This report and the Core and web client READMEs |

The unified login and profile update changed `AccountController.java`, `AccountService.java`, `StudentProfileUpdate.java`, `SecurityConfig.java`, `User.java`, `V7__student_profiles.sql`, the Core test and PowerShell smoke script. The frontend update changed `AccountAccess.jsx`, `App.jsx`, `App.css`, `routes.js`, `api.js`, `api.test.js`, `StudentDashboard.jsx`, `StudentDashboard.css`, `StudentProfile.jsx` and `profileStorage.js`. This report and the frontend integration report document the new behavior.

## Presentation checklist

1. Open **Creează un cont** from the login page and demonstrate password visibility, mismatched passwords, valid registration and duplicate email rejection.
2. Try a wrong password, then sign in with the new student credentials. Open **Profil** to verify the registered names and email. Refresh the browser, create a reservation, and view it in **Rezervările mele**.
3. Sign out, sign in as another student, and verify that the first student's booking is absent. A request to view or cancel it by ID should return 404. The administrator proposal registry should return 403 for a student session.
4. On the same login page, try a wrong password, then sign in with the local administrator credentials. Review schedules, faults, and feedback. On disposable test data, approve or reject a proposal, check maintenance state, and close maintenance if applicable.
5. Sign out and confirm that private views require another sign-in. After a Core restart sign in again and confirm that the original account and reservation are still present.
6. On the isolated test stack, review the notification projection after a booking change to confirm Kafka propagation.

## Verification

- Maven `verify` passed using JDK 21 and isolated PostgreSQL 16. Both backend tests passed, including profile ownership, registration, CSRF, password hashing and rejection of student access to administrator operations. Flyway applied V7 to the populated V6 test database.
- The authenticated Windows PowerShell smoke suite passed 59 checks against a real Core process, including booking conflicts, administrative decisions, maintenance, CORS, and logout.
- Headless Chrome exercised the built frontend through Vite against real Core. It verified registration, password visibility, wrong-password rejection, session restoration on refresh, student and administrator dashboards, booking creation with the student's identity, logout and no horizontal overflow at 320, 390, 768 and 1200 px. API checks confirmed server-side ownership, role restrictions, anonymous rejection, availability redaction and session-ID rotation.
- Headless Chrome verified the unified sign-in page, both role redirects and profile isolation for two different registered students. It checked the registered compound names and email, profile editing and photo upload, refresh, logout, and persistence after restarting Core. The administrator authenticated with the local profile and was rejected when the profile was disabled.
- A separate Kafka broker and notification consumer projected the booking's maintenance cancellation correctly. The existing Compose services, database and `.env` were not changed during verification.
- Frontend build and lint passed, and all 11 frontend automated tests passed.
