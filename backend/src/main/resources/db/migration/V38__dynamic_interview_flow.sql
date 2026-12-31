ALTER TABLE interview_turns
    DROP CONSTRAINT interview_turns_turn_type_check,
    DROP CONSTRAINT interview_turns_content_check,
    ADD CONSTRAINT interview_turns_turn_type_check
        CHECK (turn_type IN ('CONVERSATION', 'CODE', 'CODE_RESPONSE', 'CLARIFICATION')),
    ADD CONSTRAINT interview_turns_content_check
        CHECK (length(content) BETWEEN 1 AND 65536);

ALTER TABLE interview_invitations
    ADD COLUMN camera_metrics_ai_consented_at timestamptz;

ALTER TABLE ai_dispatches
    ADD COLUMN task_purpose varchar(40);

CREATE INDEX ai_dispatch_task_window
    ON ai_dispatches(task_purpose,dispatched_at DESC);

ALTER TABLE interview_sessions
    ADD COLUMN question_generation_status varchar(20) NOT NULL DEFAULT 'READY'
        CHECK (question_generation_status IN ('PENDING', 'GENERATING', 'READY', 'FAILED')),
    ADD COLUMN question_generation_task varchar(20) NOT NULL DEFAULT 'QUESTION'
        CHECK (question_generation_task IN ('QUESTION', 'CLARIFICATION')),
    ADD COLUMN question_generation_turn_id uuid REFERENCES interview_turns(id),
    ADD COLUMN question_generation_reply_id uuid REFERENCES interview_turns(id),
    ADD COLUMN question_generation_started_at timestamptz,
    ADD COLUMN question_generation_error varchar(40),
    ADD COLUMN monitoring_assessment_status varchar(20) NOT NULL DEFAULT 'NOT_REQUESTED'
        CHECK (monitoring_assessment_status IN ('NOT_REQUESTED', 'PENDING', 'GENERATING', 'READY', 'FAILED')),
    ADD COLUMN monitoring_assessment_started_at timestamptz,
    ADD COLUMN monitoring_assessment_json jsonb;

UPDATE interview_sessions s
SET question_generation_status='FAILED',
    question_generation_error='QUESTION_GENERATION_UNAVAILABLE',
    question_generation_reply_id=(SELECT id FROM interview_turns
        WHERE session_id=s.id AND speaker='CANDIDATE' ORDER BY created_at DESC,id DESC LIMIT 1)
WHERE s.status='ACTIVE'
  AND EXISTS (
      SELECT 1 FROM interview_turns t
      WHERE t.session_id=s.id AND t.speaker='CANDIDATE'
        AND t.id=(SELECT id FROM interview_turns WHERE session_id=s.id ORDER BY created_at DESC,id DESC LIMIT 1)
  )
  AND NOT EXISTS (
      SELECT 1 FROM interview_turns t
      WHERE t.session_id=s.id AND t.speaker='INTERVIEWER'
        AND t.reply_to_turn_id=(SELECT id FROM interview_turns WHERE session_id=s.id AND speaker='CANDIDATE'
            ORDER BY created_at DESC,id DESC LIMIT 1)
  );
