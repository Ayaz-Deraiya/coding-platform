-- V10 deployments used ADMIN and USER. Preserve the incumbent administrator
-- and keep legacy application role names available for compatibility.
INSERT INTO roles(role_key) VALUES ('PARTICIPANT'),('AUTHOR'),('CONTEST_ADMIN'),('PLATFORM_ADMIN') ON CONFLICT DO NOTHING;
DO $$ BEGIN
    IF (SELECT count(DISTINCT user_id) FROM user_roles WHERE role_key IN ('SUPER_ADMIN','ADMIN'))>1 THEN
        RAISE EXCEPTION 'Multiple incumbent administrator accounts require explicit resolution before assigning the sole Super Admin';
    END IF;
END $$;
INSERT INTO user_roles(user_id,role_key)
SELECT user_id,'SUPER_ADMIN' FROM user_roles WHERE role_key='ADMIN'
ON CONFLICT DO NOTHING;
INSERT INTO user_roles(user_id,role_key)
SELECT user_id,legacy.role_key FROM user_roles CROSS JOIN (VALUES ('AUTHOR'),('CONTEST_ADMIN'),('PLATFORM_ADMIN')) AS legacy(role_key)
WHERE user_roles.role_key='SUPER_ADMIN' ON CONFLICT DO NOTHING;
INSERT INTO user_roles(user_id,role_key) SELECT user_id,'PARTICIPANT' FROM user_roles WHERE role_key='USER' ON CONFLICT DO NOTHING;
INSERT INTO user_roles(user_id,role_key) SELECT user_id,'CONTESTANT' FROM user_roles WHERE role_key='USER' ON CONFLICT DO NOTHING;

CREATE FUNCTION verify_private_registration() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF EXISTS(SELECT 1 FROM contests c WHERE c.id=NEW.contest_id AND c.visibility='PRIVATE') AND NOT EXISTS(
        SELECT 1 FROM contest_invitations i WHERE i.contest_id=NEW.contest_id AND i.user_id=NEW.user_id AND i.accepted_at IS NOT NULL
    ) THEN RAISE EXCEPTION 'Private registration requires an accepted invitation' USING ERRCODE='23514'; END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER registration_invitation_check BEFORE INSERT OR UPDATE OF contest_id,user_id,status ON registrations
FOR EACH ROW EXECUTE FUNCTION verify_private_registration();

CREATE FUNCTION verify_workspace_attempt_question() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NOT EXISTS(SELECT 1 FROM contest_attempts a JOIN contest_problems cp ON cp.contest_id=a.contest_id WHERE a.id=NEW.attempt_id AND cp.problem_revision_id=NEW.revision_id)
    THEN RAISE EXCEPTION 'Workspace question is not bound to its attempt' USING ERRCODE='23514'; END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER workspace_attempt_question_check BEFORE INSERT OR UPDATE OF attempt_id,revision_id ON contestant_workspaces
FOR EACH ROW EXECUTE FUNCTION verify_workspace_attempt_question();

CREATE FUNCTION verify_ai_workspace_owner() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NOT EXISTS(SELECT 1 FROM contestant_workspaces w JOIN contest_attempts a ON a.id=w.attempt_id WHERE w.id=NEW.workspace_id AND a.user_id=NEW.user_id)
    THEN RAISE EXCEPTION 'AI request workspace owner mismatch' USING ERRCODE='23514'; END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER ai_workspace_owner_check BEFORE INSERT OR UPDATE OF workspace_id,user_id ON ai_requests
FOR EACH ROW EXECUTE FUNCTION verify_ai_workspace_owner();

CREATE FUNCTION verify_photo_attempt() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NOT EXISTS(SELECT 1 FROM proctoring_events e JOIN proctoring_sessions s ON s.id=e.session_id WHERE e.id=NEW.event_id AND s.attempt_id=NEW.attempt_id AND e.event_type=NEW.kind)
    THEN RAISE EXCEPTION 'Photo evidence event mismatch' USING ERRCODE='23514'; END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER photo_attempt_check BEFORE INSERT OR UPDATE OF attempt_id,event_id,kind ON proctoring_photos
FOR EACH ROW EXECUTE FUNCTION verify_photo_attempt();

CREATE FUNCTION verify_practice_attempt() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.contest_attempt_id IS NOT NULL AND NOT EXISTS(SELECT 1 FROM contest_attempts a JOIN contest_problems cp ON cp.contest_id=a.contest_id WHERE a.id=NEW.contest_attempt_id AND a.user_id=NEW.user_id AND cp.problem_revision_id=NEW.problem_revision_id)
    THEN RAISE EXCEPTION 'Practice run attempt question mismatch' USING ERRCODE='23514'; END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER practice_attempt_check BEFORE INSERT OR UPDATE OF contest_attempt_id,user_id,problem_revision_id ON practice_runs
FOR EACH ROW EXECUTE FUNCTION verify_practice_attempt();

CREATE FUNCTION protect_published_assessment() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.status<>'DRAFT' AND (NEW.starts_at IS DISTINCT FROM OLD.starts_at OR NEW.ends_at IS DISTINCT FROM OLD.ends_at
       OR NEW.format IS DISTINCT FROM OLD.format OR NEW.attempt_duration_seconds IS DISTINCT FROM OLD.attempt_duration_seconds
       OR NEW.max_participants IS DISTINCT FROM OLD.max_participants OR NEW.randomize_questions IS DISTINCT FROM OLD.randomize_questions
       OR NEW.proctoring_policy IS DISTINCT FROM OLD.proctoring_policy OR NEW.visibility IS DISTINCT FROM OLD.visibility)
    THEN RAISE EXCEPTION 'Published assessment configuration is immutable' USING ERRCODE='23514'; END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER published_assessment_immutable BEFORE UPDATE ON contests FOR EACH ROW EXECUTE FUNCTION protect_published_assessment();

CREATE FUNCTION protect_published_bindings() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NOT EXISTS(SELECT 1 FROM contests WHERE id=NEW.contest_id AND status='DRAFT')
    THEN RAISE EXCEPTION 'Published contest question binding is immutable' USING ERRCODE='23514'; END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER published_binding_immutable BEFORE INSERT OR UPDATE ON contest_problems FOR EACH ROW EXECUTE FUNCTION protect_published_bindings();
