UPDATE repository_variants
SET files_json = jsonb_set(
    files_json,
    '{tests/test_repository.py}',
    to_jsonb($python$
import json
from pathlib import Path
from app.services.service import solve

def test_public_cases():
    cases = json.loads((Path(__file__).parent / "public_cases.json").read_text())
    for case in cases:
        assert solve(case["request"]) == case["expected"], case["name"]
$python$::text)
)
WHERE framework = 'FASTAPI';
