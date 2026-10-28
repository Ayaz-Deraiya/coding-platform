CREATE TABLE mcq_contest_answers (
  contest_id uuid NOT NULL REFERENCES contests(id),
  user_id uuid NOT NULL REFERENCES users(id),
  problem_revision_id uuid NOT NULL REFERENCES problem_revisions(id),
  is_correct boolean NOT NULL DEFAULT false,
  selected_options jsonb NOT NULL,
  submitted_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (contest_id,user_id,problem_revision_id)
);
