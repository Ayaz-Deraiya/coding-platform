CREATE TABLE interview_invitations (
    id uuid PRIMARY KEY,
    workspace_id uuid REFERENCES contest_maker_workspaces(id),
    created_by uuid NOT NULL REFERENCES users(id),
    candidate_name varchar(160) NOT NULL,
    candidate_email varchar(320) NOT NULL,
    role_title varchar(200) NOT NULL,
    job_description text NOT NULL,
    resume_text text NOT NULL,
    token_hash char(64) NOT NULL UNIQUE,
    status varchar(16) NOT NULL DEFAULT 'PENDING'
        CHECK (status IN ('PENDING', 'ACTIVE', 'COMPLETED', 'REVOKED', 'EXPIRED')),
    duration_seconds integer NOT NULL CHECK (duration_seconds BETWEEN 900 AND 7200),
    expires_at timestamptz NOT NULL,
    consented_at timestamptz,
    created_at timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX interview_invitations_workspace_recent
    ON interview_invitations(workspace_id, created_at DESC);
CREATE INDEX interview_invitations_owner_recent
    ON interview_invitations(created_by, created_at DESC);

ALTER TABLE interview_sessions
    ALTER COLUMN user_id DROP NOT NULL,
    ADD COLUMN invitation_id uuid UNIQUE REFERENCES interview_invitations(id) ON DELETE CASCADE,
    ADD COLUMN assessment_status varchar(16) NOT NULL DEFAULT 'NOT_REQUESTED'
        CHECK (assessment_status IN ('NOT_REQUESTED', 'PENDING', 'GENERATING', 'READY', 'FAILED')),
    ADD COLUMN assessment_started_at timestamptz,
    ADD COLUMN assessment_json jsonb,
    ADD COLUMN assessment_error varchar(60);

ALTER TABLE interview_turns
    ADD COLUMN reply_to_turn_id uuid UNIQUE REFERENCES interview_turns(id) ON DELETE CASCADE;

CREATE INDEX interview_sessions_invitation
    ON interview_sessions(invitation_id) WHERE invitation_id IS NOT NULL;
