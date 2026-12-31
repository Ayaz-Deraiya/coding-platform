-- Durable stage names are safe to expose to the authenticated candidate.
ALTER TABLE interview_sessions ADD COLUMN question_generation_phase varchar(24)
    CHECK (question_generation_phase IN ('INTERVIEWER','AUTHOR','REVIEWER','CLARIFICATION'));

-- A 429 on a background or review key must not pause the entire provider.
ALTER TABLE ai_dispatches ADD COLUMN interview_backoff_until timestamptz;
CREATE INDEX ai_dispatches_interview_backoff ON ai_dispatches(task_purpose,interview_backoff_until)
    WHERE interview_backoff_until IS NOT NULL;
