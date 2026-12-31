INSERT INTO roles(role_key) VALUES ('SUPER_ADMIN'), ('PERSONAL_CONTEST_MAKER'), ('CONTESTANT')
ON CONFLICT DO NOTHING;

-- There must be a single explicitly designated administrator. Preserve the
-- incumbent platform administrator when upgrading a single-admin deployment.
INSERT INTO user_roles(user_id, role_key)
SELECT user_id, 'SUPER_ADMIN' FROM user_roles WHERE role_key = 'PLATFORM_ADMIN'
ON CONFLICT DO NOTHING;
CREATE UNIQUE INDEX user_roles_single_super_admin ON user_roles(role_key) WHERE role_key = 'SUPER_ADMIN';

INSERT INTO user_roles(user_id, role_key)
SELECT user_id, 'CONTESTANT' FROM user_roles WHERE role_key = 'PARTICIPANT'
ON CONFLICT DO NOTHING;

CREATE TABLE contest_maker_workspaces (
    id uuid PRIMARY KEY,
    owner_id uuid NOT NULL UNIQUE REFERENCES users(id),
    created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (id, owner_id)
);

CREATE TABLE workspace_memberships (
    workspace_id uuid NOT NULL REFERENCES contest_maker_workspaces(id),
    user_id uuid NOT NULL REFERENCES users(id),
    membership_role varchar(20) NOT NULL CHECK (membership_role = 'OWNER'),
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (workspace_id, user_id),
    FOREIGN KEY (workspace_id, user_id) REFERENCES contest_maker_workspaces(id, owner_id)
);

ALTER TABLE problems ADD COLUMN workspace_id uuid REFERENCES contest_maker_workspaces(id);
ALTER TABLE problems ADD CONSTRAINT tenant_problem_private CHECK (workspace_id IS NULL OR visibility = 'PRIVATE');
ALTER TABLE problems ADD CONSTRAINT tenant_problem_owner FOREIGN KEY (workspace_id, owner_id)
    REFERENCES contest_maker_workspaces(id, owner_id);
CREATE INDEX problems_workspace_idx ON problems(workspace_id, catalog_order);

ALTER TABLE test_bundles ADD COLUMN workspace_id uuid REFERENCES contest_maker_workspaces(id);
CREATE INDEX bundles_workspace_idx ON test_bundles(workspace_id);

ALTER TABLE contests ADD COLUMN workspace_id uuid REFERENCES contest_maker_workspaces(id);
ALTER TABLE contests ADD COLUMN visibility varchar(10) NOT NULL DEFAULT 'PUBLIC' CHECK (visibility IN ('PUBLIC','PRIVATE'));
ALTER TABLE contests ADD CONSTRAINT tenant_contest_private CHECK (workspace_id IS NULL OR visibility = 'PRIVATE');
ALTER TABLE contests ADD CONSTRAINT tenant_contest_owner FOREIGN KEY (workspace_id, created_by)
    REFERENCES contest_maker_workspaces(id, owner_id);
CREATE INDEX contests_workspace_idx ON contests(workspace_id, starts_at DESC);

-- Retain assessment ownership even if a contest is archived or detached.
ALTER TABLE submissions ADD COLUMN workspace_id uuid REFERENCES contest_maker_workspaces(id);
CREATE INDEX submissions_workspace_idx ON submissions(workspace_id, user_id, submitted_at DESC);

CREATE TABLE platform_settings (
    singleton boolean PRIMARY KEY DEFAULT true CHECK (singleton),
    active_contestant_limit integer NOT NULL DEFAULT 20 CHECK (active_contestant_limit BETWEEN 1 AND 100000),
    updated_at timestamptz NOT NULL DEFAULT now()
);
INSERT INTO platform_settings(singleton) VALUES (true);

CREATE INDEX audit_events_occurred_idx ON audit_events(occurred_at DESC, id);

CREATE FUNCTION verify_revision_bundle_workspace() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.bundle_id IS NOT NULL AND NOT EXISTS (
        SELECT 1 FROM problems p JOIN test_bundles b ON b.id = NEW.bundle_id
        WHERE p.id = NEW.problem_id AND p.workspace_id IS NOT DISTINCT FROM b.workspace_id
    ) THEN
        RAISE EXCEPTION 'Test bundle workspace mismatch' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER verify_revision_bundle_workspace BEFORE INSERT OR UPDATE OF problem_id, bundle_id
ON problem_revisions FOR EACH ROW EXECUTE FUNCTION verify_revision_bundle_workspace();

CREATE FUNCTION verify_contest_problem_workspace() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM contests c JOIN problem_revisions r ON r.id = NEW.problem_revision_id
        JOIN problems p ON p.id = r.problem_id
        WHERE c.id = NEW.contest_id AND (
            (p.workspace_id IS NULL AND p.visibility = 'PUBLIC') OR
            (c.workspace_id IS NOT NULL AND p.workspace_id = c.workspace_id)
        )
    ) THEN
        RAISE EXCEPTION 'Contest question workspace mismatch' USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER verify_contest_problem_workspace BEFORE INSERT OR UPDATE OF contest_id, problem_revision_id
ON contest_problems FOR EACH ROW EXECUTE FUNCTION verify_contest_problem_workspace();
