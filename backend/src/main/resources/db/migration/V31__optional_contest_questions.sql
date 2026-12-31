ALTER TABLE contest_problems
    ADD COLUMN is_optional boolean NOT NULL DEFAULT false;
