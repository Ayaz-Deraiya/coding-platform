CREATE TABLE interview_sessions (
    id uuid PRIMARY KEY,
    user_id uuid NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    status text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'COMPLETED')),
    duration_seconds integer NOT NULL DEFAULT 3600 CHECK (duration_seconds BETWEEN 60 AND 14400),
    started_at timestamptz NOT NULL DEFAULT now(),
    expires_at timestamptz NOT NULL,
    completed_at timestamptz
);

CREATE INDEX interview_sessions_user_recent
    ON interview_sessions(user_id, started_at DESC);

CREATE TABLE interview_turns (
    id uuid PRIMARY KEY,
    session_id uuid NOT NULL REFERENCES interview_sessions(id) ON DELETE CASCADE,
    client_turn_id uuid NOT NULL,
    speaker text NOT NULL CHECK (speaker IN ('INTERVIEWER', 'CANDIDATE')),
    content text NOT NULL CHECK (length(content) BETWEEN 1 AND 10000),
    created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (session_id, client_turn_id)
);

CREATE INDEX interview_turns_session_order
    ON interview_turns(session_id, created_at, id);
