ALTER TABLE interview_sessions
    ADD COLUMN preferred_language_profile varchar(40)
        CHECK (preferred_language_profile IS NULL OR preferred_language_profile IN
            ('c17-gcc', 'cpp20-gcc', 'java21', 'python3')),
    ADD COLUMN question_generation_attempts smallint NOT NULL DEFAULT 0
        CHECK (question_generation_attempts BETWEEN 0 AND 3),
    ADD COLUMN question_generation_retry_at timestamptz DEFAULT now(),
    ADD COLUMN context_summary text NOT NULL DEFAULT '',
    ADD COLUMN context_summary_through_turn_id uuid REFERENCES interview_turns(id),
    ADD COLUMN context_summary_status varchar(20) NOT NULL DEFAULT 'IDLE'
        CHECK (context_summary_status IN ('IDLE', 'PENDING', 'GENERATING', 'READY', 'FAILED')),
    ADD COLUMN context_summary_started_at timestamptz,
    ADD COLUMN context_summary_attempts smallint NOT NULL DEFAULT 0
        CHECK (context_summary_attempts BETWEEN 0 AND 3),
    ADD COLUMN context_summary_retry_at timestamptz DEFAULT now();

CREATE INDEX interview_question_generation_recovery
    ON interview_sessions(question_generation_retry_at)
    WHERE status='ACTIVE' AND question_generation_status='PENDING';

CREATE INDEX interview_context_summary_recovery
    ON interview_sessions(context_summary_retry_at)
    WHERE status='ACTIVE' AND context_summary_status='PENDING';
