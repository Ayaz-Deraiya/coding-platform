WITH next_revision AS (
  INSERT INTO problem_revisions(id, problem_id, revision_no, statement_md, limits_json, checker_type, bundle_id, immutable_hash)
  SELECT gen_random_uuid(), p.id, old.revision_no + 1,
    $statement$## Problem
Given an integer `n`, print its square.

## Input
One integer `n`.

## Output
Print `n × n` on one line.

## Examples
### Example 1
Input: `5`
Output: `25`

### Example 2
Input: `-3`
Output: `9`

## Constraints
`-10,000 ≤ n ≤ 10,000`$statement$,
    old.limits_json, old.checker_type, old.bundle_id,
    encode(sha256(convert_to($statement$## Problem
Given an integer `n`, print its square.

## Input
One integer `n`.

## Output
Print `n × n` on one line.

## Examples
### Example 1
Input: `5`
Output: `25`

### Example 2
Input: `-3`
Output: `9`

## Constraints
`-10,000 ≤ n ≤ 10,000`$statement$, 'UTF8')), 'hex')
  FROM problems p JOIN problem_revisions old ON old.id = p.current_revision_id
  WHERE p.slug = 'first-squares' AND p.status = 'PUBLISHED'
  RETURNING id, problem_id
)
UPDATE problems p SET current_revision_id = nr.id FROM next_revision nr WHERE p.id = nr.problem_id;
