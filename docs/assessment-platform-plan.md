# Technical assessment platform extension

## Architecture before implementation

The React 19/Vite frontend uses CodeMirror for coding practice. `main.tsx`, `AdminPortal.tsx` and `SolveWorkspace.tsx` handle public problems, accounts, contests, administration and submissions. The Spring Boot 3.5 API uses JDBC, JWT bearer authentication and Flyway migrations on PostgreSQL. Existing tables link users to roles, problems to immutable revisions and bundles, contests to revision snapshots, registrations and standings, and submissions to durable leased judge jobs. Practice runs share the worker protocol. Artifacts are stored on the API filesystem. The separate Java judge worker uses nsjail and checks isolation before claiming work.

The current system has no tenant workspace, private contest invitation, attempt clock, seat allocation, repository execution workflow, AI request queue or proctoring session. Legacy author and contest administrator authorities are broad, and JWT role claims can remain valid after role revocation. Existing public results can expose source from completed contests. Public problems and contests use global identifiers and current contest MCQ evaluation has to be checked against the bound revision. These boundaries must be resolved before introducing tenant content.

## Component and database design

Reuse the existing users, roles, question revisions and test bundles. Retain existing public routes and the `CODING` type. Introduce a single Super Admin role, a Personal Contest Maker role, an explicit workspace with an independent UUID and owner, and membership records. A nullable workspace relationship on legacy platform content preserves existing IDs and distinguishes platform scope from tenant scope. Tenant questions, bundles and contests require workspace ownership. Inherit the ownership through revisions and contest associations, and enforce matching ownership when binding records. Public queries exclude tenant content. Super Admin access to tenant content must be through a separate audited support endpoint.

Add contest settings and invitations with normalized recipient identity, hashed expiring tokens, and a unique recipient per contest. Persist an individual attempt and a global active-seat lease per user. Use a row-level lock on the contest record for atomic admission and enforce 20 concurrent participants per contest and renew leases transactionally. Resolve all attempt and assessment requests from authenticated user and immutable contest binding. Finalization or lease expiry releases seats. Persist configured proctoring policy and randomization seed at publication or attempt start.

Repository templates will store a validated archive manifest, permitted paths, known environment profile, command allowlist and distinct public and protected evaluation artifacts. Contestant workspaces reference the immutable template and attempt, store versioned edits, and have their own execution job leases. Repository execution needs a dedicated bounded sandbox adapter with no host secrets, arbitrary network access or Docker socket, plus deterministic cleanup and protected evaluation jobs.

PostgreSQL already supplies durable queues and locking. Add AI conversations, request records with idempotency and one outstanding request per contestant, provider dispatch history and global dispatch configuration. Reserve upstream dispatches under a shared database lock and persist every attempt, including retries, before calling the provider. Pace and cap requests across every backend instance. Store only bounded relevant source excerpts, never hidden evaluation material. Provider configuration and secrets remain in the backend. Mock the provider in integration tests. Confirm deployment rights with the provider before commercial operation.

Add proctoring sessions, monotonic events, metric summaries, private photo references, review decisions and retention timestamps. Use an authenticated short-lived session and per-session signing key for replay protection. Analyze camera frames locally, upload only authorized evidence, and use manual review. Store private images outside PostgreSQL using an interchangeable protected artifact store. Evidence access is audited, and retention deletion removes both metadata and objects. No camera metric automatically determines assessment grades.

## API contracts and authorization

Keep existing `/api/v1` prefix. All new authenticated APIs derive user identity from the verified JWT subject and current database account status and roles; they never accept a caller-selected owner. IDs are opaque UUIDs. Operations return 404 for absent or inaccessible tenant resources, 403 for insufficient permissions, 409 for conflicting state and 400 for invalid input.

