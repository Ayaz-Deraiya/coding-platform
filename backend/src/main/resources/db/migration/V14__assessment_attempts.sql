ALTER TABLE contests ADD COLUMN title varchar(160);
ALTER TABLE contests ADD COLUMN description text NOT NULL DEFAULT '';
ALTER TABLE contests ADD COLUMN instructions text NOT NULL DEFAULT '';
ALTER TABLE contests ADD COLUMN attempt_duration_seconds integer CHECK (attempt_duration_seconds BETWEEN 60 AND 604800);
ALTER TABLE contests ADD COLUMN max_participants integer CHECK (max_participants BETWEEN 1 AND 100000);
ALTER TABLE contests ADD COLUMN randomize_questions boolean NOT NULL DEFAULT false;
ALTER TABLE contests ADD COLUMN results_released boolean NOT NULL DEFAULT false;
ALTER TABLE contests ADD COLUMN proctoring_policy jsonb NOT NULL DEFAULT '{}'::jsonb;
UPDATE contests SET title=slug WHERE title IS NULL;
ALTER TABLE contests ALTER COLUMN title SET NOT NULL;
ALTER TABLE contests ALTER COLUMN title SET DEFAULT '';

CREATE TABLE contest_invitations (
    id uuid PRIMARY KEY,
    contest_id uuid NOT NULL REFERENCES contests(id),
    email varchar(320) NOT NULL,
    user_id uuid REFERENCES users(id),
    display_name varchar(160),
    token_hash char(64) NOT NULL UNIQUE,
    expires_at timestamptz NOT NULL,
    accepted_at timestamptz,
    created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE(contest_id,email),
    UNIQUE(contest_id,user_id),
    CHECK (email=lower(email))
);
CREATE INDEX invitations_user_idx ON contest_invitations(user_id,contest_id);

CREATE TABLE contest_attempts (
    id uuid PRIMARY KEY,
    contest_id uuid NOT NULL REFERENCES contests(id),
    user_id uuid NOT NULL REFERENCES users(id),
    status varchar(16) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE','SUBMITTED','EXPIRED')),
    started_at timestamptz NOT NULL DEFAULT now(),
    expires_at timestamptz NOT NULL,
    completed_at timestamptz,
    UNIQUE(contest_id,user_id),
    UNIQUE(id,user_id),
    UNIQUE(id,contest_id,user_id),
    FOREIGN KEY(contest_id,user_id) REFERENCES registrations(contest_id,user_id)
);
CREATE INDEX contest_attempts_status_idx ON contest_attempts(contest_id,status);

CREATE TABLE active_seat_leases (
    user_id uuid PRIMARY KEY REFERENCES users(id),
    attempt_id uuid NOT NULL UNIQUE,
    lease_until timestamptz NOT NULL,
    FOREIGN KEY(attempt_id,user_id) REFERENCES contest_attempts(id,user_id) ON DELETE CASCADE
);
CREATE INDEX active_seat_expiry_idx ON active_seat_leases(lease_until);

ALTER TABLE submissions ADD COLUMN contest_attempt_id uuid;
ALTER TABLE submissions ADD CONSTRAINT submission_attempt_owner_fk
    FOREIGN KEY(contest_attempt_id,contest_id,user_id) REFERENCES contest_attempts(id,contest_id,user_id);
ALTER TABLE practice_runs ADD COLUMN contest_attempt_id uuid;
ALTER TABLE practice_runs ADD CONSTRAINT practice_run_attempt_owner_fk
    FOREIGN KEY(contest_attempt_id,user_id) REFERENCES contest_attempts(id,user_id);

-- Private assessment content stays private after completion or archival.
ALTER TABLE submissions ADD COLUMN private_assessment boolean NOT NULL DEFAULT false;
CREATE FUNCTION verify_submission_workspace() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.contest_id IS NOT NULL AND NOT EXISTS (
        SELECT 1 FROM contests c JOIN contest_problems cp ON cp.contest_id=c.id
        WHERE c.id=NEW.contest_id AND c.workspace_id IS NOT DISTINCT FROM NEW.workspace_id
        AND cp.problem_revision_id=NEW.problem_revision_id
        AND (c.visibility='PRIVATE')=NEW.private_assessment
    ) THEN
        RAISE EXCEPTION 'Submission contest scope mismatch' USING ERRCODE='23514';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER submission_workspace_check BEFORE INSERT OR UPDATE OF contest_id,workspace_id,problem_revision_id,private_assessment
ON submissions FOR EACH ROW EXECUTE FUNCTION verify_submission_workspace();
