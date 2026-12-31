ALTER TABLE problems DROP CONSTRAINT problems_question_type_check;
ALTER TABLE problems ADD CONSTRAINT problems_question_type_check CHECK (question_type IN ('CODING','MCQ','REPOSITORY'));

CREATE TABLE repository_templates (
    revision_id uuid PRIMARY KEY REFERENCES problem_revisions(id),
    repository_name varchar(160) NOT NULL,
    environment_profile varchar(30) NOT NULL CHECK (environment_profile='PYTHON_STDIN'),
    entrypoint text NOT NULL,
    files_json jsonb NOT NULL CHECK (jsonb_typeof(files_json)='object'),
    editable_paths jsonb NOT NULL CHECK (jsonb_typeof(editable_paths)='array'),
    restricted_paths jsonb NOT NULL CHECK (jsonb_typeof(restricted_paths)='array'),
    public_tests jsonb NOT NULL CHECK (jsonb_typeof(public_tests)='array'),
    execution_seconds integer NOT NULL CHECK (execution_seconds BETWEEN 1 AND 15),
    ai_enabled boolean NOT NULL DEFAULT false,
    ai_request_allowance integer NOT NULL DEFAULT 0 CHECK (ai_request_allowance BETWEEN 0 AND 100),
    created_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE contestant_workspaces (
    id uuid PRIMARY KEY,
    attempt_id uuid NOT NULL REFERENCES contest_attempts(id),
    revision_id uuid NOT NULL REFERENCES repository_templates(revision_id),
    version bigint NOT NULL DEFAULT 0,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE(attempt_id,revision_id)
);
CREATE INDEX contestant_workspaces_attempt_idx ON contestant_workspaces(attempt_id);
CREATE TABLE contestant_workspace_files (
    workspace_id uuid NOT NULL REFERENCES contestant_workspaces(id) ON DELETE CASCADE,
    path text NOT NULL,
    content text NOT NULL,
    PRIMARY KEY(workspace_id,path)
);
CREATE TABLE repository_changes (
    workspace_id uuid NOT NULL REFERENCES contestant_workspaces(id) ON DELETE CASCADE,
    version bigint NOT NULL,
    path text NOT NULL,
    operation varchar(12) NOT NULL CHECK (operation IN ('WRITE','RESET')),
    changed_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY(workspace_id,version)
);
