ALTER TABLE contests DROP CONSTRAINT contests_format_check;
ALTER TABLE contests ADD CONSTRAINT contests_format_check
  CHECK (format IN ('ICPC','POINTS','MCQ','MIXED'));
