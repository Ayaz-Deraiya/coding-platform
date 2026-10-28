CREATE TABLE users (
  id uuid PRIMARY KEY, handle varchar(64) NOT NULL UNIQUE, email varchar(320) NOT NULL UNIQUE,
  password_hash text NOT NULL, status varchar(20) NOT NULL DEFAULT 'ACTIVE', created_at timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT users_status_check CHECK (status IN ('ACTIVE','DISABLED'))
);
CREATE TABLE roles (role_key varchar(32) PRIMARY KEY);
INSERT INTO roles(role_key) VALUES ('PARTICIPANT'),('AUTHOR'),('CONTEST_ADMIN'),('PLATFORM_ADMIN');
CREATE TABLE user_roles (user_id uuid NOT NULL REFERENCES users(id), role_key varchar(32) NOT NULL REFERENCES roles(role_key), PRIMARY KEY(user_id,role_key));
CREATE TABLE test_bundles (
  id uuid PRIMARY KEY, storage_key text NOT NULL UNIQUE, manifest_sha256 char(64) NOT NULL,
  byte_size bigint NOT NULL CHECK (byte_size > 0), created_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE problems (
  id uuid PRIMARY KEY, owner_id uuid NOT NULL REFERENCES users(id), slug varchar(160) NOT NULL UNIQUE,
  status varchar(20) NOT NULL DEFAULT 'DRAFT', current_revision_id uuid,
  CONSTRAINT problems_status_check CHECK (status IN ('DRAFT','PUBLISHED','DISABLED'))
);
CREATE TABLE problem_revisions (
  id uuid PRIMARY KEY, problem_id uuid NOT NULL REFERENCES problems(id), revision_no integer NOT NULL CHECK (revision_no > 0),
  statement_md text NOT NULL, limits_json jsonb NOT NULL, checker_type varchar(20) NOT NULL,
  bundle_id uuid REFERENCES test_bundles(id), immutable_hash char(64) NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now(), UNIQUE(problem_id,revision_no),
  CONSTRAINT checker_type_check CHECK (checker_type IN ('EXACT','TOKENS','FLOAT'))
);
ALTER TABLE problems ADD CONSTRAINT current_revision_fk FOREIGN KEY (current_revision_id) REFERENCES problem_revisions(id);
CREATE TABLE contests (
  id uuid PRIMARY KEY, slug varchar(160) NOT NULL UNIQUE, status varchar(20) NOT NULL DEFAULT 'DRAFT',
  starts_at timestamptz NOT NULL, ends_at timestamptz NOT NULL, format varchar(20) NOT NULL,
  scoring_policy_json jsonb NOT NULL, freeze_at timestamptz, created_by uuid NOT NULL REFERENCES users(id),
  version bigint NOT NULL DEFAULT 0, CHECK (ends_at > starts_at),
  CHECK (status IN ('DRAFT','SCHEDULED','RUNNING','ENDED','ARCHIVED','CANCELLED')),
  CHECK (format IN ('ICPC','POINTS','MCQ'))
);
CREATE TABLE contest_problems (
  contest_id uuid NOT NULL REFERENCES contests(id), position integer NOT NULL CHECK (position > 0),
  problem_revision_id uuid NOT NULL REFERENCES problem_revisions(id), points integer NOT NULL DEFAULT 0,
  PRIMARY KEY(contest_id,position), UNIQUE(contest_id,problem_revision_id)
);
CREATE TABLE registrations (
  contest_id uuid NOT NULL REFERENCES contests(id), user_id uuid NOT NULL REFERENCES users(id),
  status varchar(20) NOT NULL DEFAULT 'ACTIVE', registered_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY(contest_id,user_id)
);
CREATE TABLE submissions (
  id uuid PRIMARY KEY, user_id uuid NOT NULL REFERENCES users(id), contest_id uuid REFERENCES contests(id),
  problem_revision_id uuid NOT NULL REFERENCES problem_revisions(id), language_profile varchar(40) NOT NULL,
  source_key text NOT NULL, source_sha256 char(64) NOT NULL, submitted_at timestamptz NOT NULL DEFAULT now(),
  state varchar(32) NOT NULL DEFAULT 'QUEUED', current_attempt_no integer NOT NULL DEFAULT 1,
  verdict varchar(40), idempotency_key uuid NOT NULL, request_sha256 char(64) NOT NULL,
  UNIQUE(user_id,idempotency_key)
);
CREATE INDEX submissions_contest_time_idx ON submissions(contest_id,submitted_at);
CREATE INDEX submissions_user_time_idx ON submissions(user_id,submitted_at DESC);
CREATE TABLE judge_jobs (
  id uuid PRIMARY KEY, submission_id uuid NOT NULL REFERENCES submissions(id), attempt_no integer NOT NULL,
  priority integer NOT NULL DEFAULT 0, status varchar(32) NOT NULL DEFAULT 'QUEUED', lease_owner text,
  lease_token uuid, lease_until timestamptz, attempts integer NOT NULL DEFAULT 0,
  created_at timestamptz NOT NULL DEFAULT now(), UNIQUE(submission_id,attempt_no)
);
CREATE INDEX judge_jobs_dispatch_idx ON judge_jobs(status,priority DESC,created_at);
CREATE TABLE judge_attempts (
  submission_id uuid NOT NULL REFERENCES submissions(id), attempt_no integer NOT NULL,
  worker_version text NOT NULL, verdict varchar(40) NOT NULL, compile_ms bigint, cpu_ms bigint,
  wall_ms bigint, peak_memory_kb bigint, result_json jsonb NOT NULL, completed_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY(submission_id,attempt_no)
);
CREATE TABLE standings (
  contest_id uuid NOT NULL REFERENCES contests(id), user_id uuid NOT NULL REFERENCES users(id),
  solved integer NOT NULL DEFAULT 0, points integer NOT NULL DEFAULT 0, penalty integer NOT NULL DEFAULT 0,
  last_accepted_at timestamptz, computed_version bigint NOT NULL DEFAULT 0, PRIMARY KEY(contest_id,user_id)
);
CREATE TABLE audit_events (
  id uuid PRIMARY KEY, actor_id uuid REFERENCES users(id), action text NOT NULL, target_type text NOT NULL,
  target_id uuid NOT NULL, metadata_json jsonb NOT NULL, occurred_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE outbox_events (
  id uuid PRIMARY KEY, aggregate_id uuid NOT NULL, event_type text NOT NULL, payload_json jsonb NOT NULL,
  published_at timestamptz, created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX outbox_unpublished_idx ON outbox_events(created_at) WHERE published_at IS NULL;
