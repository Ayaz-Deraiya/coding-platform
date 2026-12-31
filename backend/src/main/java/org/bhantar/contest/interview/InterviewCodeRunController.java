package org.bhantar.contest.interview;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bhantar.contest.submissions.WorkerController;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1")
public class InterviewCodeRunController {
    private final DynamicInterviewService interviews;
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final byte[] workerToken;

    public InterviewCodeRunController(DynamicInterviewService interviews, JdbcTemplate db, ObjectMapper json,
            @Value("${app.worker-token}") String workerToken) {
        this.interviews = interviews;
        this.db = db;
        this.json = json;
        this.workerToken = workerToken.getBytes(StandardCharsets.UTF_8);
    }

    public record CodeRun(@NotNull UUID turnId, @NotBlank @Size(max = 65536) String sourceCode) {}
    public record RunResult(UUID leaseToken, String verdict, String sourceSha256,
            String testManifestSha256, String actualOutput, String errorOutput) {}

    @PostMapping("/interviews/invitations/code-runs")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Map<String, Object> create(
            @RequestHeader("X-Interview-Token") @Pattern(regexp = "[A-Za-z0-9_-]{43}") String token,
            @Valid @RequestBody CodeRun request) {
        return interviews.createCodeRun(token, request.turnId(), request.sourceCode());
    }

    @GetMapping("/interviews/invitations/code-runs/{id}")
    public Map<String, Object> detail(
            @RequestHeader("X-Interview-Token") @Pattern(regexp = "[A-Za-z0-9_-]{43}") String token,
            @PathVariable UUID id) {
        return interviews.codeRun(token, id);
    }

    @PostMapping("/internal/interview-code-runs/claim")
    @Transactional
    public ResponseEntity<WorkerController.Job> claim(@RequestHeader("X-Worker-Token") String supplied,
            @RequestHeader("X-Worker-Id") String workerId) throws Exception {
        authenticate(supplied);
        if (workerId.isBlank() || workerId.length() > 100) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid worker ID");
        }
        db.update("""
            UPDATE interview_code_runs SET state='FINISHED',verdict='INFRA_FAILURE',finished_at=now(),
                error_output='Worker lease expired after the maximum attempts'
            WHERE state='LEASED' AND lease_until<now() AND attempts>=3
            """);
        UUID lease = UUID.randomUUID();
        List<Map<String, Object>> rows = db.queryForList("""
            WITH next AS (
                SELECT id FROM interview_code_runs
                WHERE state='QUEUED' OR (state='LEASED' AND lease_until<now() AND attempts<3)
                ORDER BY created_at FOR UPDATE SKIP LOCKED LIMIT 1
            )
            UPDATE interview_code_runs r
            SET state='LEASED',lease_owner=?,lease_token=?,lease_until=now()+interval '120 seconds',
                attempts=r.attempts+1
            FROM next WHERE r.id=next.id
            RETURNING r.id,r.language_profile,r.source_code,r.source_sha256,
                r.test_manifest_sha256,r.attempts,
                (SELECT c.tests_json::text FROM interview_code_challenges c WHERE c.turn_id=r.turn_id) AS tests_json
            """, workerId, lease);
        if (rows.isEmpty()) return ResponseEntity.noContent().build();
        Map<String, Object> row = rows.getFirst();
        JsonNode tests = json.readTree((String) row.get("tests_json"));
        List<WorkerController.TestCase> cases = new ArrayList<>();
        for (int index = 0; index < tests.size(); index++) {
            JsonNode test = tests.get(index);
            cases.add(new WorkerController.TestCase("case-" + (index + 1),
                test.path("input").asText(), test.path("expected").asText()));
        }
        UUID id = (UUID) row.get("id");
        return ResponseEntity.ok(new WorkerController.Job(id, id,
            ((Number) row.get("attempts")).intValue(), lease, (String) row.get("language_profile"),
            "EXACT", (String) row.get("source_code"), (String) row.get("source_sha256"),
            (String) row.get("test_manifest_sha256"), cases,
            new WorkerController.Evaluation(5000, 512, false)));
    }

    @PostMapping("/internal/interview-code-runs/{id}/heartbeat")
    @ResponseStatus(HttpStatus.OK)
    public void heartbeat(@PathVariable UUID id, @RequestHeader("X-Worker-Token") String supplied,
            @RequestHeader("X-Lease-Token") UUID lease) {
        authenticate(supplied);
        int changed = db.update("""
            UPDATE interview_code_runs SET lease_until=now()+interval '120 seconds'
            WHERE id=? AND state='LEASED' AND lease_token=? AND lease_until>now()
            """, id, lease);
        if (changed == 0) throw new ResponseStatusException(HttpStatus.CONFLICT, "Stale run lease");
    }

    @PostMapping("/internal/interview-code-runs/{id}/result")
    public Map<String, String> result(@PathVariable UUID id,
            @RequestHeader("X-Worker-Token") String supplied, @RequestBody RunResult result) {
        authenticate(supplied);
        if (!List.of("EXECUTED", "ACCEPTED", "WRONG_ANSWER", "COMPILATION_ERROR", "RUNTIME_ERROR",
                "TIME_LIMIT_EXCEEDED", "MEMORY_LIMIT_EXCEEDED", "OUTPUT_LIMIT_EXCEEDED", "INFRA_FAILURE")
                .contains(result.verdict())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid verdict");
        }
        String output = result.actualOutput() == null ? "" : result.actualOutput();
        String error = result.errorOutput() == null ? "" : result.errorOutput();
        if (output.length() > 1048576 || error.length() > 65536) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Run output too large");
        }
        int changed = db.update("""
            UPDATE interview_code_runs
            SET state='FINISHED',verdict=?,actual_output=?,error_output=?,finished_at=now(),lease_until=NULL
            WHERE id=? AND state='LEASED' AND lease_token=? AND lease_until>now()
              AND source_sha256=? AND test_manifest_sha256=?
            """, result.verdict(), output, error, id, result.leaseToken(),
            result.sourceSha256(), result.testManifestSha256());
        if (changed == 0) {
            Integer duplicate = db.queryForObject("""
                SELECT count(*) FROM interview_code_runs WHERE id=? AND state='FINISHED' AND lease_token=?
                """, Integer.class, id, result.leaseToken());
            if (duplicate != null && duplicate > 0) return Map.of("status", "FINISHED");
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Stale or invalid run result");
        }
        return Map.of("status", "FINISHED");
    }

    private void authenticate(String supplied) {
        if (!MessageDigest.isEqual(workerToken, supplied.getBytes(StandardCharsets.UTF_8))) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
    }
}
