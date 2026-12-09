# Accounts and AI assistant

## What is available

| Workflow | Current frontend | Status |
| --- | --- | --- |
| Student registration and sign-in | Romanian account screens with **Creează un cont**, backed by Core and PostgreSQL. | See [account verification](../core-service/AUTHENTICATION.md#verification). |
| Administrator sign-in | Dedicated sign-in form backed by a Core administrator session. | See [local setup and account verification](../core-service/AUTHENTICATION.md). |
| AI proposal review | **Asistent AI** in the administrator dashboard shows pending proposals from Core. It supports polling, manual refresh, retry, minimize, expand, close and a link to the existing proposal registry for decisions. | Verified for live reads and empty state. Retry verified using a simulated HTTP error followed by a live response. |
| Conversational assistant | The panel describes the agent's available functions. | Chat, messages, conversation history and chat-initiated booking operations are blocked because the agent has no conversational interface or booking tools. |

Core exposes `GET /proposals?status=PENDING`. The current registry also uses `GET /proposals`, `GET /proposals/{id}`, and `POST /proposals/{id}/approve` or `/reject`. The panel sends read requests only. The existing registry retains explicit confirmation for decisions. Core records the deciding administrator from the authenticated session.

The existing agent reads fault and no-show data for the previous configured local day, evaluates eligible candidates, and optionally writes pending maintenance and penalty proposals. Its CLI supports manual analysis, scheduled analysis and explicit execution. Its MCP client uses Streamable HTTP on the private `/mcp` route. The server exposes `ping`, `get_bookings`, `get_noshows`, `get_device_errors`, `propose_maintenance` and `propose_penalty`. MCP's booking reads are operational projections with no authenticated student scope. The proposal tools write to Core via `POST /proposals`. There is no tool to create or cancel student reservations. The browser does not call MCP tools or receive provider credentials.

## Agent transport

A minimal authenticated operator adapter could expose an authorized, bounded, read-only analysis action and structured run results by calling the existing agent workflow server-side. It would reuse the current model, keep secrets server-side, and require a separate authorized operation for writes. Interactive student chat additionally requires a conversational workflow with a documented message contract and an allowlist of user-scoped capabilities. If booking writes are added, present the exact proposed change, require explicit confirmation on the server and refresh the corresponding Core views after confirmation. The scheduled CLI alone has no input or output contract for a conversation.

## Start the existing agent on Windows

Run the following PowerShell commands from the repository root with the existing Compose MCP server running.

```powershell
docker compose exec -T mcp-server wget -qO- http://127.0.0.1:8083/actuator/health/readiness
docker compose --profile agent build agent
docker compose --profile agent run --rm --no-deps -e LLM_PROVIDER=mock -e AGENT_JOURNAL_PATH=/tmp/laundry-demo.sqlite3 agent --dry-run
```

The dry run reads the live MCP projection and prints the analysis report. The repository's deterministic decision provider needs no API key. The report can legitimately contain zero candidates because analysis uses the previous local day. Compose MCP is reachable inside Docker, so this procedure does not need a published MCP port on Windows.

For OpenRouter inference, open a dedicated PowerShell terminal at the repository root and use a masked runtime prompt. `LLM_MODEL` can optionally identify a project-supported free model with structured output. `MCP_URL` is set by Compose. Keep `LLM_API_KEY` out of frontend variables.

```powershell
$agentKey = Read-Host 'OpenRouter API key' -AsSecureString
$env:LLM_API_KEY = [System.Net.NetworkCredential]::new('', $agentKey).Password
try {
    docker compose --profile agent run --rm --no-deps agent --dry-run
} finally {
    Remove-Item Env:LLM_API_KEY
    $agentKey.Dispose()
}
```

For the optional daily dry-run scheduler, use `docker compose --profile agent up -d --no-deps agent` while the key is available in that terminal. Use `docker compose --profile agent logs -f agent` to see the run. Writing proposals requires the explicit `--execute` mode with OpenRouter. Use the existing [isolated demo guide](../docs/mcp-agent-demo.md) for controlled proposal creation and maintenance effects.

## Demo checklist

1. Follow the [account checklist](../core-service/AUTHENTICATION.md#presentation-checklist) to verify registration and sign-in.
2. Sign in as a student. Open `#assistant` in the same tab and verify that it redirects to the student dashboard. Use **Ieșire** to sign out.
3. Sign in as an administrator and open **Asistent AI**. Check the pending preview or empty state. Minimize, expand, refresh, open the registry, return and close the panel. Repeat at a narrow viewport and log out.
4. Run the existing agent in dry-run mode. Compare its terminal report with the current Core proposal registry. A dry run performs no proposal writes. For a populated demonstration, prepare synthetic data and follow the isolated MCP/agent guide. Refresh **Asistent AI**, then use the existing registry to approve or reject a synthetic pending proposal with confirmation.
5. After a conversational backend exists, send a supported real message, exercise its unavailable and invalid-request states, check student ownership and role isolation, confirm a synthetic write, and verify that the relevant dashboard list refreshes.

## Verification and files

- `npm run build` and `npm run lint` passed. `npm test` passed all 8 tests.
- Headless Chrome exercised the built frontend through Vite against real Core inventory, bookings and pending proposals, plus the real notification machine projection. Core returned an empty pending list. The proposal panel was checked at 320, 390, 768 and 1200 px. No database writes were performed during the agent-panel check.
- MCP readiness returned `UP` inside the running Docker container. The existing optional host-side MCP diagnostic on **Sistem** may be unavailable because Compose does not publish port 8083. **Asistent AI** uses Core and is independent of that diagnostic.
- The actual Python agent image built and ran a disposable CLI dry run against the live MCP projection. It reported complete analysis, zero candidates and zero writes. OpenRouter inference, proposal writes, credential checks and conversational responses were not verified.
- Frontend files changed in this follow-up are `src/AccountAccess.jsx`, `src/AgentPanel.jsx`, `src/App.jsx`, `src/App.css`, `src/AdminDashboard.jsx`, `README.md`, and this report. No dependencies were added. No running service was stopped or restarted.
