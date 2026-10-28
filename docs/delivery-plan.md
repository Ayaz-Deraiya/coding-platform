# Delivery plan

## Assumptions

- PostgreSQL is the system of record.
- Spring Boot API and Linux judge workers are separate deployables.
- Local judging runs in nsjail with Linux namespaces, cgroups v2, a syscall policy, no internet socket, and an unprivileged UID map. Production judging still requires validation on the dedicated Linux VM.
- The frontend is a separate static build with accounts, published problems, a code editor, submissions, contests, standings and basic administration.

## Phase sequence

1. **Foundation:** repository modules, migration, contracts, CI, health endpoint. Verify Maven build, frontend build, PostgreSQL migration, contract validation.
2. **Identity and content:** JWT login, role and owner authorization, immutable test bundles, problem revisions, contests, enrollment. Core routes exist; complete authorization and immutability tests remain.
3. **Judge MVP:** C, C++, Java and Python accepted programs passed the container self-test; a queued Python submission completed as `ACCEPTED`. Validate wrong answer, compile error, runtime error, timeout, memory and output limits on the dedicated Linux VM for every language.
4. **Durable dispatch:** submission and outbox transaction, leasing with fencing, bounded retries and authenticated finalizer exist. Crash, stale callback and DB restart integration tests remain.
5. **Contest scoring and product UI:** basic ICPC standings rebuild, editor, history, rankings and admin screens exist. Points policy, MCQ, freeze snapshots and rejudge remain. Verify complete end-to-end journey and restricted-data views.
6. **Operations:** metrics, alerts, backups and restore drill, deployment images, security review and capacity tests on production-like Linux.

## Production decision register

Owners must choose and pin the Linux distribution and kernel, sandbox tool/version, compiler versions, artifact store, retention policy, language limits, tie-break rule, authentication session model, and infrastructure budget. These choices affect security and judging consistency.

## Release blockers

The blueprint's release gates remain: no sandbox escape, hidden-test exposure, unauthorized operation, lost submission, double-counted score, or unverifiable judge result. No current artifact should be deployed as a live judge.
