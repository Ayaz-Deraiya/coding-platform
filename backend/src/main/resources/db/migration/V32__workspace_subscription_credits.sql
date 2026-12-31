ALTER TABLE workspace_subscriptions
    ADD COLUMN additional_candidate_attempts integer NOT NULL DEFAULT 0
        CHECK (additional_candidate_attempts >= 0),
    ADD COLUMN additional_ai_requests bigint NOT NULL DEFAULT 0
        CHECK (additional_ai_requests >= 0);
