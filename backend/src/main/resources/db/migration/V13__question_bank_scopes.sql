ALTER TABLE problems DROP CONSTRAINT problems_slug_key;
CREATE UNIQUE INDEX problems_platform_slug_idx ON problems(slug) WHERE workspace_id IS NULL;
CREATE UNIQUE INDEX problems_workspace_slug_idx ON problems(workspace_id, slug) WHERE workspace_id IS NOT NULL;

ALTER TABLE problem_revisions ADD CONSTRAINT problem_revision_identity_unique UNIQUE (problem_id, id);
ALTER TABLE problems ADD CONSTRAINT problem_current_revision_owner_fk
    FOREIGN KEY (id, current_revision_id) REFERENCES problem_revisions(problem_id, id);

ALTER TABLE problem_revisions ADD COLUMN question_metadata jsonb NOT NULL DEFAULT '{}'::jsonb;
UPDATE problem_revisions r SET question_metadata = jsonb_build_object(
    'questionType', p.question_type, 'difficulty', p.difficulty, 'category', p.category)
FROM problems p WHERE p.id = r.problem_id;

CREATE FUNCTION reject_workspace_transfer() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.workspace_id IS DISTINCT FROM NEW.workspace_id THEN
        RAISE EXCEPTION 'Resource workspace cannot be changed' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER problem_workspace_immutable BEFORE UPDATE OF workspace_id ON problems
FOR EACH ROW EXECUTE FUNCTION reject_workspace_transfer();
CREATE TRIGGER bundle_workspace_immutable BEFORE UPDATE OF workspace_id ON test_bundles
FOR EACH ROW EXECUTE FUNCTION reject_workspace_transfer();
CREATE TRIGGER contest_workspace_immutable BEFORE UPDATE OF workspace_id ON contests
FOR EACH ROW EXECUTE FUNCTION reject_workspace_transfer();
