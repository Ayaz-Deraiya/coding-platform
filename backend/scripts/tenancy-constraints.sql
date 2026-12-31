\set ON_ERROR_STOP on
BEGIN;

DO $$
DECLARE
    a uuid := gen_random_uuid();
    b uuid := gen_random_uuid();
    wa uuid := gen_random_uuid();
    wb uuid := gen_random_uuid();
    question uuid := gen_random_uuid();
    bundle uuid := gen_random_uuid();
    revision uuid := gen_random_uuid();
    contest uuid := gen_random_uuid();
BEGIN
    INSERT INTO users(id,handle,email,password_hash) VALUES
        (a,'tenant_sql_a','tenant_sql_a@example.invalid','test-only'),
        (b,'tenant_sql_b','tenant_sql_b@example.invalid','test-only');
    INSERT INTO contest_maker_workspaces(id,owner_id) VALUES (wa,a),(wb,b);

    BEGIN
        INSERT INTO workspace_memberships(workspace_id,user_id,membership_role) VALUES (wa,b,'OWNER');
        RAISE EXCEPTION 'Cross-workspace membership was accepted';
    EXCEPTION WHEN foreign_key_violation THEN NULL;
    END;
    BEGIN
        INSERT INTO problems(id,owner_id,slug,workspace_id,visibility) VALUES (question,b,'test-other-owner',wa,'PRIVATE');
        RAISE EXCEPTION 'Cross-workspace problem owner was accepted';
    EXCEPTION WHEN foreign_key_violation THEN NULL;
    END;
    BEGIN
        INSERT INTO problems(id,owner_id,slug,workspace_id,visibility) VALUES (question,a,'test-public-tenant',wa,'PUBLIC');
        RAISE EXCEPTION 'A tenant problem was made public';
    EXCEPTION WHEN check_violation THEN NULL;
    END;
    INSERT INTO problems(id,owner_id,slug,workspace_id,visibility) VALUES (question,a,'test-private-tenant',wa,'PRIVATE');
    INSERT INTO test_bundles(id,storage_key,manifest_sha256,byte_size,workspace_id) VALUES (bundle,'test-only',repeat('a',64),1,wb);
    BEGIN
        INSERT INTO problem_revisions(id,problem_id,revision_no,statement_md,limits_json,checker_type,bundle_id,immutable_hash)
        VALUES (revision,question,1,'test','{}','EXACT',bundle,repeat('a',64));
        RAISE EXCEPTION 'Cross-workspace test bundle was accepted';
    EXCEPTION WHEN check_violation THEN NULL;
    END;
    INSERT INTO problem_revisions(id,problem_id,revision_no,statement_md,limits_json,checker_type,immutable_hash)
    VALUES (revision,question,1,'test','{}','EXACT',repeat('a',64));
    INSERT INTO contests(id,slug,starts_at,ends_at,format,scoring_policy_json,created_by,workspace_id,visibility)
    VALUES (contest,'test-tenant-contest',now(),now()+interval '1 hour','ICPC','{}',b,wb,'PRIVATE');
    BEGIN
        INSERT INTO contest_problems(contest_id,position,problem_revision_id,points) VALUES (contest,1,revision,100);
        RAISE EXCEPTION 'Cross-workspace question binding was accepted';
    EXCEPTION WHEN check_violation THEN NULL;
    END;
END;
$$;

ROLLBACK;
\echo 'PASS database workspace ownership, private visibility, test bundle isolation and contest binding isolation'
