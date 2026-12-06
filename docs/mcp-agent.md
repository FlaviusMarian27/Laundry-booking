# MCP Server și agentul de propuneri

Componenta oferă o vedere locală a rezervărilor și defecțiunilor pentru analiza zilnică. Agentul poate propune mentenanță și penalizări. Deciziile administrative se iau în Core Service.

## Arhitectură și responsabilități

```mermaid
flowchart LR
    UI[Client sau administrator] -->|REST| Core[Core Service]
    Core -->|Persistă tranzacția| DB[(PostgreSQL)]
    Core -->|Publică după commit| K[(Kafka)]
    K --> N[Notification Service]
    K -->|Patru topicuri| MCP[MCP Server și proiecții în memorie]
    MCP -->|GET machines și POST proposals| Core
    Agent[Agent Python] -->|MCP Streamable HTTP| MCP
    Agent -->|HTTPS cu date agregate| LLM[OpenRouter]
    Agent -->|Jurnal local| S[(SQLite)]
```

| Componentă | Responsabilitate și tehnologie |
| --- | --- |
| Core Service | API REST, reguli de domeniu, singurul scriitor în PostgreSQL 16, Flyway și publicare în Kafka 3.9.0. |
| MCP Server | Java 21, Spring Boot 4.1.2, Spring AI 2.0.0, Spring Kafka 4.1.2, Jackson 3.1.7 și Actuator. Proiectează evenimentele și expune instrumentele la `/mcp`. |
| Agent | Python 3.12, SDK MCP 2.3.0, Pydantic 2.14.4, httpx2 2.18.0, SQLite din biblioteca standard și `unittest`. |
| Build și distribuție | Maven Wrapper 3.3.4 cu Maven 3.10.1 pentru Java. Docker Compose și imagini MCP și agent multi-stage cu utilizatori non-root. Contextul agentului exclude datele locale. |

Sursele de referință sunt [structura proiectului](structure.md), [contractele Kafka](events.md), [OpenAPI Core](openapi.yaml), [README MCP](../mcp-server/README.md) și [README agent](../agent/README.md). Versiunile Python sunt fixate în [requirements.lock](../agent/requirements.lock).

## Matrice cerințe și implementare

| Cerință sau livrabil | Stare | Implementare și observații |
| --- | --- | --- |
| Core deține baza de date și publică evenimentele. MCP și notificările au copii locale. | Implementat | MCP și agentul păstrează separarea scriere–citire din `structure.md`. Publicarea Core are loc după commit, cu o fereastră de pierdere dacă publicarea eșuează. |
| Contract Kafka v1 pe cele patru topicuri | Implementat | Toate cele 11 tipuri documentate sunt proiectate. Tipurile necunoscute sunt ignorate. Payload-urile incompatibile și tranzițiile fără premisă pot compromite proiecția. |
| Trei instrumente de citire și două de propuneri, plus diagnostic | Implementat | Numele din README sunt păstrate, cu scheme MCP, ferestre temporale explicite și răspunsuri structurate. |
| Inventar și creare de propuneri prin OpenAPI | Implementat | MCP folosește `GET /machines` și `POST /proposals`. OpenAPI descrie răspunsul de succes `201`. Maparea erorilor operaționale folosește comportamentul real Core, inclusiv `404` și `409`. |
| Analiza zilnică și trimiterea propunerilor | Implementat cu activare explicită | Manual și programat. Implicit dry-run. Execuția trimite exclusiv decizii validate, iar administratorul stabilește rezultatul. |
| Convenția inițială privind layout-ul Python | Adaptat | Pachetul `agent/agent/` folosește `pyproject.toml`, lockfile și prompt în adaptor. Structura din `structure.md` descrie varianta cu `agent.py`, director de prompturi și `requirements.txt`. |
| Un container pentru fiecare serviciu, pornit din Compose | Parțial | MCP și agentul au imagini. Core și web-client nu sunt servicii în Compose pe checkpointul auditat. Core rulează pe host. Agentul pornește prin profil. |
| Aplicarea unei penalizări după aprobare | Decizie de domeniu deschisă | `events.md` descrie aprobarea prin `proposal.approved`. Core înregistrează decizia, iar efectul administrativ asupra studentului rămâne deschis. Agentul acoperă propunerea. |

