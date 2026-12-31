ALTER TABLE users ADD COLUMN email_verified_at timestamptz DEFAULT now();
CREATE TABLE email_verification_codes (
    user_id uuid PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
    code_hash text NOT NULL,
    expires_at timestamptz NOT NULL,
    sent_at timestamptz NOT NULL DEFAULT now(),
    failed_attempts integer NOT NULL DEFAULT 0 CHECK (failed_attempts BETWEEN 0 AND 5)
);

ALTER TABLE contestant_workspaces ALTER COLUMN attempt_id DROP NOT NULL;
ALTER TABLE contestant_workspaces ADD COLUMN practice_user_id uuid REFERENCES users(id);
ALTER TABLE contestant_workspaces ADD CONSTRAINT workspace_context_check CHECK ((attempt_id IS NULL) <> (practice_user_id IS NULL));
ALTER TABLE contestant_workspaces ADD UNIQUE(practice_user_id,revision_id);
DROP TRIGGER workspace_attempt_question_check ON contestant_workspaces;
CREATE OR REPLACE FUNCTION verify_workspace_attempt_question() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.attempt_id IS NULL THEN
        IF NOT EXISTS(SELECT 1 FROM problem_revisions r JOIN problems p ON p.id=r.problem_id WHERE r.id=NEW.revision_id AND p.visibility='PUBLIC' AND p.workspace_id IS NULL AND p.status='PUBLISHED' AND p.question_type='REPOSITORY')
        THEN RAISE EXCEPTION 'Practice workspace requires a public repository' USING ERRCODE='23514'; END IF;
    ELSIF NOT EXISTS(SELECT 1 FROM contest_attempts a JOIN contest_problems cp ON cp.contest_id=a.contest_id WHERE a.id=NEW.attempt_id AND cp.problem_revision_id=NEW.revision_id)
    THEN RAISE EXCEPTION 'Workspace question is not bound to its attempt' USING ERRCODE='23514'; END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER workspace_attempt_question_check BEFORE INSERT OR UPDATE OF attempt_id,revision_id,practice_user_id ON contestant_workspaces FOR EACH ROW EXECUTE FUNCTION verify_workspace_attempt_question();

-- Every newly started assessment has a mandatory camera, face-presence,
-- visibility and fullscreen policy. Retain any existing optional settings.
CREATE FUNCTION mandatory_proctoring_policy(policy jsonb) RETURNS jsonb LANGUAGE sql IMMUTABLE AS $$
SELECT '{"camera":true,"tabSwitch":true,"fullscreen":true,"periodicPhotos":true,"facePresence":true,"baseline":true,"photoInterval":60,"samplingSeconds":2,"graceSeconds":6,"incidentCooldownSeconds":60,"continuityThreshold":0.65,"warningThreshold":3,"reviewRequired":true,"retentionDays":30,"availabilityWeight":40,"singleFaceWeight":35,"usableWeight":25}'::jsonb || coalesce(policy,'{}'::jsonb) || '{"camera":true,"tabSwitch":true,"fullscreen":true,"facePresence":true}'::jsonb
$$;
ALTER TABLE contests DISABLE TRIGGER published_assessment_immutable;
UPDATE contests SET proctoring_policy=mandatory_proctoring_policy(proctoring_policy) WHERE status IN ('DRAFT','SCHEDULED','RUNNING');
ALTER TABLE contests ENABLE TRIGGER published_assessment_immutable;
ALTER TABLE contests ALTER COLUMN proctoring_policy SET DEFAULT mandatory_proctoring_policy('{}'::jsonb);
