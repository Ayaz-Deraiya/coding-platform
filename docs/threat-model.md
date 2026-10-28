# Initial threat model

Untrusted submissions can attempt resource exhaustion, file reads, network access, privilege escalation and kernel exploitation. The API is a separate security domain and never launches submitted code. The worker receives bounded, checksum-verified job data over an authenticated HTTPS connection and has no primary database credentials. Its nsjail adapter configures an unprivileged identity, isolated namespaces, cgroup v2 limits, a seccomp policy, read-only toolchains and disposable scratch. The worker refuses to claim jobs if its startup checks fail. These controls still require validation on the dedicated production-like Linux VM.

The startup probe checks Python execution and basic filesystem and socket denial. Before production use, integration tests must additionally demonstrate fork-bomb containment, wall-time enforcement, output caps, full descendant cleanup, and all four language profiles. A production-like Linux host is required for this validation.
