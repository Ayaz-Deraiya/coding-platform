UPDATE ai_settings SET requests_per_minute=3 WHERE singleton;
CREATE INDEX ai_request_user_recent_idx ON ai_requests(user_id,created_at DESC);
