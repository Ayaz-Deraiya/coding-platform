ALTER TABLE interview_invitations
    ADD COLUMN monitoring_consented_at timestamptz;

CREATE TABLE interview_monitoring_events (
    id uuid PRIMARY KEY,
    invitation_id uuid NOT NULL REFERENCES interview_invitations(id) ON DELETE CASCADE,
    session_id uuid NOT NULL REFERENCES interview_sessions(id) ON DELETE CASCADE,
    event_type varchar(40) NOT NULL CHECK (event_type IN (
        'TAB_HIDDEN',
        'FULLSCREEN_EXIT',
        'CAMERA_INTERRUPTED',
        'MICROPHONE_INTERRUPTED',
        'LOW_LIGHT',
        'FACE_ABSENCE',
        'MULTIPLE_FACES',
        'POSSIBLE_HEAD_TURN',
        'SPEECH_RECOGNITION_INTERRUPTED'
    )),
    started_at timestamptz NOT NULL,
    ended_at timestamptz NOT NULL,
    confidence numeric(4,3) CHECK (confidence BETWEEN 0 AND 1),
    image_quality numeric(4,3) CHECK (image_quality BETWEEN 0 AND 1),
    created_at timestamptz NOT NULL DEFAULT now(),
    expires_at timestamptz NOT NULL DEFAULT now() + interval '30 days',
    CHECK (ended_at >= started_at)
);

CREATE INDEX interview_monitoring_events_session_recent
    ON interview_monitoring_events(session_id, started_at DESC);
CREATE INDEX interview_monitoring_events_expiry
    ON interview_monitoring_events(expires_at);
