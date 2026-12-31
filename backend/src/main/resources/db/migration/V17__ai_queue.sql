CREATE TABLE ai_settings (
    singleton boolean PRIMARY KEY DEFAULT true CHECK(singleton),
    provider varchar(40) NOT NULL DEFAULT 'nvidia',
    model varchar(200) NOT NULL DEFAULT 'nvidia/nemotron-3.5-lightning-30b-a3b',
    temperature numeric(3,2) NOT NULL DEFAULT 0.30 CHECK(temperature BETWEEN 0 AND 2),
    max_output_tokens integer NOT NULL DEFAULT 2048 CHECK(max_output_tokens BETWEEN 1 AND 32768),
    reasoning_budget integer NOT NULL DEFAULT 512 CHECK(reasoning_budget BETWEEN 0 AND 32768),
    timeout_seconds integer NOT NULL DEFAULT 45 CHECK(timeout_seconds BETWEEN 5 AND 180),
    requests_per_minute integer NOT NULL DEFAULT 5 CHECK(requests_per_minute BETWEEN 1 AND 1000),
    context_tokens integer NOT NULL DEFAULT 6000 CHECK(context_tokens BETWEEN 512 AND 32000),
    contestant_allowance integer NOT NULL DEFAULT 20 CHECK(contestant_allowance BETWEEN 1 AND 1000),
    provider_blocked_until timestamptz NOT NULL DEFAULT '-infinity'
);
INSERT INTO ai_settings(singleton) VALUES(true);

CREATE TABLE ai_requests (
    id uuid PRIMARY KEY,
    workspace_id uuid NOT NULL REFERENCES contestant_workspaces(id) ON DELETE CASCADE,
    user_id uuid NOT NULL REFERENCES users(id),
    idempotency_key uuid NOT NULL,
    request_hash char(64) NOT NULL,
    question text NOT NULL,
    context_text text NOT NULL,
    status varchar(16) NOT NULL DEFAULT 'QUEUED' CHECK(status IN ('QUEUED','ACTIVE','COMPLETED','FAILED','CANCELLED')),
    response_text text NOT NULL DEFAULT '',
    error_code varchar(60),
    available_at timestamptz NOT NULL DEFAULT now(),
    lease_token uuid,
    lease_until timestamptz,
    dispatch_attempts integer NOT NULL DEFAULT 0 CHECK(dispatch_attempts BETWEEN 0 AND 3),
    prompt_tokens integer NOT NULL DEFAULT 0,
    output_tokens integer NOT NULL DEFAULT 0,
    created_at timestamptz NOT NULL DEFAULT now(),
    completed_at timestamptz,
    UNIQUE(user_id,idempotency_key)
);
CREATE UNIQUE INDEX ai_one_pending_per_contestant ON ai_requests(user_id) WHERE status IN ('QUEUED','ACTIVE');
CREATE INDEX ai_request_dispatch_idx ON ai_requests(status,available_at,created_at,id);
CREATE INDEX ai_workspace_history_idx ON ai_requests(workspace_id,created_at DESC);

CREATE TABLE ai_dispatches (
    id uuid PRIMARY KEY,
    request_id uuid REFERENCES ai_requests(id) ON DELETE SET NULL,
    attempt_number integer NOT NULL,
    provider varchar(40) NOT NULL,
    model varchar(200) NOT NULL,
    dispatched_at timestamptz NOT NULL DEFAULT now(),
    finished_at timestamptz,
    http_status integer,
    error_code varchar(60),
    prompt_tokens integer NOT NULL DEFAULT 0,
    output_tokens integer NOT NULL DEFAULT 0
);
CREATE INDEX ai_dispatch_rolling_idx ON ai_dispatches(dispatched_at DESC);
CREATE INDEX ai_dispatch_request_idx ON ai_dispatches(request_id,attempt_number);
