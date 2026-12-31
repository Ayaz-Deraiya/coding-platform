ALTER TABLE contests DROP CONSTRAINT contests_slug_key;
CREATE UNIQUE INDEX contests_platform_slug_idx ON contests(slug) WHERE workspace_id IS NULL;
CREATE UNIQUE INDEX contests_workspace_slug_idx ON contests(workspace_id,slug) WHERE workspace_id IS NOT NULL;
