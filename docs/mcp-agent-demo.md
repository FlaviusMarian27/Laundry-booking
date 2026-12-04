# Demonstrație MCP, agent și flux administrativ

Folosiți un Docker engine de test dedicat sau o mașină izolată, cu broker, bază și jurnal proprii și numai date sintetice. Un nume Compose diferit pe același engine nu evită porturile și numele fixe. [Ghidul de instalare](mcp-agent.md#instalare-și-rulare)

## 1. Porniți serviciile și verificați health

Urmați ruta **A** din ghid. În terminalul Core, păstrați variabilele bazei și brokerului izolat și folosiți următoarea comandă pentru a demonstra rapid no-show-urile:

```powershell
& "$env:ProgramFiles\Git\bin\bash.exe" ./mvnw spring-boot:run '-Dspring-boot.run.arguments=--server.address=127.0.0.1 --laundry.booking.noshow-grace=2s --laundry.booking.noshow-check-ms=500'
```

Porniți MCP în alt terminal și verificați, apoi deschideți Inspector:

```powershell
Invoke-RestMethod http://127.0.0.1:8081/machines
Invoke-RestMethod http://127.0.0.1:8083/actuator/health/liveness
Invoke-RestMethod http://127.0.0.1:8083/actuator/health/readiness
npx @modelcontextprotocol/inspector
```

**Rezultat așteptat.** Inventarul Core conține clădirile A și B. Liveness este 200, iar readiness devine 200 după replay. Dacă replay-ul durează suficient, observați readiness 503 înainte de 200. În Inspector selectați **Streamable HTTP** și conectați `http://127.0.0.1:8083/mcp`. Lista conține cele trei instrumente de citire, cele două de propuneri și `ping`. Apelați `ping`, care poate răspunde inclusiv în timpul replay-ului.

## 2. Creați evenimente prin Core și urmăriți proiecțiile

Comenzile presupun o bază nouă cu datele inițiale din migrări, care includ administratorul sintetic `1`, studentul sintetic `2` și mașinile `1`–`4`. Confirmați inventarul înainte de prima scriere și evitați trecerea peste miezul nopții în fusul demo până la testul cu ceas injectat.

```powershell
$core = 'http://127.0.0.1:8081'
$since = [DateTimeOffset]::UtcNow.AddMinutes(-1).ToString('o')
function Core-Post($path, $body) {
    Invoke-RestMethod -Uri "$core$path" -Method Post -ContentType 'application/json' -Body ($body | ConvertTo-Json -Compress)
}
1..2 | ForEach-Object {
    Core-Post '/faults' @{machineId=1; reportedBy=2; description="Synthetic fault $_"}
}
$start = [DateTimeOffset]::UtcNow.AddSeconds(25)
$noShows = foreach ($machine in 2,4) {
    Core-Post '/bookings' @{
        userId=2; machineId=$machine
        startTime=$start.ToString('o'); endTime=$start.AddMinutes(30).ToString('o')
    }
}
$future = [DateTimeOffset]::UtcNow.AddHours(1)
$futureBooking = Core-Post '/bookings' @{
    userId=2; machineId=1
    startTime=$future.ToString('o'); endTime=$future.AddMinutes(30).ToString('o')
}
$since
```

**Rezultat așteptat.** Core creează două defecțiuni și trei rezervări. Lăsați cele două rezervări apropiate fără confirmare de pornire. După `startTime` plus grație verificați periodic `GET /bookings/{id}` pentru ID-urile din `$noShows`, până când ambele au status `NO_SHOW`. Logurile Core sau Kafka UI pot confirma `booking.created`, `fault.reported` și `booking.noshow`. În Inspector folosiți valoarea UTC tipărită a lui `$since`.

| Apel | Rezultat așteptat după ce MCP consumă evenimentele |
| --- | --- |
| `get_bookings(since)` | Trei în `bookings`, două în status `NO_SHOW`. |
| `get_device_errors(since, "A")` | Două în `deviceErrors`, ambele pentru mașina `1`. |
| `get_device_errors(since, "B")` | `deviceErrors: []`. |
| `get_noshows(since)` | Două elemente pentru utilizatorul `2`, cu ID de rezervare și `noShowAt`. |

Readiness poate fi deja 200 înainte de livrarea ultimelor evenimente live. Repetați numai citirile până când rezultatele converg.

## 3. Demonstrați dry-run

CLI-ul normal analizează ziua calendaristică precedentă în fusul configurat. Pentru `python -m agent` cu date din pasul 2, pregătiți datele cu o zi înainte. Pentru demonstrația în aceeași zi, folosiți serviciile reale din demo și injectați programatic data locală de mâine în funcția existentă `run`. Ceasul sistemului rămâne neschimbat.

Din `agent/`, după instalarea dependențelor, utilizați harness-ul dry-run. Varianta offline folosește mock. Pentru un demo aprobat cu inferență reală, încărcați cheia în mediu, înlocuiți `mock` cu `openrouter` și păstrați `execute=False`. [Gestionarea cheii](../agent/README.md#environment-variables)

```powershell
$env:MCP_URL = 'http://127.0.0.1:8083/mcp'
$env:LLM_PROVIDER = 'mock'
$env:AGENT_TIMEZONE = 'Europe/Bucharest'
$env:AGENT_BUILDINGS = 'A,B'
@"
import asyncio
from datetime import datetime, timedelta
from zoneinfo import ZoneInfo
import httpx2
from agent.__main__ import render_report, run
from agent.config import Settings
from agent.openrouter import OpenRouterProvider
from agent.providers import MockProvider

settings = Settings.from_env()
tomorrow = datetime.now(ZoneInfo(settings.timezone)) + timedelta(days=1)
with httpx2.Client(trust_env=False, transport=httpx2.HTTPTransport(retries=0)) as client:
    provider = (OpenRouterProvider(settings, client)
                if settings.llm_provider == "openrouter" else MockProvider())
    report = asyncio.run(run(settings, provider, now=tomorrow, execute=False))
print(render_report(report))
raise SystemExit(0 if report.analysis_status == "complete" and not report.write_results else 1)
"@ | .\.venv\Scripts\python.exe -
```

**Rezultat așteptat.** Intervalul afișat acoperă ziua datelor sintetice. Raportul are două defecțiuni, două no-show-uri, doi candidați și `write_results: []`. Mock selectează ambele, cu mentenanță `LOW` și penalizare fără severitate în decizie. OpenRouter poate selecta o submulțime sau poate eșua explicit. `GET /proposals?status=PENDING` rămâne gol înainte de următorul pas.

## 4. Creați PENDING și verificați duplicatele

Pentru demonstrația în aceeași zi și pentru varianta offline, apelați prin Inspector `propose_maintenance` cu `device_id=1`, motivul `Synthetic repeated faults` și `severity=LOW`. Apelați `propose_penalty` cu `user_id=2` și motivul `Synthetic repeated no-shows`.

Cu date pregătite cu o zi înainte, puteți demonstra în schimb `python -m agent --execute` în mediul virtual cu OpenRouter configurat, după revizuirea dry-run. Providerul poate selecta zero propuneri. Dacă folosiți această variantă pe ziua următoare, pregătiți din nou `$futureBooking` pentru pasul de aprobare. Providerul mock nu poate executa scrieri prin CLI.

```powershell
$pending = Invoke-RestMethod "$core/proposals?status=PENDING"
$pending | Select-Object id, kind, targetId, severity, status
```

**Rezultat așteptat.** Prin Inspector primiți două confirmări PENDING. Core întoarce `LOW` pentru mentenanță și `MEDIUM` implicit pentru penalizare. Mașina rămâne `AVAILABLE`. Repetați apelurile cât timp propunerile sunt PENDING. Așteptați `LOCAL_PENDING_PROPOSAL` după proiectarea evenimentului sau `PROPOSAL_CONFLICT` dacă decide mai întâi Core. Lista propunerilor rămâne neschimbată.

## 5. Decideți prin Core și confirmați proiecția

```powershell
$maintenance = $pending | Where-Object kind -eq 'MAINTENANCE' | Select-Object -First 1
$penalty = $pending | Where-Object kind -eq 'PENALTY' | Select-Object -First 1
Core-Post "/proposals/$($maintenance.id)/approve" @{decidedBy=1}
Core-Post "/proposals/$($penalty.id)/reject" @{decidedBy=1}
Invoke-RestMethod "$core/bookings/$($futureBooking.id)"
Invoke-RestMethod "$core/machines" | Where-Object id -eq 1
```

**Rezultat așteptat.** Mentenanța devine `APPROVED`, mașina `MAINTENANCE` și rezervarea viitoare eligibilă `CANCELLED`. Penalizarea devine `REJECTED`. Core publică evenimente de decizie, `maintenance.opened` și anularea. În Inspector, repetați `get_bookings(since)` pentru a observa anularea proiectată.

## 6. Reporniți numai MCP

Notați ID-urile din cele trei interogări. Opriți numai procesul MCP prin Ctrl+C și reporniți-l cu aceeași comandă, pe același Kafka. Pentru MCP containerizat, folosiți `docker compose restart mcp-server` numai în mediul izolat. Reinițializați sesiunea Inspector.

**Rezultat așteptat.** Readiness revine la 200 după replay. Reapar rezervările, no-show-urile și defecțiunile din istoric, inclusiv anularea. Cu istoric mic, intervalul 503 poate fi prea scurt pentru a fi observat interactiv. Un nou fault sintetic publicat după restart apare după convergența proiecției.

## 7. Demonstrați persistența jurnalului fără scrieri

Din `agent/` porniți schedulerul cu mock și cu un jurnal local dedicat. Ora 00:00 face slotul zilei scadent. Analiza folosește ceasul real și poate avea zero candidați pentru că datele au fost create astăzi.

```powershell
$env:LLM_PROVIDER = 'mock'
$env:AGENT_RUN_TIME = '00:00'
$env:AGENT_JOURNAL_PATH = Join-Path (Get-Location) ('.agent-state/demo-{0}.sqlite3' -f [Guid]::NewGuid())
.\.venv\Scripts\python.exe -m agent --schedule
# Ctrl+C after the report and the daily analysis status.
.\.venv\Scripts\python.exe -m agent --schedule
# Ctrl+C after the duplicate-day message.
```

**Rezultat așteptat.** Prima pornire scrie revendicarea zilnică și rezultatul local, păstrând `write_results: []`. A doua, cu același fișier și în aceeași zi locală, raportează `Daily analysis already claimed` fără a repeta analiza. Testul Docker din Faza 8.3 a verificat și persistența unei intenții `started` după recrearea containerului. Opriți agentul și MCP, opriți Core și apoi serviciile izolate, păstrând datele pentru verificare.

## Explicații orale

- **Problema.** Administratorul poate identifica defecțiuni recurente și absențe din datele operaționale.
- **Kafka.** Core publică schimbări de domeniu. MCP și notificările le consumă în ritm propriu și pot reconstitui ceea ce brokerul a reținut.
- **Read model.** Oferă citiri locale și păstrează Core ca autoritate pentru scrieri.
- **Concurență.** Cele patru fire de consum avansează independent. Map-urile concurente și valorile imutabile permit citirea în timpul actualizărilor.
- **MCP.** Agentul descoperă un contract tipizat pentru citiri și propuneri fără acces direct la Core, Kafka sau PostgreSQL.
- **Agentul AI.** Agregă semnale din fereastra precedentă și cere LLM-ului să selecteze doar dintre candidații eligibili.
- **Validare.** Schema, Pydantic și politica locală verifică selecția. Identificatorii și motivele rămân locale.
- **Administratorul.** Instrumentele creează propuneri PENDING. Deciziile se iau prin Core.
- **Cădere de serviciu.** O citire eșuată blochează propunerile. Un POST cu rezultat incert rămâne în jurnal pentru reconciliere. Kafka permite replay în limita istoricului disponibil.

## 15 întrebări tehnice posibile

| # | Întrebare | Răspuns |
| --- | --- | --- |
| 1 | De ce patru grupuri Kafka? | Fiecare listener și topic își gestionează independent consumul și progresul. Concurența este 1 per listener. |
| 2 | Care este domeniul ordinii? | Ordinea se păstrează în partiție. Cheia grupează evenimentele aceleiași entități. Topicurile pot fi proiectate în momente diferite. |
| 3 | Cum eliminați duplicatele? | Store-ul memorează ID-ul normalizat al evenimentului după aplicare. Evidența rămâne în memorie pe durata procesului. |
| 4 | De ce replay de la începutul disponibil? | Store-urile sunt goale la restart. Offsetul comis al grupului ar putea sări peste evenimentele care le construiesc. |
| 5 | Când este gata replay-ul? | Când partițiile cunoscute sunt deținute și pozițiile următoare ating țintele capturate, iar proiecția este necompromisă. |
| 6 | De ce răspunde `ping` la readiness 503? | `ping` testează endpointul. Readiness măsoară condițiile necesare interogării proiecției. |
| 7 | Citirile sunt atomice? | Map-urile concurente și records imutabile protejează accesul la elemente. Colectarea poate observa schimbări din momente diferite. |
| 8 | Ce se întâmplă cu un record invalid? | Tipurile noi sunt ignorate. Un eveniment cunoscut invalid poate compromite proiecția. Erorile reîncercabile au cel mult trei retry-uri, iar recovery continuă consumul. |
| 9 | De unde vine filtrul după clădire? | MCP citește inventarul Core la `GET /machines`. Folosește clădirea actuală, deoarece evenimentul nu conține clădirea istorică. |
| 10 | De ce nu trimiteți ID-uri LLM-ului? | Referințele efemere, tipurile și numărătorile sunt suficiente. Asocierea cu ținta și motivul se fac local. |
| 11 | Cum blocați o selecție inventată? | Pydantic validează structura, apoi politica locală verifică referința, pragul, unicitatea, severitatea și bugetul. |
| 12 | Ce oprește două propuneri simultane? | Jurnalul și lock-ul coordonează agentul local. MCP verifică PENDING consultativ, iar Core aplică unicitatea și răspunde cu conflict. |
| 13 | Ce faceți după timeout la POST? | Agentul oprește scrierile din acea rulare și păstrează intenția. Operatorul reconciliază manual înaintea unei retrimiteri. |
| 14 | Cum tratați DST și restartul? | Schedulerul calculează slotul local, rezolvă orele inexistente sau repetate și revendică data în SQLite înainte de analiză. Recuperează cel mult slotul zilei curente. |
| 15 | Poate readiness confirma integritatea completă? | Confirmă că proiecția a ajuns la țintele observate și nu a detectat compromitere. Evenimentele expirate sau pierdute înainte de publicare pot lipsi. |
