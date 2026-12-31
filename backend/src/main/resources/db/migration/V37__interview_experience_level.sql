ALTER TABLE interview_invitations
    ADD COLUMN experience_level varchar(20) NOT NULL DEFAULT 'MID'
        CHECK (experience_level IN ('FRESHER', 'JUNIOR', 'MID', 'SENIOR', 'LEAD'));
