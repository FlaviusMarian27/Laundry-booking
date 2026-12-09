# Laundry Booking web client

React and Vite frontend for the Laundry Booking university demonstration. Students register with Core and use their own accounts. Start Core with the local profile to enable the seeded administrator for the demonstration. [Account and session details](../core-service/AUTHENTICATION.md)

## Run locally on Windows

Use Node.js 24 with npm, JDK 21, and Docker Desktop with Compose. The optional agent also requires Python 3.12. Run the initial commands from the repository root in PowerShell.

### 1. Start PostgreSQL, Kafka, and the notification service

```powershell
if (!(Test-Path .env)) { Copy-Item .env.example .env }
# Edit the root .env and set POSTGRES_PASSWORD.
docker compose config --quiet
docker compose up -d --wait postgres kafka
docker compose up -d --build notification-service
```

Compose starts `kafka-init` before the notification consumer. Kafka UI is optional and can be started with `docker compose up -d kafka-ui`.

### 2. Start Core on the host

Open a new PowerShell terminal at the repository root. Use the same PostgreSQL username, database, and password as the Compose configuration.

```powershell
Set-Location core-service
$secret = Read-Host 'Local PostgreSQL password' -AsSecureString
$env:POSTGRES_PASSWORD = [System.Net.NetworkCredential]::new('', $secret).Password
$secret.Dispose()
$env:POSTGRES_DB = 'laundry'
$env:POSTGRES_USER = 'laundry'
$env:KAFKA_BOOTSTRAP_SERVERS = '127.0.0.1:9092'
$env:SPRING_PROFILES_ACTIVE = 'local'
try {
    .\mvnw.cmd spring-boot:run '-Dspring-boot.run.arguments=--server.address=127.0.0.1'
} finally {
    Remove-Item Env:POSTGRES_PASSWORD
}
```

If the Windows wrapper fails, use Git Bash and `./mvnw spring-boot:run` with the same environment and Spring arguments. In another terminal run `Invoke-RestMethod http://127.0.0.1:8081/machines` to confirm that migrations completed and Core is serving the inventory.

### 3. Start MCP and optionally the agent

Run MCP on the host so the frontend can read its loopback readiness endpoint. In another terminal at the repository root:

```powershell
Set-Location mcp-server
$env:KAFKA_BOOTSTRAP_SERVERS = '127.0.0.1:9092'
$env:CORE_SERVICE_URL = 'http://127.0.0.1:8081'
.\mvnw.cmd spring-boot:run
```

Check readiness in a separate terminal with `Invoke-RestMethod http://127.0.0.1:8083/actuator/health/readiness`. For the complete agent demonstration, use the repository's existing [agent setup guide](../docs/mcp-agent.md#instalare-și-rulare) and [demo script](../docs/mcp-agent-demo.md). The default agent run is a dry run. The same-day offline demo creates pending proposals through MCP Inspector using synthetic records. Live writes from the agent require the explicit execution mode and a configured OpenRouter provider. Keep its credentials in the agent process environment only.

### 4. Start the frontend

In another terminal at the repository root:

```powershell
Set-Location web-client
npm ci
npm run dev -- --host 127.0.0.1 --port 5173 --strictPort
```

Open `http://127.0.0.1:5173`. Registration and sign-in use Core. The administrator's **Sistem** page also uses the notification and MCP services.

For the built client, run `npm run build` and `npm run preview -- --host 127.0.0.1 --port 4173 --strictPort`. Stop local terminals with Ctrl+C. From the repository root, `docker compose stop` stops the associated containers and retains their data.

## Frontend configuration

The defaults in [vite.config.js](vite.config.js) proxy requests from the same origin during development and preview. Copy [.env.example](.env.example) to `.env.local` inside `web-client/` if local destinations differ, then restart Vite.

| Browser path | Default destination |
| --- | --- |
| `/api/*` | `http://127.0.0.1:8081/*` |
| `/operations/machines` | `http://127.0.0.1:8082/machines` |
| `/operations/readiness` | `http://127.0.0.1:8083/actuator/health/readiness` |

For a separate local static server, configure the same reverse-proxy mappings or build with the public URL overrides in `.env.example`. Direct browser requests require matching CORS origins, while the projections and MCP readiness use the same-origin proxy by default. Keep the demo on loopback or an isolated environment. The `VITE_` variables are public browser configuration.

## Verify

```powershell
npm run lint
npm test
npm run build
```

See the [integration report and demonstration checklist](INTEGRATION.md).
See the [AI proposal review and Windows agent commands](ACCOUNTS-AND-AGENT.md).
