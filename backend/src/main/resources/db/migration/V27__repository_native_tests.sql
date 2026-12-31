UPDATE repository_variants
SET files_json = files_json || jsonb_build_object(
    'tests/test_repository.py',
    $python$
import json
from pathlib import Path
from fastapi.testclient import TestClient
from app.api import app

def test_public_cases():
    cases = json.loads((Path(__file__).parent / "public_cases.json").read_text())
    with TestClient(app) as client:
        for case in cases:
            response = client.request(case["method"], case["path"], json=case["request"])
            assert response.status_code == 200, case["name"]
            assert response.json() == case["expected"], case["name"]
$python$
)
WHERE framework = 'FASTAPI';

UPDATE repository_variants
SET files_json = files_json || jsonb_build_object(
    'tests/repository.test.js',
    $javascript$
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const mocks = require('node-mocks-http');
const router = require('../src/routes/evaluation');

const cases = JSON.parse(fs.readFileSync('tests/public_cases.json', 'utf8'));
for (const item of cases) {
  test(item.name, () => {
    const request = mocks.createRequest({ method: item.method, url: item.path, body: item.request });
    const response = mocks.createResponse();
    router.handle(request, response, error => { if (error) throw error; });
    assert.equal(response.statusCode, 200);
    assert.deepEqual(response._getJSONData(), item.expected);
  });
}
$javascript$
)
WHERE framework = 'EXPRESS';

UPDATE repository_variants
SET files_json = files_json || jsonb_build_object(
    'src/test/java/RepositoryTests.java',
    $java$
import static org.junit.jupiter.api.Assertions.assertEquals;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class RepositoryTests {
    @Test
    void publicCasesPassThroughSpringMvc() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        JsonNode cases = mapper.readTree(Files.readString(Path.of("/work/tests/public_cases.json")));
        for (JsonNode item : cases) {
            PrintStream previousOut = System.out;
            PrintStream previousErr = System.err;
            var previousIn = System.in;
            var output = new ByteArrayOutputStream();
            try (var capturedOut = new PrintStream(output); var capturedErr = new PrintStream(new ByteArrayOutputStream())) {
                System.setOut(capturedOut);
                System.setErr(capturedErr);
                System.setIn(new ByteArrayInputStream(item.get("request").toString().getBytes(StandardCharsets.UTF_8)));
                Main.main(new String[0]);
            } finally {
                System.setOut(previousOut);
                System.setErr(previousErr);
                System.setIn(previousIn);
            }
            assertEquals(item.get("expected"), mapper.readTree(output.toString(StandardCharsets.UTF_8)), item.path("name").asText());
        }
    }
}
$java$
)
WHERE framework = 'SPRING_BOOT';
