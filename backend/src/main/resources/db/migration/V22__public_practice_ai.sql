CREATE OR REPLACE FUNCTION verify_ai_workspace_owner() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NOT EXISTS(SELECT 1 FROM contestant_workspaces w LEFT JOIN contest_attempts a ON a.id=w.attempt_id JOIN problem_revisions r ON r.id=w.revision_id JOIN problems p ON p.id=r.problem_id WHERE w.id=NEW.workspace_id AND (a.user_id=NEW.user_id OR (w.practice_user_id=NEW.user_id AND p.workspace_id IS NULL AND p.visibility='PUBLIC' AND p.status='PUBLISHED')))
    THEN RAISE EXCEPTION 'AI request workspace owner mismatch' USING ERRCODE='23514'; END IF;
    RETURN NEW;
END;
$$;
