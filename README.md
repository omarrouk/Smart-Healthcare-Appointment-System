# Smart Healthcare Appointment System

A Java 17 / Spring Boot 3 healthcare REST API split into independently runnable services. There is no frontend. The public API retains HTTP Basic Auth, CSRF protection, role checks, and resource ownership.

## Services

| Service | Responsibility | Data ownership | Local port |
| --- | --- | --- | --- |
| `scheduling-service` | Public API, authentication, accounts, doctor/patient management, slots, appointments, and clinical request routing | PostgreSQL | 8080 |
| `clinical-service` | Prescriptions, medical records, clinical history, and optimistic document updates | MongoDB | 8081, loopback only |
| `chatbot-service` | External provider requests and role-based model selection | No clinical database | 8090, loopback only |

`healthcare-contracts` is a Java library containing clinical request/response types, role values, and the authorization contract. It is not a running service and contains no persistence entities or repositories. Services communicate through HTTP rather than sharing repositories or databases.

Scheduling remains the public entry point. Patients and doctors continue to call `/api/prescriptions` and `/api/medical-records` there. It authenticates the user and forwards only a server-derived actor ID to clinical. Clinical authenticates that service call and asks scheduling to verify the enabled account, profile, appointment ownership, and completion state. Client-supplied actor/role headers cannot override the authenticated account.

## Prerequisites and configuration

Use JDK 17 or 21, Docker Desktop with Linux containers, and PowerShell. Run commands from the project root.

```powershell
if (!(Test-Path .env)) { Copy-Item .env.example .env }
```

Set private `POSTGRES_PASSWORD` and `MONGO_PASSWORD` values in `.env`. Preserve existing database credentials when reusing volumes. Generate two different private internal keys with `[guid]::NewGuid().ToString('N')` and set:

```dotenv
SCHEDULING_SERVICE_KEY=<private-scheduling-key>
CLINICAL_SERVICE_KEY=<private-clinical-key>
SCHEDULING_SERVICE_URL=http://127.0.0.1:8080
CLINICAL_SERVICE_URL=http://127.0.0.1:8081
```

Keep these keys out of Postman and frontend code. The clinical process requires both keys. Each application imports the root `.env` when launched from this directory; OS environment variables take precedence. `.env`, local prompts, Postman exports, connection settings, logs, and build artifacts remain excluded from Git.

For the first administrator, set `BOOTSTRAP_ADMIN_ENABLED=true`, choose `BOOTSTRAP_ADMIN_EMAIL`, and set a private `BOOTSTRAP_ADMIN_PASSWORD` of 8-72 characters and at most 72 UTF-8 bytes. After the first successful scheduling startup, set bootstrapping to `false` and restart. Existing administrators are skipped without resetting passwords.

## Run locally

Start databases and build/test all modules:

```powershell
docker compose up -d --wait postgres mongo
.\mvnw.cmd verify
```

Start scheduling in one terminal:

```powershell
java -jar scheduling-service/target/scheduling-service-0.0.1-SNAPSHOT.jar
```

Start clinical in another:

```powershell
java -jar clinical-service/target/clinical-service-0.0.1-SNAPSHOT.jar
```

Both use the existing database names and collections by default; no data reset is required. Scheduling has no MongoDB driver/repository dependency, and clinical has no PostgreSQL/JPA dependency. Database credentials are consumed only by their owning service.

Check each process separately:

```powershell
Invoke-RestMethod http://localhost:8080/actuator/health
Invoke-RestMethod http://127.0.0.1:8081/actuator/health
```

An individual health response describes that process and its own database, not the entire platform. If clinical is unavailable, clinical routes return `503`; scheduling routes remain usable. If scheduling cannot authorize an actor, clinical fails closed.

For a different scheduling port, update both `SERVER_PORT` and the callback `SCHEDULING_SERVICE_URL`. Stop old instances before reusing their ports. Ctrl+C stops each JAR. `docker compose stop postgres mongo` preserves the existing database data.

## Chatbot

`CHATBOT_MODE=stub` keeps deterministic offline guidance in the public application and requires no provider. For the separate AI service, set `CHATBOT_MODE=remote`, a private `CHATBOT_SERVICE_KEY`, and provider settings. Example Groq configuration:

```dotenv
CHATBOT_API_URL=https://api.groq.com/openai/v1
CHATBOT_API_KEY=<private-groq-key>
CHATBOT_ADMIN_MODEL=openai/gpt-oss-20b
CHATBOT_DOCTOR_MODEL=openai/gpt-oss-120b
CHATBOT_PATIENT_MODEL=qwen/qwen3.8-27b
CHATBOT_MAX_COMPLETION_TOKENS=1024
```

Then start the third application:

```powershell
java -jar chatbot-service/target/healthcare-chatbot-0.0.1-SNAPSHOT.jar
```

Provider URLs, model access, and quotas depend on the account. Qwen is a preview model. The completion limit includes reasoning tokens and accepts 1-4096; larger values can increase usage. Provider failures return `503` without silently switching to static guidance. Use synthetic messages; remote mode sends submitted text to the provider. The service cannot read clinical databases or execute application actions. See [chatbot configuration](chatbot-service/README.md).

## Run with Docker Compose

The existing database services and named volumes are retained. To build and start scheduling and clinical containers:

```powershell
docker compose --profile services up -d --build --wait
```

When `.env` has `CHATBOT_MODE=remote` and valid provider/internal keys, include the AI profile:

```powershell
docker compose --profile services --profile ai up -d --build --wait
```

Only scheduling's HTTP port is published to the host. Clinical and chatbot communicate on the private Compose network. Compose injects each service's required credentials and uses service DNS names instead of host loopback URLs. The application images run as a non-root user and do not contain `.env` or provider keys.

## API and business rules

Use the public scheduling URL in Postman. Protected requests require Basic Auth with an enabled account. Before a write, fetch `/api/auth/csrf` using the same account/host, retain its cookie, and send the token using the returned `headerName`, normally `X-XSRF-TOKEN`. A CSRF token does not authenticate the caller.

- ADMIN manages doctors, patients, and slots but does not gain clinical-document access.
- PATIENT searches doctors, books/cancels own appointments, updates own profile, and reads own history.
- DOCTOR views/completes own appointments and creates or updates authorized clinical documents.

Slots last 30 minutes and align to UTC half-hours. PostgreSQL's partial unique index allows only one BOOKED or COMPLETED appointment per slot. Cancellation/completion use row locks; completed appointments are terminal. Cancellation releases availability while retaining history. Existing appointment history prevents deleting the related doctor, patient, or slot.

Clinical writes require a completed doctor-owned appointment. MongoDB documents retain SQL identifiers as references, not foreign-database access. Version checks reject stale document updates with `409`. Because completion is terminal and SQL history prevents deleting related profiles, clinical authorization does not require a distributed write transaction.

Services use constructor injection. Application services are singleton beans; operation log IDs are request-scoped. The doctor cache is initialized by a bean factory and closed at context shutdown. Hibernate's first-level cache belongs to its persistence context; bounded second-level doctor caching is local to scheduling and invalidated/refreshed on committed changes. Disable it for out-of-band or independently writing database clients. Clinical records, availability queries, and authentication are not cached.

See [API reference](docs/API.md) and [service architecture](docs/ARCHITECTURE.md).

## Verification

```powershell
.\mvnw.cmd verify
powershell.exe -NoProfile -ExecutionPolicy RemoteSigned -File scripts/verify-platform.ps1
```

The platform script starts three real application processes, two owned temporary databases, and a local test provider. It exercises booking conflicts, clinical permissions/versioning, trusted actor forwarding, chatbot model selection, and dependency outages. It cleans up only its own processes, containers, and temporary credential files. It does not contact a paid AI provider or reset development volumes.

To include the existing ignored Postman collection:

```powershell
powershell.exe -NoProfile -ExecutionPolicy RemoteSigned -File scripts/verify-platform.ps1 -RunPostman
```

The collection keeps its public URLs and namespaced Healthcare variables. For live Groq runs, match the three `healthcareChatbot...Model` variables to the configured models and use `healthcareChatbotDelayMs` to respect free-tier rate limits. Provider and internal service keys stay on the server. See [testing details](docs/TESTING.md).