| Phase | Endpoint group | Contract |
| --- | --- | --- |
| 1 | `/admin/users`, `/admin/users/{id}/contest-maker`, `/admin/users/{id}/status`, `/admin/audit`, `/contest-makers/me` | Paginated identity data, idempotent grant/revoke, status change, audited administrative changes, own workspace identity |
| 2 | `/question-bank`, `/question-bank/{id}/revisions`, `/question-bank/{id}/publish`, `/question-bank/{id}`, `/question-bank/test-bundles` | Tenant-owned private catalog, immutable revisions, publish within workspace, soft delete, bounded bundle upload |
| 3 | `/contests`, `/contests/{id}/invitations`, `/invitations`, `/attempts` | Ownership-scoped draft mutations, validation preview/import, token redemption, invitation-gated registration, atomic start/heartbeat/finalize with waiting status |
| 4 | `/repositories`, `/workspaces`, `/workspaces/{id}/files`, `/workspaces/{id}/runs`, `/workspaces/{id}/submit` | Validate template, independent file versioning, permitted path editing, command allowlist, queued evaluation, protected results |
| 5 | `/ai/requests`, `/ai/requests/{id}`, `/ai/requests/{id}/events` | Idempotent queue, position/estimate, cancellation, authenticated response stream, usage accounting |
| 6 | `/proctoring/sessions`, `/proctoring/events`, `/proctoring/evidence` | Consent-gated sessions, signed and idempotent batches, validated image type/size, heartbeat and retention |
| 7 | `/analytics/contests/{id}`, `/analytics/contests/{id}/participants/{id}`, `/analytics/contests/{id}/export`, `/admin/settings` | Tenant-filtered aggregate metrics and participant review, protected photo access, CSV, global settings |

## Phases and acceptance gates

1. Introduce identity and explicit workspace ownership, enforce role changes immediately, scope existing APIs and test role escalation and cross-tenant access. Files: Flyway migration, authentication/security, workspace and administration controllers, existing content and contest access queries, API contract and integration test script.
2. Reuse the question authoring UI and validated bundle upload for isolated private banks. Add edit/delete/versioning, and prove cross-tenant IDs and bundle attaches fail and public catalog remains unchanged.
3. Extend existing contest creation and registration into invitation-only publishing, CSV preview/import and attempts. Test concurrent admission, reconnect, lease expiry, unauthorized URL and immutable question binding.
4. Add repository template and workspace UI, versioned writes, controlled execution and hidden evaluation. Test path traversal, symlinks, archive bombs, isolation, command restrictions and cleanup before enabling execution.
5. Add the provider abstraction, NVIDIA configuration, database-backed global queue and bounded context retrieval. Test 20 concurrent users, multi-instance rate limit, cancellation, retries, timeouts and 429 handling against a mock upstream.
6. Add device check, consent, browser-local monitoring, event batching and protected photos. Test synthetic events, interruption and every configured capture interval; keep continuity representations local and ephemeral.
7. Add role-specific analytics, evidence review, CSV results, global settings, audits and infrastructure health. Test ownership and evidence retention.
8. Run multi-instance integration, load, vulnerability and Linux judge isolation tests, and document deployment, backups, provider usage terms and privacy policies.

Use a fresh isolated PostgreSQL database for integration tests; the existing local volume contains real project data and has previously reported a schema version beyond the checked-in V8 migrations. Never reset it to run tests. Prefer additive migrations numbered beyond the observed version and validate both fresh and upgraded schema paths. Each phase must have its build and applicable integration checks before the next phase begins.

## Security and infrastructure risks

- Role and tenant authorization must occur in the API and ownership-scoped SQL. Existing anonymous public routes must never expose private contest or question content, including finished submissions.
- Repository archives and remote sources require strict normalization and bounded validation, including SSRF and symlink defenses. Execution is disabled until an isolated repository evaluator passes security tests.
- PostgreSQL coordination avoids extra infrastructure at prototype scale. Measure contention and capacity before increasing the initial 20 active seats or adding Redis.
- The upstream five-request rolling window is global. Queue wait and provider outage policy must be communicated consistently during contests; the editor remains usable while waiting.
- Keep AI secrets out of browser bundles and execution environments. The provider may receive contestant code only under the disclosed assessment policy.
- Client telemetry cannot establish device integrity. Evidence is a manual-review signal and requires consent, retention and restricted access controls.
- Use HTTPS for deployed API and worker traffic, private storage and validated Linux sandbox configuration. Local development networking is limited to the development machine.

