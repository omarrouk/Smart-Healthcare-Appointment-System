# Testing and verification

## Verified migration

Checked on 2026-12-01 using Java 17, the Maven wrapper, PostgreSQL 17, MongoDB 8.0, and Docker Desktop.

| Check | Result |
| --- | --- |
| Full Maven reactor | BUILD SUCCESS; 238 tests, zero failures/errors/skips |
| Scheduling / clinical / chatbot tests | 201 / 23 / 14 |
| Three packaged service processes | 44 HTTP checks passed |
| Consolidated Postman regression | 194 saved requests; 317 assertions passed |
| Postman HTTP requests, including CSRF fetches | 301; no failures |
| Three application Docker images | Built successfully |
| Isolated Docker Compose runtime | All three applications healthy; non-root users verified |
| Dependency outages | Safe 503 responses; unrelated scheduling routes remain available |
| Original MongoDB type metadata | Read successfully without rewriting documents |

The platform regression used temporary databases, synthetic accounts, and a local HTTP provider fixture. All three services ran as separate JVM processes and communicated through their actual HTTP clients. These checks verify integration and role/model selection without contacting a paid AI provider; they do not establish medical accuracy or current live-provider availability. Temporary processes, containers, and private configuration files were cleaned up. Development database volumes were preserved.

## Run the Maven suite

From the project root:

~~~powershell
docker compose up -d --wait postgres mongo
.\mvnw.cmd verify
~~~

The reactor builds healthcare-contracts and all three services. Scheduling tests use PostgreSQL; clinical tests use MongoDB and an HTTP authorization fixture; chatbot tests use a local provider fixture. No application needs to occupy ports 8080, 8081, or 8090 for this suite. Each module writes reports under its own target/surefire-reports directory.

Selected checks:

~~~powershell
.\mvnw.cmd -pl scheduling-service -am "-Dtest=AppointmentConcurrencyTest,InternalClinicalAccessIntegrationTest,ClinicalProxyErrorTest" "-Dsurefire.failIfNoSpecifiedTests=false" test
.\mvnw.cmd -pl clinical-service -am "-Dtest=ClinicalApiIntegrationTest" "-Dsurefire.failIfNoSpecifiedTests=false" test
.\mvnw.cmd -pl chatbot-service verify
~~~

Expected invalid requests and constraint violations may produce error messages during a successful run. Check the final Maven result and summaries.

## Coverage

| Service | Verification |
| --- | --- |
| Scheduling | Accounts/profiles, Basic Auth, CSRF, roles and ownership, UTC date filters, booking and status races, SQL constraints, cache lifecycle/freshness, operation logs, trusted internal authorization, clinical proxy failures and public error paths |
| Clinical | MongoDB persistence/history, original type metadata, authorship, completed appointment authorization, nested validation, optimistic versions and concurrent HTTP writes, service credentials, safe logs, scheduling outages |
| Chatbot | Private service credentials, role-specific provider models, validation, completion budget, safe provider failures |

Concurrent booking permits one winner and one conflict. Cancellation/completion races preserve one terminal state. Prescription and medical-record updates with the same version produce one success and one conflict. Workers use independent transactions and bounded waits.

Ordinary SQL fixtures roll back. Tests requiring committed fixtures remove their own rows explicitly. Clinical tests delete only their own document IDs; they do not clear entire collections. SQL counters and database metadata may advance. Use development databases.

## Packaged platform regression

Build the JARs first, then run:

~~~powershell
powershell.exe -NoProfile -ExecutionPolicy RemoteSigned -File scripts/verify-platform.ps1
~~~

The script starts owned temporary PostgreSQL/MongoDB containers, three packaged services, and a local provider fixture. It checks booking conflicts, clinical completion rules and ownership, stale versions, public error paths, forged actor headers, service-key enforcement, and all three chatbot roles. It deliberately stops dependencies to verify fail-closed authorization and safe 503 responses. Scheduling routes must remain usable after clinical stops.

Logs and verification.json are saved under an ignored .run/platform-* directory. Cleanup runs even if a check fails. Do not rebuild JARs while this script runs.

## Postman workflows

Use the single **Smart Healthcare Appointment System** collection with **Smart Healthcare - Local**. Set private local healthcareAdminEmail and healthcareAdminPassword; healthcareBaseUrl points to scheduling, normally http://localhost:8080. Start clinical for document workflows. Internal service keys and provider credentials belong on the server, never in Postman.

Run the full collection or a complete numbered top-level folder in saved order. Nested folders depend on parent setup requests. Keep the cookie jar enabled: writes fetch fresh CSRF cookies/tokens except for deliberate security probes.

| Workflow | Saved requests | Assertions |
| --- | ---: | ---: |
| 01 - Health and Security | 11 | 26 |
| 02 - Doctors and Patients | 23 | 42 |
| 03 - Appointments | 49 | 75 |
| 04 - Clinical Documents | 59 | 85 |
| 05 - Chatbot | 29 | 52 |
| 06 - Doctor Cache | 23 | 37 |
| **Total** | **194** | **317** |

Automatic CSRF fetches add 107 requests. Generated IDs, passwords, and tokens use Healthcare-specific namespaces to avoid other projects. Shared credential placeholders remain blank.

Appointment and clinical workflows retain synthetic history because the API has no history deletion route. Each rerun creates a tagged fixture set. Finish remaining confirmation/deletion requests after interrupting a workflow that cleans up unused profiles.

Include the ignored local collection in isolated platform verification:

~~~powershell
powershell.exe -NoProfile -ExecutionPolicy RemoteSigned -File scripts/verify-platform.ps1 -RunPostman
~~~

This uses temporary admin credentials and test-provider models. The migration regression ran in remote mode against the actual chatbot service backed by a local provider fixture. Exports and connection configuration remain ignored. The [API reference](API.md) supplies manual requests for clones without the export.

For live provider testing, configure the [chatbot service](../chatbot-service/README.md), enable CHATBOT_MODE=remote, and match healthcareChatbotAdminModel, healthcareChatbotDoctorModel, and healthcareChatbotPatientModel to server settings. healthcareChatbotDelayMs=10000 can space free-tier requests; use 0 with fixtures. Provider outages or exhausted quotas must return 503.

## Logs and cache evidence

Scheduling writes appointment operation logs; clinical writes prescription operation logs. Correlate ATTEMPT/outcome lines by request UUID. Clinical content, passwords, and service/provider keys must not appear. Requests rejected before service invocation need not produce service-operation entries.

Postman checks response freshness and permissions. Hibernate statistics tests establish cache hits, lifecycle, invalidation, disabled-account handling, and correct reads with caching disabled. HTTP timing does not establish cache hits.
