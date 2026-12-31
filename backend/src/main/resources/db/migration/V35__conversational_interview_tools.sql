ALTER TABLE interview_sessions
    ADD COLUMN estimated_minutes integer
        CHECK (estimated_minutes BETWEEN 5 AND 120);

ALTER TABLE interview_turns
    ADD COLUMN turn_type varchar(20) NOT NULL DEFAULT 'CONVERSATION'
        CHECK (turn_type IN ('CONVERSATION', 'CODE', 'CODE_RESPONSE')),
    ADD COLUMN metadata_json jsonb NOT NULL DEFAULT '{}'::jsonb,
    ADD COLUMN responds_to_turn_id uuid REFERENCES interview_turns(id);

CREATE TABLE interview_code_challenges (
    turn_id uuid PRIMARY KEY REFERENCES interview_turns(id) ON DELETE CASCADE,
    session_id uuid NOT NULL REFERENCES interview_sessions(id) ON DELETE CASCADE,
    language_profile varchar(40) NOT NULL
        CHECK (language_profile IN ('c17-gcc', 'cpp20-gcc', 'java21', 'python3')),
    tests_json jsonb NOT NULL
        CHECK (jsonb_typeof(tests_json) = 'array' AND jsonb_array_length(tests_json) BETWEEN 1 AND 6)
);

CREATE TABLE interview_code_runs (
    id uuid PRIMARY KEY,
    turn_id uuid NOT NULL REFERENCES interview_code_challenges(turn_id) ON DELETE CASCADE,
    session_id uuid NOT NULL REFERENCES interview_sessions(id) ON DELETE CASCADE,
    language_profile varchar(40) NOT NULL
        CHECK (language_profile IN ('c17-gcc', 'cpp20-gcc', 'java21', 'python3')),
    source_code text NOT NULL,
    source_sha256 char(64) NOT NULL,
    test_manifest_sha256 char(64) NOT NULL,
    state varchar(20) NOT NULL DEFAULT 'QUEUED'
        CHECK (state IN ('QUEUED', 'LEASED', 'FINISHED')),
    verdict varchar(40),
    actual_output text,
    error_output text,
    lease_owner text,
    lease_token uuid,
    lease_until timestamptz,
    attempts integer NOT NULL DEFAULT 0,
    created_at timestamptz NOT NULL DEFAULT now(),
    finished_at timestamptz
);

CREATE INDEX interview_code_runs_dispatch_idx
    ON interview_code_runs(state, created_at);
CREATE INDEX interview_code_runs_turn_recent
    ON interview_code_runs(turn_id, created_at DESC);