## Implementation record

### Phase 1

Implemented V12, current-account authorization, single Super Admin bootstrap, explicit workspace ownership, scoped legacy queries, maker grant/revoke and suspension APIs, user management UI, and audit entries. `backend/scripts/tenancy-smoke.ps1` checks authorization using real JWTs and `backend/scripts/tenancy-constraints.sql` tests PostgreSQL ownership and cross-tenant relationships. The original `smoke.ps1` passed against an isolated test stack. Next phases use the existing PostgreSQL deployment.

### Phase 2

Implemented V13, `QuestionBankService`, `QuestionBankController` and shared `TestBundleService`, and reused the authoring form for the maker portal. Tenant slugs are independently unique, private visibility and workspace assignment are enforced, edits create immutable revisions, and removal disables the question without deleting its versions. The question-bank integration tests and legacy smoke test passed.

### Phase 3

Implemented V14–V15, private contest manager, invite preview/import and redemption, accepted-invitation registration, immutable publication, individual timed attempts, database-coordinated per-contest admission with a unique active lease per user, reconnect/heartbeat/finalization, and the per-contest seat limit. Public contests also use the seat reservation. Private MCQ responses confirm receipt without returning correctness. Final results remain gated on release. Registered invitees receive in-app invitations. Unregistered invitees have secure expiring invitation links; optional SMTP delivery was completed during final integration.

The API integration test `backend/scripts/attempts-smoke.ps1` passed with 21 simultaneous joins and exactly 20 active seats, plus reuse after final submission. The legacy smoke test and preceding role/question-bank tests also passed.

### Phase 4

V16 introduces immutable repository templates, independently initialized contestant workspaces, versioned source files and edit events. `RepositoryArchive` validates bounded ZIPs using Apache Commons Compress's central-directory metadata for Unix file types, and stores only validated text files; no ZIP paths are extracted directly. `RepositoryQuestionController` implements creator-only authoring and immutable replacement revisions. `RepositoryWorkspaceController` enforces attempt ownership and server-side edit policies, rejects stale write versions and queues public and hidden evaluation through the existing judge protocols.

`RepositoryJudge` runs the initial Python standard-library stdin/stdout profile against each test in a fresh read-only repository mount. Hidden test data is passed as stdin and expected output is compared outside the submitted process. Only public execution returns output. The worker advertises the new profile explicitly so older workers continue servicing traditional submissions. Real Docker Desktop sandbox checks and `backend/scripts/repository-smoke.py` passed, including traversal, symbolic links, oversized ZIP entries, distinct contestant files, read-only paths, optimistic version conflicts, accepted and wrong-answer evaluations, and attempt termination. The original worker API smoke test also passed.

The browser components are `RepositoryAuthor` and `RepositoryWorkspace`, using the existing CodeMirror editor with a file tree, search, tabs, local recovery, server autosave, public test output, and explicit reset/submit. The initial repository profile intentionally supports ZIP-based Python CLI projects with standard-library dependencies and bounded input/output tests. A Git URL importer and other build/environment profiles require their own secure execution adapters and tests.

