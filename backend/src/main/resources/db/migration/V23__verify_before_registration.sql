CREATE TABLE registration_challenges (
    email varchar(320) PRIMARY KEY,
    id uuid NOT NULL UNIQUE,
    handle varchar(64) NOT NULL,
    password_hash text NOT NULL,
    code_hash text NOT NULL,
    expires_at timestamptz NOT NULL,
    sent_at timestamptz NOT NULL DEFAULT now(),
    failed_attempts integer NOT NULL DEFAULT 0 CHECK (failed_attempts BETWEEN 0 AND 5)
);

CREATE INDEX registration_challenges_expiry_idx ON registration_challenges(expires_at);