Decizii suplimentare de implementare sunt verificările de replay și readiness, accesul REST la inventarul curent, workflow-ul de inferență controlat, jurnalizarea durabilă locală și activarea opțională a profilului Docker. Contractele comune Kafka și REST au rămas neschimbate.

## Flux Kafka, proiecții și health

```mermaid
sequenceDiagram
    participant C as Core
    participant K as Kafka
    participant L as Listener MCP
    participant R as Store și ReplayProgress
    participant T as Tool MCP
    C->>K: Eveniment v1 cu cheie de entitate după commit
    K->>L: Record din partiție
    L->>L: Validare și verificarea eventId
    L->>R: Aplică evenimentul și avansează checkpointul
    T->>R: Verifică readiness și colectează rezultatul
    R-->>T: Date locale sau READ_MODEL_NOT_READY
```

| Topic | Model local | Evenimente |
| --- | --- | --- |
| `bookings.events` | `BookingStore`, rezervări și momente ale tranzițiilor | `booking.created`, `booking.started`, `booking.cancelled`, `booking.noshow` |
| `devices.events` | `DeviceStore`, stare mentenanță și defecțiuni | `fault.reported`, `maintenance.opened`, `maintenance.closed` |
| `feedback.events` | `FeedbackStore`, feedback proiectat intern | `feedback.submitted` |
| `proposals.events` | `ProposalStore`, propuneri și decizii | `proposal.created`, `proposal.approved`, `proposal.rejected` |

La pornire, `KafkaReplayListener` pornește de la primul offset disponibil și fixează end offset-ul din acel moment drept țintă pe partiție. Avansul folosește poziția următoare, inclusiv la duplicate și tipuri necunoscute. Partițiile goale și golurile de la final sunt tratate prin poziția Kafka și callback-urile de idle. La rebalance, pierderea unei partiții suspendă readiness. Reatribuirea reia de la checkpointul disponibil din memorie.

`/actuator/health/liveness` urmărește starea procesului. `/actuator/health/readiness` cere preluarea partițiilor cunoscute, atingerea țintelor celor patru topicuri și o proiecție necompromisă. `ping` poate răspunde în timpul replay-ului. Validările dependente de proiecție folosesc `ReadModelQueries` și semnalează `READ_MODEL_NOT_READY`. `KafkaConsumerConfig` oferă trei reîncercări cu o secundă între ele pentru erorile reîncercabile. Recuperarea continuă consumul, jurnalizează metadatele și compromite readiness. Nu există DLT.

## Instrumente MCP și contract REST

| Instrument | Intrare obligatorie | Rezultat |
| --- | --- | --- |
| `ping` | Niciun argument | Text de diagnostic. |
| `get_bookings` | `since` | `bookings`, cu `createdAt >= since` pentru toate statusurile. |
| `get_noshows` | `since` | `noShows`, cu `noShowAt >= since`, inclusiv după o schimbare ulterioară de status. |
| `get_device_errors` | `since`, `building` | `deviceErrors`, cu `reportedAt >= since` și filtrare pe inventarul curent. |
| `propose_maintenance` | `device_id`, `reason`, `severity` | Confirmare Core `PENDING`, cu ID, tip, țintă, motiv, severitate și data creării. |
| `propose_penalty` | `user_id`, `reason` | Confirmare Core `PENDING`. În lipsa severității Core aplică `MEDIUM`. |

`since` cere ISO 8601 cu fus explicit. Rezultatele se sortează crescător după timp și ID. `building` cere text nevid și potrivirea completă după normalizarea spațiilor marginale și a literelor. ID-urile propunerilor trebuie să fie întregi pozitivi pe 64 de biți. Motivul are 1–500 de caractere după eliminarea spațiilor marginale. Instrumentul de mentenanță acceptă `LOW`, `MEDIUM` și `HIGH`. Agentul își limitează deciziile la `LOW` sau `MEDIUM`.