Archive library reference: [Apache Commons Compress ZIP API](https://commons.apache.org/proper/commons-compress/apidocs/org/apache/commons/compress/archivers/zip/ZipFile.html).

### Phase 5

V17 adds database-coordinated AI settings, request records, one-outstanding-request uniqueness, and append-only upstream dispatch history. `AiQueueService` reserves dispatches under a PostgreSQL row lock, checks the rolling minute and pacing interval, and persists retry accounting and provider cooldown. `OpenAiCompatibleProvider` uses the NVIDIA-compatible streaming chat endpoint and backend-only environment credentials. `AiContextService` retrieves permitted files related to the opened file and prompt, redacts recognized sensitive values, and keeps hidden tests and restricted paths outside the context. `AiAssistant` polls queue state and partial completion text without blocking the editor, and exposes explicitly reviewed file replacement suggestions. `AiSettings` exposes provider configuration and observed request and token usage to the Super Admin.

The default upstream is NVIDIA's nemotron-3.5-lightning-30b-a3b endpoint. The provider key is supplied as `NVIDIA_API_KEY` and is never written into source code. `AI_BASE_URL` and `AI_API_KEY` allow deployment-specific configuration for another OpenAI-compatible provider. NVIDIA's published trial terms limit trial access to internal evaluation and prohibit production use without appropriate commercial access. Obtain permitted service terms before serving actual commercial contests and review confidential code processing with the organization. Model/API references: [NVIDIA API reference](https://build.nvidia.com/nvidia/nemotron-3.5-lightning-30b-a3b/apireference), [NVIDIA trial agreement](https://assets.ngc.nvidia.com/products/api-catalog/legal/NVIDIA%20API%20Trial%20Terms%20of%20Service.pdf), [NVIDIA API FAQ](https://docs.api.nvidia.com/nim/docs/product).

The two-instance integration test with the synthetic provider passed with 20 simultaneous requests, a five-request rolling upstream limit, retry handling for rate limits and timeouts, and restricted context redaction.

### Phase 6

V18, `ProctoringController`, `PhotoController`, `EvidenceStore` and the browser monitoring components add configurable device checks, consent, local face detection and optional per-session continuity comparison, camera and tab incident reporting, signed event batches, replay detection, and bounded JPEG capture. The browser loads the bundled face models locally. Evidence is encrypted before storage and viewing is subject to ownership, audit and short-lived signed links. Retention removes expired evidence automatically.

The monitoring state tests passed for permission denial, disconnection, uncertain detections, absence, mismatch, tab switching and all supported photograph intervals. Synthetic event and photograph integration tests verified signatures, replay handling, authorization, expiration and retention. A real webcam and diverse real-world lighting conditions have yet to be validated. The encrypted filesystem object store requires a shared private persistent volume in multi-instance deployments. An optional S3-compatible adapter encrypts before uploading, uses backend credentials for the private bucket and supports automatic deletion. Both storage implementations passed the synthetic proctoring and analytics suite; the S3 test also verified the local bucket's private access policy and empty contents after retention.

### Phase 7

`ContestAnalyticsController`, `ContestAnalyticsService`, `PlatformOverviewController`, `ContestAnalytics.tsx` and `PlatformDashboard.tsx` provide participant and question summaries, evidence galleries, audited reviews, administrative support access, CSV exports and gated results release. Metrics are computed from persisted attempts, submissions and monitoring records. The synthetic monitoring integration test with `--analytics` passed, including the review requirement and result release.

### Phase 8

Recovered the original V9–V11 scripts from the existing application image and verified their Flyway checksums against the original database history. V19 maps the incumbent administrator and participant roles and enforces private invitations, workspace and attempt bindings, AI ownership, evidence event association, and published configuration integrity. V20 adds question tags, explanations, starter code, positive and negative marks, partial scoring, option randomization and per-question execution limits. Old worker profiles remain eligible for traditional jobs and new features require the corresponding worker capability.

The clean PostgreSQL test database migrated successfully from V1 to V20. A separate copy of the original V11 database migrated successfully through V20, retaining its 82 public catalog questions and its sole administrator. The original running environment and persistent database were left stopped and untouched. The final frontend and backend build, four worker unit tests, actual Linux sandbox profile verification, original smoke test, tenant and question-bank tests, and 21-way join test passed. The real repository and scoring tests passed, including missing-heartbeat recovery of the original attempt, deterministic option ordering, withheld correctness, negative marks, a real two-case partial DSA result, and released explanations. The AI and monitoring/analytics suites passed again on the V20 test stack. Browser state tests passed for offline draft recovery, already-committed edits with lost responses, and newer remote revision conflicts. The repository editor retries pending saves when connectivity returns and preserves conflicting drafts for explicit candidate review.

`InvitationMailService` adds optional delivery through a configured SMTP server using the existing PostgreSQL outbox. Tokens remain encrypted while queued, delivery starts after publication, concurrent schedulers claim distinct records, failures receive bounded retries, and successful or expired deliveries remove the encrypted token. A local Mailpit test passed for publication gating, correct recipient and secure link redemption. The production deployment may choose SMTP or creator-shared links.

The reproducible test stack is `backend/compose.assessment-test.yml` and uses a local mock AI endpoint and synthetic credentials. Run these tests from the repository root after building the stack with `docker compose -f backend/compose.assessment-test.yml up -d --build`. Start the judge with `docker compose -f backend/compose.assessment-test.yml --profile judge up -d --build worker` after running the legacy mock-worker smoke script. Use the test scripts under `backend/scripts`, supplying `assessment-admin@example.invalid` and `isolated-test-admin-password`. The optional `storage` and `mail` profiles supply a self-hosted test storage service and a local mail catcher. Configure the API test environment as shown in the compose file and create a private test bucket before exercising evidence upload. The mail test accepts the API and Mailpit addresses as arguments. No external provider credentials are needed.

### Deployment prerequisites and remaining limitations

- Deploy API and worker services over HTTPS, rotate the JWT, worker token, database and evidence encryption secrets, and use a private shared artifact volume. Back up PostgreSQL and artifact data together before migration, and preserve the evidence encryption key separately.
- To enable registration emails, provide `SMTP_HOST`, `SMTP_PORT`, `SMTP_USERNAME`, `SMTP_PASSWORD`, `INVITATION_FROM` and `INVITATION_PUBLIC_URL` (the HTTPS frontend base URL). TLS and SMTP authentication are enabled by default. Without an SMTP configuration, creators can share generated links privately.
- Repository evaluation supports validated ZIP-based Python standard-library CLI projects. Git URL imports and additional repository language/build profiles require secure fetch and execution adapters.
- To enable private S3-compatible evidence storage, provision a nonpublic bucket and provide `PROCTORING_S3_ENDPOINT`, `PROCTORING_S3_BUCKET`, `PROCTORING_S3_ACCESS_KEY` and `PROCTORING_S3_SECRET_KEY` on every API instance. Use restricted bucket credentials and limit object access to the API. Existing filesystem evidence remains readable with its original shared artifact volume. For deletion guarantees, configure the bucket without retained object versions or configure their expiration. [MinIO Java SDK](https://docs.min.io/aistor/developers/sdk/java/).
- Validate real webcam behavior, deployed HTTPS, production secret management and workload capacity before live use. Camera analytics are reviewer signals and must not be used as automatic proof of misconduct.

### Assessment entry, practice repositories, and account verification

V21 makes camera, face-presence, tab visibility and fullscreen monitoring mandatory for new and upcoming assessments. The browser requires consent and a successful camera check before starting an attempt, restores monitoring on reconnect and blocks editing while fullscreen is exited. Reference and periodic photographs are enabled initially and remain configurable through assessment policy. Public repository practice is separate from timed assessments and uses independently owned, versioned workspaces. Three example exercises are generated by `backend/scripts/seed-debugging-practice.py`. V22 extends the existing global AI queue and ownership checks to public practice, with a limited number of AI requests per example.

V23 requires prospective registrants to submit their handle, email and password before requesting a one-time email code. The server keeps a short-lived challenge containing the password hash, and creates the user and its roles atomically only after the code is verified. Codes expire after ten minutes, permit five attempts and have a sixty-second resend cooldown. Duplicate email and handle conflicts are reported separately. Expired challenges are removed automatically. Existing verified accounts retain their access, and pre-V23 unfinished accounts can still be verified. Brevo SMTP is configured through ignored local environment settings. Verification messages identify Online Judge and are sent using the configured `VERIFICATION_FROM` verified identity. Set `EMAIL_VERIFICATION_ENABLED=true`, `EMAIL_VERIFICATION_SECRET`, SMTP relay credentials and `VERIFICATION_FROM` for the running API. If Brevo blocks the deployment address, authorize the address through the account's security settings using the [Brevo SMTP troubleshooting instructions](https://help.brevo.com/hc/en-us/articles/115000188150-Troubleshooting-Issues-with-Brevo-SMTP).

`backend/scripts/public-debugging-and-verification-smoke.py` checks email verification with Mailpit, public workspace ownership and real sandbox evaluation, AI through a mock upstream, and monitored assessment startup. It uses synthetic accounts and code only.
