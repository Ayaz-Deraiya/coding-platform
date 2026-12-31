UPDATE repository_variants
SET files_json = jsonb_set(
    files_json,
    '{tests/repository.test.js}',
    to_jsonb($javascript$
const assert = require('node:assert/strict');
const fs = require('node:fs');
const mocks = require('node-mocks-http');
const router = require('../src/routes/evaluation');

const cases = JSON.parse(fs.readFileSync('tests/public_cases.json', 'utf8'));
for (const item of cases) {
    const request = mocks.createRequest({ method: item.method, url: item.path, body: item.request });
    const response = mocks.createResponse();
    router.handle(request, response, error => { if (error) throw error; });
    assert.equal(response.statusCode, 200, item.name);
    assert.deepEqual(response._getJSONData(), item.expected, item.name);
}
console.log('Build checks passed (' + cases.length + ')');
$javascript$::text)
)
WHERE framework = 'EXPRESS';
