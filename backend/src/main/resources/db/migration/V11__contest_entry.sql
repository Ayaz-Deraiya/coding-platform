ALTER TABLE registrations ADD COLUMN entered_at timestamptz;
ALTER TABLE registrations ADD COLUMN exited_at timestamptz;
ALTER TABLE registrations ADD CONSTRAINT registration_exit_after_entry CHECK (exited_at IS NULL OR entered_at IS NOT NULL);
