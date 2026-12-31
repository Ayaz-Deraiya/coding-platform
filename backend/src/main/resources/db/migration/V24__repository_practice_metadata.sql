ALTER TABLE repository_templates ADD COLUMN seeded_bug_count integer CHECK (seeded_bug_count BETWEEN 5 AND 10);
ALTER TABLE repository_templates ADD COLUMN estimated_minutes integer NOT NULL DEFAULT 45 CHECK (estimated_minutes BETWEEN 5 AND 180);
