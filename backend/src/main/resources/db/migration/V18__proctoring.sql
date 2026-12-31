ALTER TABLE contest_attempts ADD COLUMN proctoring_consented_at timestamptz;

CREATE TABLE proctoring_sessions (
    id uuid PRIMARY KEY,
    attempt_id uuid NOT NULL REFERENCES contest_attempts(id) ON DELETE CASCADE,
    started_at timestamptz NOT NULL DEFAULT now(),
    expires_at timestamptz NOT NULL,
    closed_at timestamptz,
    last_heartbeat timestamptz NOT NULL DEFAULT now(),
    last_sequence bigint NOT NULL DEFAULT 0 CHECK(last_sequence>=0),
    sequence_gaps integer NOT NULL DEFAULT 0,
    invalid_signatures integer NOT NULL DEFAULT 0
);
CREATE UNIQUE INDEX proctoring_one_open_session ON proctoring_sessions(attempt_id) WHERE closed_at IS NULL;

CREATE TABLE proctoring_events (
    id uuid PRIMARY KEY,
    session_id uuid NOT NULL REFERENCES proctoring_sessions(id) ON DELETE CASCADE,
    sequence bigint NOT NULL CHECK(sequence>0),
    event_type varchar(32) NOT NULL,
    started_at timestamptz NOT NULL,
    ended_at timestamptz NOT NULL,
    duration_ms bigint NOT NULL CHECK(duration_ms>=0),
    confidence numeric(5,4),
    image_quality numeric(5,4),
    reason varchar(160),
    event_hash char(64) NOT NULL,
    received_at timestamptz NOT NULL DEFAULT now(),
    review_status varchar(24) NOT NULL DEFAULT 'PENDING' CHECK(review_status IN ('PENDING','BENIGN','CLARIFICATION','VIOLATION')),
    UNIQUE(session_id,sequence),
    CHECK(ended_at>=started_at)
);
CREATE INDEX proctoring_event_session_time_idx ON proctoring_events(session_id,started_at);

CREATE TABLE proctoring_metrics (
    id uuid PRIMARY KEY,
    session_id uuid NOT NULL REFERENCES proctoring_sessions(id) ON DELETE CASCADE,
    available_ms bigint NOT NULL CHECK(available_ms>=0),
    single_face_ms bigint NOT NULL CHECK(single_face_ms>=0),
    usable_ms bigint NOT NULL CHECK(usable_ms>=0),
    monitored_ms bigint NOT NULL CHECK(monitored_ms>=0),
    unmonitored_ms bigint NOT NULL CHECK(unmonitored_ms>=0),
    face_absence_ms bigint NOT NULL CHECK(face_absence_ms>=0),
    face_absence_count integer NOT NULL CHECK(face_absence_count>=0),
    mismatch_count integer NOT NULL CHECK(mismatch_count>=0),
    multiple_face_count integer NOT NULL CHECK(multiple_face_count>=0),
    score integer CHECK(score BETWEEN 0 AND 100),
    reported_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX proctoring_metrics_session_idx ON proctoring_metrics(session_id,reported_at DESC);

CREATE TABLE proctoring_batches (
    id uuid PRIMARY KEY,
    session_id uuid NOT NULL REFERENCES proctoring_sessions(id) ON DELETE CASCADE,
    payload_hash char(64) NOT NULL,
    acknowledged_sequence bigint NOT NULL,
    score integer CHECK(score BETWEEN 0 AND 100),
    received_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE proctoring_photos (
    id uuid PRIMARY KEY,
    attempt_id uuid NOT NULL REFERENCES contest_attempts(id) ON DELETE CASCADE,
    event_id uuid NOT NULL UNIQUE REFERENCES proctoring_events(id) ON DELETE CASCADE,
    kind varchar(24) NOT NULL CHECK(kind IN ('INITIAL_PHOTO','SCHEDULED_PHOTO','FACE_MISMATCH')),
    storage_key text NOT NULL UNIQUE,
    byte_size integer NOT NULL CHECK(byte_size>0),
    created_at timestamptz NOT NULL DEFAULT now(),
    expires_at timestamptz NOT NULL
);
CREATE UNIQUE INDEX proctoring_single_initial_photo ON proctoring_photos(attempt_id) WHERE kind='INITIAL_PHOTO';
CREATE INDEX proctoring_photo_expiry_idx ON proctoring_photos(expires_at);

CREATE TABLE proctoring_reviews (
    id uuid PRIMARY KEY,
    event_id uuid NOT NULL REFERENCES proctoring_events(id) ON DELETE CASCADE,
    reviewer_id uuid NOT NULL REFERENCES users(id),
    decision varchar(24) NOT NULL CHECK(decision IN ('PENDING','BENIGN','CLARIFICATION','VIOLATION')),
    note varchar(1000) NOT NULL DEFAULT '',
    reviewed_at timestamptz NOT NULL DEFAULT now()
);
