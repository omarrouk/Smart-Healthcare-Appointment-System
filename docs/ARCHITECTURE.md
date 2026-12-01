# Service architecture

## Deployment and data ownership

| Application | Owns | Calls |
| --- | --- | --- |
| Scheduling | PostgreSQL users, doctors, patients, slots and appointments | Clinical for document operations; chatbot for remote AI |
| Clinical | MongoDB prescriptions, medical records and history indexes | Scheduling for identity and completed-appointment authorization |
| Chatbot | Provider configuration and role-model mapping; no clinical database | Configured external AI provider |

Each application has its own Maven module, main class, configuration, executable JAR, and container build. `healthcare-contracts` contains immutable wire types, value objects, role values and the clinical authorization interface. It has no JPA/MongoDB entities or repository code. Scheduling has no MongoDB dependency; clinical has no SQL/JPA dependency. No service reads another service's database.

The PostgreSQL model stays together deliberately: account/profile creation and deletion remain atomic, and slots/bookings retain their database-level concurrency guarantee. Microservices follow these business/data boundaries rather than one process per table.

## Request flow

```mermaid
flowchart LR
    Client[Postman / HTTP client] --> Scheduling[Scheduling API :8080]
    Scheduling --> SQL[(PostgreSQL)]
    Scheduling --> Clinical[Clinical service :8081]
    Clinical --> Mongo[(MongoDB)]
    Clinical -->|Authorization callback| Scheduling
    Scheduling --> Chatbot[Chatbot service :8090]
    Chatbot --> Provider[External AI API]
```

Public `/api` paths remain in scheduling. The clinical controllers there validate DTOs and forward requests, then construct the same public response types and Location headers. Clinical uses `/internal/clinical/...` paths accessible only with its private service credential. It does not expose Basic Auth login or browser-cookie authentication.

Scheduling derives `X-Actor-Id` from the authenticated account, replacing any client-supplied identity. It forwards its generated `X-Request-Id` for correlation. Clinical verifies the service credential and requests a profile from scheduling using a different private callback credential. Scheduling reloads the enabled account and derives role/profile IDs from its own database. Clinical never trusts a role or profile ID supplied by the public caller.

Only GET authorization endpoints are enabled on scheduling's `/internal/clinical-access/...` boundary. They reject public Basic Auth without a valid service key. CSRF remains required on public writes. Internal calls use explicit machine credentials rather than browser cookies, so their separate security chains do not use CSRF cookies. Use trusted local/private networking or TLS for these connections; never put internal keys in Postman or frontend code.

## Clinical authorization and failures

`ClinicalAuthorization` defines profile lookup, appointment/patient context, and document reader/author checks. Scheduling's implementation performs SQL-backed checks in read-only transactions. Clinical's implementation uses its authenticated request actor and the scheduling HTTP client. A disabled account, denied relationship, incomplete appointment, or unavailable authorization dependency never becomes successful access.

Prescription creation derives doctor/patient IDs from a completed appointment. Medical-record creation may omit the appointment ID only when a completed relationship exists. Completion is terminal and SQL history prevents related profile deletion, so these checks remain valid without a cross-database write transaction.

Expected validation, authorization, not-found and conflict responses are relayed with their public request path. Missing services, transport failures, malformed responses and unexpected downstream errors return safe `503` responses. Provider/private error bodies are not exposed. HTTP clients have explicit connect/read timeouts and do not retry writes automatically.

## Concurrency and persistence

Flyway still owns the original PostgreSQL schema, and Hibernate validates it. Database and collection names are unchanged, so existing development data can remain in place. Clinical persistence classes retain their original fully qualified names to preserve MongoDB `_class` metadata; their code lives exclusively in the clinical module. There is no destructive schema or data migration in this split.

Aligned 30-minute slots and the unique doctor/start-time constraint prevent overlapping slot definitions. The partial unique appointment index permits only one BOOKED or COMPLETED appointment per slot. Conflicting concurrent bookings cannot both succeed. Cancellation/completion use pessimistic row locks.

MongoDB auditing retains millisecond timestamps and existing history indexes. Clinical updates use the submitted version and MongoDB optimistic locking; competing copies cannot overwrite the winning save. Clinical deletion routes remain unavailable. Java Instant, SQL timestamptz and UTC serialization retain consistent time handling across services.

## Spring lifecycle, logging and caching

Controllers delegate through constructor-injected services and clients. Services are singleton beans; log contexts are request-scoped. Scheduling generates a UUID for an incoming request, and clinical accepts only a valid UUID from the authenticated internal request for log correlation.

Scheduling's AOP advice logs booking/status attempts and outcomes, including doctor name and UTC time for rejected double bookings. Clinical's advice logs prescription create/update attempts and outcomes. Log entries do not serialize arguments, responses, passwords, provider keys or clinical notes. Original results and exceptions are preserved.

Scheduling owns the doctor cache. Its bean factory creates a bounded JCache/Caffeine provider and closes it at context shutdown. First-level caching is scoped to the persistence context; second-level doctor state is shared only within that scheduling process. Committed changes refresh/invalidate cached state. Authentication and availability queries still execute; clinical records are not cached. Disable the local second-level cache for independently writing application instances or out-of-band SQL writes.

## Operation

Docker Compose retains the existing PostgreSQL/MongoDB volumes. The `services` profile adds scheduling and clinical; the `ai` profile adds the remote-provider chatbot. Only scheduling publishes its HTTP port. Internal services use private DNS names and receive only the database credentials they require. Container images exclude `.env` and run without root privileges.

Offline `CHATBOT_MODE=stub` is an explicit development option in scheduling. Remote mode exercises the separate chatbot application and its role-based model selection. No broker, service registry, distributed transaction framework or new public authentication scheme is introduced.