`CoreMachineClient` rezolvă clădirea prin `GET /machines`. `CoreProposalClient` apelează `POST /proposals` o singură dată, așteaptă `201` și validează răspunsul. Cele două folosesc `CoreRestConfiguration` și timeout-uri implicite de 2 s la conectare și 3 s la citire. Verificarea locală a propunerii PENDING este consultativă. Core aplică unicitatea și poate întoarce conflict. O confirmare incertă cere verificare administrativă înainte de o nouă încercare. Detaliile și exemplele de răspuns MCP sunt în [README MCP](../mcp-server/README.md#mcp-tools).

## Agent, inferență și propuneri

```mermaid
sequenceDiagram
    participant A as Agent
    participant M as MCP
    participant O as OpenRouter
    participant J as Jurnal SQLite
    participant C as Core
    A->>M: Citește defecțiuni pe clădiri și no-show-uri
    A->>A: Filtrează, deduplică și calculează eligibilitatea
    A->>O: Referințe efemere, tipuri, numărători și severități
    O-->>A: Selecție JSON
    A->>A: Pydantic, politică locală, motive
    alt Execute explicit cu analiză completă
        A->>J: Înregistrează intenția
        A->>M: Propune o acțiune
        M->>C: POST proposals, dacă nu există deja o propunere locală
        C-->>M: Confirmare sau eroare
        M-->>A: Rezultat MCP
        A->>J: Confirmă, respinge sau marchează incert
    else Dry-run
        A->>A: Emite raport local
    end
```

`workflow.py` analizează ziua calendaristică precedentă, cu început inclusiv și sfârșit exclusiv. Deduplică pe `faultId` și `bookingId`. `policy.py` verifică praguri, referințe, limite și severități. O citire obligatorie eșuată blochează propunerile. `openrouter.py` verifică disponibilitatea, prețurile zero și structured outputs pentru modelul `:free`, fixează limitele la trei apeluri per rulare și 4.096 tokeni de ieșire per apel și dezactivează fallback-ul și retry-urile. Textele brute și ID-urile reale rămân locale. Providerul simulat este disponibil doar pentru analiză în CLI.

`scheduler.py` rulează implicit la 08:00 în `Europe/Bucharest` și tratează golurile și suprapunerile DST. Poate recupera slotul zilei curente dacă nu a fost revendicat. Zilele mai vechi nu sunt reluate. `writes.py` persistă în același SQLite revendicările zilnice și operațiile de scriere. Un lock OS pe un fișier alăturat serializează analizele care împart același jurnal. Jurnalul se păstrează în volumul `agent-state` în Docker. O intenție `started` după întrerupere sau `uncertain` blochează ținta și se reconciliază manual.

Variabilele și comenzile sunt în [ghidul de rulare](#instalare-și-rulare) și în [README agent](../agent/README.md#environment-variables). Compose folosește `mcp-backend`, `kafka:19092` pentru MCP și `host.docker.internal:8081` pentru Core. Agentul folosește `http://mcp-server:8083/mcp` și HTTPS către OpenRouter. Profilul agent este opțional.

## Concepte PCBE în implementare

| Concept | Mecanism concret și motiv | Garanție și limită |
| --- | --- | --- |
| Publish-subscribe | `EventRecorder` și `KafkaEventRelay` publică după commit. MCP și Notification Service consumă independent. | Consumatorii sunt decuplați. Publicarea după commit lasă o fereastră de pierdere în absența unui outbox. |
| Consumatori independenți | `BookingEventsListener`, `DeviceEventsListener`, `FeedbackEventsListener` și `ProposalEventsListener` au grupuri separate și concurență 1 per listener. | Topicurile avansează independent. Ordinea relevantă este pe partiție, cu chei pe entitate. |
| Structuri concurente | Store-urile folosesc `ConcurrentHashMap` și seturi concurente de ID-uri. | Acces sigur pe structuri. Iterarea rămâne slab consistentă. |
| Obiecte imutabile | `BookingView`, `DeviceView`, `FaultView`, `FeedbackView` și `ProposalView` sunt records. Interogările returnează liste nemodificabile. | Cititorii primesc valori stabile. O listă poate combina valori observate în momente diferite. |
| Sincronizare | `ReplayProgress.TopicProgress` sincronizează progresul pe topic și publică biți de stare prin `AtomicInteger`. | Actualizările de readiness sunt vizibile între fire. Biții de stare nu sincronizează toate store-urile. |
| Excludere mutuală | `analysis_lock` și cheia pe dată din `daily_runs` coordonează agentul. Core protejează unicitatea propunerilor PENDING. | Procesele cu același jurnal se exclud local. Hosturile cu jurnale separate rămân independente. |
| Idempotență | Consumatorii normalizează și deduplică `eventId`. `ProposalTools` verifică PENDING local, iar Core decide conflictul. | Deduplicarea evenimentelor trăiește în memorie. POST-urile incerte cer reconciliere. |
| Event replay | `KafkaReplayListener` caută offseturile de început și urmărește ținte fixe cu `ReplayProgress`. | Reface informația din istoricul disponibil. Istoricul expirat nu poate fi reconstruit local. |
| Eventual consistency | `ReadModelQueries` citește proiecțiile alimentate de Kafka. `ProposalTools` acceptă confirmarea Core înainte ca proiecția să vadă evenimentul. | Datele pot converge dacă evenimentele sunt livrate. Sistemul nu oferă snapshot atomic între topicuri. |
| Fault tolerance | `KafkaConsumerConfig` tratează retry și recovery. `writes.py` persistă intențiile înainte de apel. | Consumarea poate continua după erori, cu proiecția blocată pentru instrumente când e compromisă. Nu există disponibilitate ridicată garantată. |
| Execuție periodică | `scheduler.py` așteaptă cu timeout și eveniment de oprire. Testele injectează ceasul. | O revendicare per dată în jurnal. Oprirea păstrează intențiile neconfirmate. |
| Comunicare distribuită | Kafka asincron, REST tipizat prin `CoreRestConfiguration` și MCP Streamable HTTP prin `mcp_client.py`. | Timeout-urile și schemele limitează erorile. Căderea rețelei după trimiterea unui POST poate lăsa rezultat incert. |

## Validare disponibilă

- Java 21 și Maven Wrapper `clean verify` au trecut anterior cu 93 teste, dintre care cinci cu Kafka embedded. Rapoartele Maven locale însumează 93 teste, zero eșecuri, zero erori, zero omiteri. [Acoperire MCP și scenarii izolate](../mcp-server/README.md#validation-and-container-preparation)
- Ultimul checkpoint Python are 44 teste trecute, cu provider și ceas simulat, inclusiv cazurile de operare incertă și reluare scheduler. Testele izolate au verificat MCP real, Core, Kafka și PostgreSQL, apoi containerul agentului cu un MCP simulat și persistența la recreare. [Rezultate agent](../agent/README.md#validation)
- ERNIE a trecut 3/3 scenarii sintetice reale la 0 USD, cu latențe de 2,346 s, 2,449 s și 13,779 s. Disponibilitatea și stabilitatea pe termen lung rămân variabile. Faza 9 nu repetă suitele de runtime sau apelurile LLM.

## Securitate și limite operaționale

**Aspecte de rezolvat înaintea exploatării automate în echipă**

- MCP nu are autentificare și oferă instrumente de propuneri. Folosiți o limită de acces controlată și păstrați endpointul în rețeaua de încredere. `mcp-backend` este partajată cu Kafka, deci nu blochează tehnic accesul la broker.
- Brokerul existent nu are volum persistent dedicat configurat în Compose. Înainte de recreare, echipa trebuie să verifice stocarea, retenția și procedura de migrare sau backup. Readiness confirmă atingerea țintelor observate, nu existența întregului istoric necesar. Publicarea Core după commit poate pierde evenimente în caz de cădere.
- Înainte de scrieri automate, confirmați inventarul, retenția și livrarea pentru fereastra analizată, accesul autorizat, proprietarul jurnalului și procedura de reconciliere. Un model gratuit poate dispărea ori atinge limita de cotă. Trei răspunsuri valide nu justifică o promisiune de disponibilitate.

**Limite acceptate în demonstrația academică**

- Proiecție MCP într-o singură instanță. Citirile și verificările de readiness nu formează un snapshot atomic între topicuri.
- Lock-ul și jurnalul sunt locale. O scriere incertă este reconciliată manual. Sistemul nu garantează exactly-once distribuit.
- Core rulează pe host și Docker Desktop trebuie să permită accesul din container. Propunerile sintetice sunt aprobate sau respinse prin Core. Politica efectului unei penalizări rămâne o decizie de domeniu.

## Instalare și rulare

Cerințe de dezvoltare sunt JDK 21, CPython 3.12, Docker Desktop cu Compose, Git Bash pe Windows dacă wrapper-ul PowerShell întâmpină probleme și Node.js cu npm pentru [MCP Inspector](https://github.com/modelcontextprotocol/inspector). Verificați versiunile cu `java -version`, `py -3.12 --version` și `docker compose version`. Rulați comenzile Compose din rădăcina repository-ului. La prima configurare copiați șablonul numai dacă fișierul local lipsește și completați local parola PostgreSQL. Cheia OpenRouter e necesară numai în modul OpenRouter. [Configurare sigură a cheii](../agent/README.md#environment-variables)

### A. Rulare locală pentru dezvoltare

Pe un deployment de dezvoltare nou sau verificat, pregătiți brokerul și baza de date. Într-un deployment existent, folosiți resursele deja pornite și confirmați adresele înainte de a porni consumatori.

```powershell
if (!(Test-Path .env)) { Copy-Item .env.example .env }
# Edit locally before startup. Use a dedicated test password.
docker compose config --quiet
docker compose up -d --wait postgres kafka
docker compose run --rm --no-deps kafka-init
```

Într-un terminal Core, furnizați valorile care corespund bazei pornite. Promptul nu afișează parola. Core validează Flyway la pornire. Confirmați `GET /machines`.

```powershell
Set-Location core-service
$secret = Read-Host 'Local PostgreSQL password' -AsSecureString
$env:POSTGRES_PASSWORD = [System.Net.NetworkCredential]::new('', $secret).Password
$secret.Dispose()
$env:POSTGRES_DB = 'laundry'
$env:POSTGRES_USER = 'laundry'
$env:KAFKA_BOOTSTRAP_SERVERS = '127.0.0.1:9092'
try {
    & "$env:ProgramFiles\Git\bin\bash.exe" ./mvnw spring-boot:run '-Dspring-boot.run.arguments=--server.address=127.0.0.1'
} finally {
    Remove-Item Env:POSTGRES_PASSWORD
}
```

Într-un terminal MCP separat, din rădăcină:

```powershell
Set-Location mcp-server
$env:KAFKA_BOOTSTRAP_SERVERS = '127.0.0.1:9092'
$env:CORE_SERVICE_URL = 'http://127.0.0.1:8081'
& "$env:ProgramFiles\Git\bin\bash.exe" ./mvnw spring-boot:run
```

În Git Bash, din directorul serviciului, utilizați `./mvnw spring-boot:run` cu aceleași variabile exportate și, pentru Core, argumentul `'-Dspring-boot.run.arguments=--server.address=127.0.0.1'`. Pentru testele MCP, din directorul modulului folosiți `./mvnw -o clean verify` după încărcarea dependențelor.

```powershell
Invoke-RestMethod http://127.0.0.1:8081/machines
Invoke-RestMethod http://127.0.0.1:8083/actuator/health/liveness
Invoke-RestMethod http://127.0.0.1:8083/actuator/health/readiness
npx @modelcontextprotocol/inspector
```

În Inspector selectați Streamable HTTP și `http://127.0.0.1:8083/mcp`. Din rădăcină, într-un terminal dedicat agentului:

```powershell
Set-Location agent
py -3.12 -m venv .venv
.\.venv\Scripts\python.exe -m pip install -r requirements.lock -e .
.\.venv\Scripts\python.exe -m unittest discover -s tests -v
.\.venv\Scripts\python.exe -m agent                  # manual dry-run
# After configuring LLM_PROVIDER=openrouter and the runtime key in a test deployment:
# .\.venv\Scripts\python.exe -m agent --execute       # explicit manual writes
# .\.venv\Scripts\python.exe -m agent --schedule      # scheduled dry-run
```

În Git Bash, folosiți `./.venv/Scripts/python.exe` pe Windows sau `./.venv/bin/python` pe Linux/macOS. Terminați procesele locale cu Ctrl+C. Inspectorul trebuie pornit pe o interfață locală, iar endpointul MCP publicat numai pe loopback pentru test.

### B. Deployment Docker nou

Folosiți un Docker engine de test dedicat sau o mașină izolată fără containere și date ale echipei. Compose folosește nume și porturi fixe pentru broker și PostgreSQL. Un nume de proiect diferit pe același engine nu evită aceste coliziuni. Configurați `.env` ca la A și porniți Core pe host după pornirea PostgreSQL și Kafka.

```powershell
docker compose config --quiet
docker compose up -d --wait postgres kafka
# Start host Core as in A, then:
docker compose up -d --build mcp-server
docker compose exec -T mcp-server wget -qO- http://127.0.0.1:8083/actuator/health/readiness
# With the runtime OpenRouter key configured:
docker compose --profile agent up -d agent
docker compose --profile agent logs -f agent
```

MCP pornește după Kafka healthy și `kafka-init` finalizat. Healthcheck-ul Docker al MCP urmărește liveness. Verificați readiness înainte de a porni agentul pentru prima analiză. Pentru Inspector aplicați numai în mediul izolat [maparea temporară pe loopback](../mcp-server/README.md#run-with-docker-compose). Opriți componentele fără a elimina volumele:

```powershell
docker compose --profile agent stop agent mcp-server kafka postgres
```

### C. Adăugarea agentului într-un deployment compatibil

Confirmați că MCP funcționează deja în același proiect Compose și în `mcp-backend`, că replay-ul este încheiat și că sunt disponibile istoricul necesar și accesul HTTPS. Folosiți runtime key din mediul procesului sau din fișierul local protejat pentru Compose. Python nu încarcă automat acel fișier.

```powershell
docker compose --profile agent config --quiet
docker compose --profile agent up -d --no-deps agent
docker compose --profile agent logs -f agent
docker compose --profile agent stop agent
```

Folosiți `--no-deps` numai când MCP este deja pornit. Păstrați `agent-state`. Nu aplicați un rollout complet sau recrearea brokerului înaintea verificării persistenței Kafka.

| Simptom | Verificare și acțiune |
| --- | --- |
| Liveness 200, readiness 503 | Așteptați replay-ul. Verificați topicurile și logurile MCP. O proiecție compromisă cere diagnosticarea evenimentului sau a istoricului înainte de restart. |
| `READ_MODEL_NOT_READY` sau colectare incompletă | Verificați readiness și endpointul MCP. O rulare zilnică eșuată rămâne revendicată. Investigați înaintea unei rulări manuale. |
| `CORE_SERVICE_UNAVAILABLE` pentru inventar sau propuneri | Verificați `GET /machines` și, pentru MCP în Docker, accesul la `host.docker.internal:8081`. Investigați bind-ul și firewall-ul fără a expune automat serviciul. |
| Cheie absentă, 401/403 sau 429 | Verificați variabila din mediul procesului și modelul gratuit configurat. Folosiți mock pentru demonstrația dry-run offline. |
| Rezultat incert la POST | Păstrați jurnalul, opriți scriitorii care îl folosesc și reconciliați prin Core sau interfața administrativă. |

Pentru demonstrație și întrebări de prezentare, vezi [scenariul integral](mcp-agent-demo.md).
