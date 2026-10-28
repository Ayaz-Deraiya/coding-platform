ALTER TABLE problems
  ADD COLUMN question_type varchar(16) NOT NULL DEFAULT 'CODING',
  ADD COLUMN category varchar(60) NOT NULL DEFAULT 'DSA',
  ADD COLUMN difficulty varchar(10) NOT NULL DEFAULT 'MEDIUM',
  ADD COLUMN visibility varchar(10) NOT NULL DEFAULT 'PUBLIC',
  ADD CONSTRAINT problems_question_type_check CHECK (question_type IN ('CODING','MCQ')),
  ADD CONSTRAINT problems_difficulty_check CHECK (difficulty IN ('EASY','MEDIUM','HARD')),
  ADD CONSTRAINT problems_visibility_check CHECK (visibility IN ('PUBLIC','PRIVATE'));

ALTER TABLE problem_revisions
  ADD COLUMN mcq_options jsonb NOT NULL DEFAULT '[]'::jsonb,
  ADD COLUMN mcq_correct_options jsonb NOT NULL DEFAULT '[]'::jsonb,
  ADD COLUMN mcq_multiple boolean NOT NULL DEFAULT false;
