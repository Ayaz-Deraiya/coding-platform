# coding-platform

This repository has three independent build and deployment units:

| Folder | Deployment | Build |
| --- | --- | --- |
| `backend/` | API and PostgreSQL on the backend VM | `docker compose up --build -d` from `backend/` |
| `judge-worker/` | Isolated Linux judge VM | `docker compose up --build -d` from `judge-worker/` |
| `frontend/` | Static frontend on a free hosting service, or a separate Nginx container | `npm install && npm run build` or `docker compose up --build -d` from `frontend/` |

Each folder has its own Dockerfile and Compose file. There is no root build and no `.env` file. All container settings, including credentials, are in the respective Compose files as requested. **Replace every `change-this-*` value before deployment.** The worker token must match in `backend/docker-compose.yml` and `judge-worker/docker-compose.yml`. Set `BACKEND_URL` to the publicly reachable HTTPS backend address and `CORS_ORIGIN` to the frontend site's origin. For a separately hosted static frontend, set `VITE_API_URL` to the backend API URL (for example, `https://<backend-host>/api/v1`) when building. The frontend defaults to the same-origin `/api/v1`; the local Nginx frontend proxies that path to the backend on Docker Desktop, and the Vite development server proxies it to `http://localhost:8080`.

## Current functions

- PostgreSQL migrations and an admin bootstrap account.
- Participant registration and short-lived JWT login, with the active login shared across same-origin tabs.
- Public coding/MCQ listings with `/problem/coding/<slug>` and `/problem/mcq/<slug>` pages; drafts can be published publicly or kept private for administrators. Coding questions carry DSA difficulty tags and private test bundles; MCQs support selectable categories, 2-10 options and single- or multiple-correct answers.
- Published practice problem `count-subarrays-at-most-k`, with two public examples and 450 private cases covering boundary values, large arrays, and deterministic randomized inputs. A submitted two-pointer C++20 reference solution passed all 450 cases.
- Contest listing; draft creation, fixed public coding or MCQ revision binding, scheduling, registration status and standings. Contests can be coding-only, MCQ-only, or mixed. Contest pages show problems and a separate Ranking page; ranking usernames open public profiles in a new tab. Registered contests offer an Enter action and visual registered/live status. Contest administrators can remove drafts and ended contests; registrations and standings are deleted, while contest submissions remain in user history without their contest association. Scheduled and running contests cannot be removed.
- Official submissions with source snapshots, idempotency keys, durable PostgreSQL jobs, worker leases and fenced result finalization.
- A separate polling worker with pinned C17, C++20, Java 21 and Python 3 profiles, compile and run isolation via nsjail, and exact/token checkers.
- React screens for accounts, problem solving, profile, contests, standings and a two-section admin portal for publishing questions or contests. Coding questions use a Markdown problem statement and a ZIP of paired input/output test files; MCQs use a separate prompt, category, configurable answer choices and single/multiple correct answers. The public question catalog supports search by name, ordinal number or problem ID, and category filtering. Authors upload coding test bundles as ZIP files containing paired `input/input1.txt`, `output/output1.txt` files, numbered consecutively up to 500 cases (10 MB ZIP and 5 MB expanded bundle limits). MCQ answers are checked server-side; correct options are not returned with question data. Correct contest MCQ answers are scored once in contest standings. The profile contains recent practice statistics and a Submissions tab with saved source code. The full-height solving workspace has Description, Testcase and Submissions tabs beside a syntax-highlighted CodeMirror editor; selecting a submission opens a fourth Submission tab with its verdict and saved source, plus the failed test-case number for wrong answers. Public examples automatically appear as selectable testcases, including multiline inputs; users can add or remove cases up to five, and Run judges all cases with individual results. The editor includes language starter code, local drafts, Reset code, line numbers, Tab indentation, Ctrl+' for Run and Ctrl+Enter for Submit.
- Practice Run uses custom input and optional expected output. The backend queues it separately from official submissions, and the judge worker returns program output, errors and a green or red verdict. Submit still checks the private problem tests.
- Problem statements support `## Problem`, `## Input`, `## Output`, `## Examples` and `## Constraints` sections. The first-squares example includes public examples and constraints. The exact checker ignores trailing whitespace and line-ending differences, so visually identical answers such as `25` and `25\n` match.

The worker checks sandbox prerequisites and isolation before claiming jobs; it refuses startup if checks fail. A full production-like Linux security suite, capacity tests, MCQ, rejudge and advanced scoring policies are still pending. Do not treat a successful build alone as production security validation. See [delivery plan](docs/delivery-plan.md).

## Deployment order

1. Replace every placeholder credential and hostname in the three Compose files and `backend/Caddyfile`. Use the same long `WORKER_SHARED_TOKEN` on both VMs.
2. Set `CORS_ORIGIN` in `backend/docker-compose.yml` to the hosted frontend origin. When building the frontend for separate static hosting, set `VITE_API_URL` to `https://<backend-host>/api/v1` (in PowerShell: `$env:VITE_API_URL = "https://<backend-host>/api/v1"` before `npm run build`).
3. On the backend VM, run `docker compose up --build -d` from `backend/`. PostgreSQL and API run there; Caddy terminates HTTPS on ports 80/443.
4. On a dedicated Linux judge VM with cgroups v2, run `docker compose up --build -d` from `judge-worker/`. Set its `BACKEND_URL` to the HTTPS backend origin. This worker uses a privileged container to configure nsjail and cgroups; keep the VM dedicated to judging and validate the sandbox policy on that host.
5. Build and deploy `frontend/dist/` to the static hosting service. Its Compose file is available for a separate Nginx deployment.

## Local checks

From each folder, run `docker compose config --quiet` to check Compose syntax. Backend and worker builds use Maven inside their Dockerfiles, while the frontend builds with npm. Docker Desktop must be running for container builds.

The local smoke test is `backend/scripts/smoke.ps1`. It exercises health, admin login, problem publication, contest setup, registration, idempotent submission and worker lease finalization. `-LeaveJobQueued` leaves a Python submission for a real judge worker. The separate worker image passed `--verify-only` checks for filesystem isolation, denied internet sockets, and accepted programs in C17, C++20, Java 21 and Python 3. It also judged a queued Python submission as `ACCEPTED` on Docker Desktop. Repeat the sandbox and language-profile checks on the dedicated production Linux VM before opening the service to untrusted submissions.

The current local end-to-end check also confirmed a custom Run as `ACCEPTED`, another as `WRONG_ANSWER` with the actual output returned, and an official submission as `ACCEPTED` with its saved source retrievable.
