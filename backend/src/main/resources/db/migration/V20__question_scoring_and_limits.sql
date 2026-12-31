ALTER TABLE problem_revisions ADD COLUMN topic_tags jsonb NOT NULL DEFAULT '[]'::jsonb;
ALTER TABLE problem_revisions ADD COLUMN explanation text NOT NULL DEFAULT '';
ALTER TABLE problem_revisions ADD COLUMN starter_code jsonb NOT NULL DEFAULT '{}'::jsonb;
ALTER TABLE problem_revisions ADD COLUMN positive_marks integer NOT NULL DEFAULT 100 CHECK(positive_marks BETWEEN 0 AND 100000);
ALTER TABLE problem_revisions ADD COLUMN negative_marks integer NOT NULL DEFAULT 0 CHECK(negative_marks BETWEEN 0 AND 100000);
ALTER TABLE problem_revisions ADD COLUMN partial_scoring boolean NOT NULL DEFAULT false;
ALTER TABLE problem_revisions ADD COLUMN advanced_evaluation boolean NOT NULL DEFAULT false;
ALTER TABLE contest_problems ADD COLUMN negative_points integer NOT NULL DEFAULT 0 CHECK(negative_points BETWEEN 0 AND 100000);
ALTER TABLE contest_problems ADD COLUMN partial_scoring boolean NOT NULL DEFAULT false;
ALTER TABLE contests ADD COLUMN randomize_options boolean NOT NULL DEFAULT false;
ALTER TABLE contest_problems DISABLE TRIGGER published_binding_immutable;
UPDATE contest_problems cp SET partial_scoring=true FROM problem_revisions r JOIN problems p ON p.id=r.problem_id
WHERE cp.problem_revision_id=r.id AND p.question_type='REPOSITORY';
ALTER TABLE contest_problems ENABLE TRIGGER published_binding_immutable;

CREATE OR REPLACE FUNCTION protect_published_assessment() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.status<>'DRAFT' AND (NEW.starts_at IS DISTINCT FROM OLD.starts_at OR NEW.ends_at IS DISTINCT FROM OLD.ends_at
       OR NEW.format IS DISTINCT FROM OLD.format OR NEW.attempt_duration_seconds IS DISTINCT FROM OLD.attempt_duration_seconds
       OR NEW.max_participants IS DISTINCT FROM OLD.max_participants OR NEW.randomize_questions IS DISTINCT FROM OLD.randomize_questions
       OR NEW.randomize_options IS DISTINCT FROM OLD.randomize_options OR NEW.title IS DISTINCT FROM OLD.title
       OR NEW.description IS DISTINCT FROM OLD.description OR NEW.instructions IS DISTINCT FROM OLD.instructions
       OR NEW.scoring_policy_json IS DISTINCT FROM OLD.scoring_policy_json OR NEW.proctoring_policy IS DISTINCT FROM OLD.proctoring_policy OR NEW.visibility IS DISTINCT FROM OLD.visibility)
    THEN RAISE EXCEPTION 'Published assessment configuration is immutable' USING ERRCODE='23514'; END IF;
    RETURN NEW;
END;
$$;
