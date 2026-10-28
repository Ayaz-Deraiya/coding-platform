CREATE TABLE practice_runs (
  id uuid PRIMARY KEY,
  user_id uuid NOT NULL REFERENCES users(id),
  problem_revision_id uuid NOT NULL REFERENCES problem_revisions(id),
  language_profile varchar(40) NOT NULL,
  source_code text NOT NULL,
  source_sha256 char(64) NOT NULL,
  input_text text NOT NULL,
  expected_text text,
  test_sha256 char(64) NOT NULL,
  state varchar(20) NOT NULL DEFAULT 'QUEUED',
  verdict varchar(40),
  actual_output text,
  error_output text,
  lease_owner text,
  lease_token uuid,
  lease_until timestamptz,
  attempts integer NOT NULL DEFAULT 0,
  created_at timestamptz NOT NULL DEFAULT now(),
  finished_at timestamptz,
  CHECK (state IN ('QUEUED','LEASED','FINISHED'))
);
CREATE INDEX practice_runs_dispatch_idx ON practice_runs(state,created_at);
CREATE INDEX practice_runs_user_idx ON practice_runs(user_id,created_at DESC);
