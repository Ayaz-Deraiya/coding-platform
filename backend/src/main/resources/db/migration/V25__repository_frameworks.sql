CREATE TABLE repository_variants (
    revision_id uuid NOT NULL REFERENCES repository_templates(revision_id),
    framework varchar(20) NOT NULL CHECK (framework IN ('FASTAPI','SPRING_BOOT','EXPRESS')),
    entrypoint text NOT NULL,
    files_json jsonb NOT NULL CHECK (jsonb_typeof(files_json)='object'),
    editable_paths jsonb NOT NULL,
    restricted_paths jsonb NOT NULL,
    PRIMARY KEY (revision_id,framework)
);

ALTER TABLE contestant_workspaces ADD COLUMN framework varchar(20) NOT NULL DEFAULT 'PYTHON_STDIN'
    CHECK (framework IN ('PYTHON_STDIN','FASTAPI','SPRING_BOOT','EXPRESS'));
ALTER TABLE contestant_workspaces DROP CONSTRAINT contestant_workspaces_attempt_id_revision_id_key;
ALTER TABLE contestant_workspaces DROP CONSTRAINT contestant_workspaces_practice_user_id_revision_id_key;
ALTER TABLE contestant_workspaces ADD UNIQUE (attempt_id,revision_id,framework);
ALTER TABLE contestant_workspaces ADD UNIQUE (practice_user_id,revision_id,framework);

CREATE VIEW repository_framework_templates AS
SELECT t.revision_id,'PYTHON_STDIN'::varchar AS framework,t.repository_name,t.entrypoint,t.files_json,t.editable_paths,t.restricted_paths,t.public_tests,t.execution_seconds FROM repository_templates t
UNION ALL
SELECT t.revision_id,v.framework,t.repository_name,v.entrypoint,v.files_json,v.editable_paths,v.restricted_paths,t.public_tests,t.execution_seconds FROM repository_templates t
JOIN repository_variants v ON v.revision_id=t.revision_id;
