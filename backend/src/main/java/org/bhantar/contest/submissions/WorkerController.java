package org.bhantar.contest.submissions;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/internal/jobs")
public class WorkerController {
    private final JdbcTemplate db;
    private final Path root;
    private final byte[] token;
    private final ObjectMapper json;
    public WorkerController(JdbcTemplate db, ObjectMapper json, @Value("${app.artifact-root}") String root,
                            @Value("${app.worker-token}") String token) {
        this.db = db; this.json = json; this.root = Path.of(root).toAbsolutePath().normalize();
        if (token.length() < 32) throw new IllegalArgumentException("WORKER_SHARED_TOKEN must be at least 32 characters");
        this.token = token.getBytes(StandardCharsets.UTF_8);
    }
    private void authenticate(String supplied) {
        if (!MessageDigest.isEqual(token,supplied.getBytes(StandardCharsets.UTF_8)))
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
    }
    public record Job(UUID jobId, UUID submissionId, int attemptNo, UUID leaseToken, String languageProfile, String checkerType,
                      String sourceCode, String sourceSha256, String testManifestSha256,
                      List<TestCase> tests) {}
    public record TestCase(String id, String input, String expected) {}
    public record Result(UUID leaseToken, String verdict, int passedTests, int totalTests,
                         Integer failedTestCase, String sourceSha256, String testManifestSha256, String workerVersion,
                         long cpuMs, long wallMs, long peakMemoryKiB) {}

    @PostMapping("/claim")
    @Transactional
    public ResponseEntity<Job> claim(@RequestHeader("X-Worker-Token") String supplied,
                     @RequestHeader("X-Worker-Id") String worker) throws Exception {
        authenticate(supplied);
        if (worker.length() > 100 || worker.isBlank()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        List<UUID> exhausted = db.queryForList("UPDATE judge_jobs SET status='TERMINAL_INFRA_FAILURE' WHERE status='LEASED' AND lease_until<now() AND attempts>=3 RETURNING submission_id",UUID.class);
        for (UUID submission : exhausted) db.update("UPDATE submissions SET state='FINISHED',verdict='INFRA_FAILURE' WHERE id=? AND state<>'FINISHED'",submission);
        UUID lease = UUID.randomUUID();
        List<Map<String,Object>> rows = db.queryForList("WITH next AS (SELECT id FROM judge_jobs WHERE status='QUEUED' OR (status='LEASED' AND lease_until<now() AND attempts<3) ORDER BY priority DESC,created_at FOR UPDATE SKIP LOCKED LIMIT 1) UPDATE judge_jobs j SET status='LEASED',lease_owner=?,lease_token=?,lease_until=now()+interval '120 seconds',attempts=j.attempts+1 FROM next WHERE j.id=next.id RETURNING j.id,j.submission_id,j.attempt_no",worker,lease);
        if (rows.isEmpty()) return ResponseEntity.noContent().build();
        Map<String,Object> row = rows.get(0);
        UUID jobId = (UUID)row.get("id"), submissionId = (UUID)row.get("submission_id");
        Map<String,Object> sub = db.queryForMap("SELECT s.language_profile,s.source_key,s.source_sha256,r.checker_type,b.storage_key,b.manifest_sha256 FROM submissions s JOIN problem_revisions r ON r.id=s.problem_revision_id JOIN test_bundles b ON b.id=r.bundle_id WHERE s.id=?",submissionId);
        Path source = safePath((String)sub.get("source_key"));
        Path bundle = safePath((String)sub.get("storage_key"));
        byte[] manifest = Files.readAllBytes(bundle.resolve("manifest.txt"));
        if (!hash(manifest).equals(sub.get("manifest_sha256"))) throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,"Bundle integrity failure");
        byte[] sourceBytes = Files.readAllBytes(source);
        if (!hash(sourceBytes).equals(sub.get("source_sha256"))) throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,"Source integrity failure");
        List<TestCase> tests = new ArrayList<>();
        String[] lines = new String(manifest,StandardCharsets.UTF_8).split("\\R");
        for (int i = 1; i < lines.length; i++) {
            if (lines[i].isBlank()) continue;
            String[] parts = lines[i].split(" ");
            if (parts.length != 3 || !parts[0].matches("[0-9]{3}")) throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,"Invalid test manifest");
            byte[] input = Files.readAllBytes(bundle.resolve(parts[0] + ".in"));
            byte[] expected = Files.readAllBytes(bundle.resolve(parts[0] + ".out"));
            if (!hash(input).equals(parts[1]) || !hash(expected).equals(parts[2])) throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,"Test integrity failure");
            tests.add(new TestCase(parts[0],new String(input,StandardCharsets.UTF_8),new String(expected,StandardCharsets.UTF_8)));
        }
        db.update("UPDATE submissions SET state='LEASED' WHERE id=? AND state='QUEUED'",submissionId);
        return ResponseEntity.ok(new Job(jobId,submissionId,((Number)row.get("attempt_no")).intValue(),lease,(String)sub.get("language_profile"),(String)sub.get("checker_type"),
            new String(sourceBytes,StandardCharsets.UTF_8),(String)sub.get("source_sha256"),(String)sub.get("manifest_sha256"),tests));
    }
    @PostMapping("/{id}/heartbeat")
    public void heartbeat(@PathVariable UUID id, @RequestHeader("X-Worker-Token") String supplied,
                          @RequestHeader("X-Lease-Token") UUID lease) {
        authenticate(supplied);
        int changed = db.update("UPDATE judge_jobs SET lease_until=now()+interval '120 seconds' WHERE id=? AND lease_token=? AND status='LEASED' AND lease_until>now()",id,lease);
        if (changed == 0) throw new ResponseStatusException(HttpStatus.CONFLICT,"Stale lease");
    }
    @PostMapping("/{id}/result")
    @Transactional
    public Map<String,Object> result(@PathVariable UUID id, @RequestHeader("X-Worker-Token") String supplied,
                                     @RequestBody Result result) throws Exception {
        authenticate(supplied);
        if (!List.of("ACCEPTED","WRONG_ANSWER","COMPILATION_ERROR","RUNTIME_ERROR","TIME_LIMIT_EXCEEDED","MEMORY_LIMIT_EXCEEDED","OUTPUT_LIMIT_EXCEEDED","INFRA_FAILURE").contains(result.verdict()))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid verdict");
        List<Map<String,Object>> jobs = db.queryForList("UPDATE judge_jobs SET status='FINISHED',lease_until=NULL WHERE id=? AND status='LEASED' AND lease_token=? AND lease_until>now() RETURNING submission_id,attempt_no",id,result.leaseToken());
        if (jobs.isEmpty()) {
            Integer duplicate = db.queryForObject("SELECT count(*) FROM judge_jobs WHERE id=? AND status='FINISHED' AND lease_token=?",Integer.class,id,result.leaseToken());
            if (duplicate != null && duplicate > 0) return Map.of("status","FINISHED");
            throw new ResponseStatusException(HttpStatus.CONFLICT,"Stale result");
        }
        UUID submission = (UUID)jobs.get(0).get("submission_id");
        int attempt = ((Number)jobs.get(0).get("attempt_no")).intValue();
        Map<String,Object> sub = db.queryForMap("SELECT s.contest_id,s.source_sha256,b.manifest_sha256 FROM submissions s JOIN problem_revisions r ON r.id=s.problem_revision_id JOIN test_bundles b ON b.id=r.bundle_id WHERE s.id=?",submission);
        if (!sub.get("source_sha256").equals(result.sourceSha256()) || !sub.get("manifest_sha256").equals(result.testManifestSha256()))
            throw new ResponseStatusException(HttpStatus.CONFLICT,"Artifact hash mismatch");
        db.update("INSERT INTO judge_attempts(submission_id,attempt_no,worker_version,verdict,cpu_ms,wall_ms,peak_memory_kb,result_json) VALUES (?,?,?,?,?,?,?,?::jsonb)",
            submission,attempt,result.workerVersion(),result.verdict(),result.cpuMs(),result.wallMs(),result.peakMemoryKiB(),json.writeValueAsString(result));
        db.update("UPDATE submissions SET state='FINISHED',verdict=? WHERE id=?",result.verdict(),submission);
        db.update("INSERT INTO outbox_events(id,aggregate_id,event_type,payload_json) VALUES (?,?,'SUBMISSION_FINISHED','{}'::jsonb)",UUID.randomUUID(),submission);
        if (sub.get("contest_id") != null) rebuildStanding((UUID)sub.get("contest_id"),submission);
        return Map.of("status","FINISHED");
    }
    private void rebuildStanding(UUID contestId, UUID submissionId) {
        UUID user = db.queryForObject("SELECT user_id FROM submissions WHERE id=?",UUID.class,submissionId);
        List<Map<String,Object>> rows = db.queryForList("SELECT s.problem_revision_id,s.verdict,s.submitted_at,c.starts_at,cp.points FROM submissions s JOIN contests c ON c.id=s.contest_id JOIN contest_problems cp ON cp.contest_id=c.id AND cp.problem_revision_id=s.problem_revision_id WHERE s.contest_id=? AND s.user_id=? AND s.state='FINISHED' ORDER BY s.submitted_at",contestId,user);
        java.util.Set<Object> solved = new java.util.HashSet<>();
        java.util.Map<Object,Integer> wrong = new java.util.HashMap<>();
        int penalty = 0, points = 0;
        Instant last = null;
        for (Map<String,Object> row : rows) {
            Object problem = row.get("problem_revision_id");
            if (solved.contains(problem)) continue;
            if ("ACCEPTED".equals(row.get("verdict"))) {
                solved.add(problem);
                points += ((Number)row.get("points")).intValue();
                Instant submitted = ((java.sql.Timestamp)row.get("submitted_at")).toInstant();
                Instant start = ((java.sql.Timestamp)row.get("starts_at")).toInstant();
                penalty += (int)java.time.Duration.between(start,submitted).toMinutes() + 20 * wrong.getOrDefault(problem,0);
                last = submitted;
            } else if (!"INFRA_FAILURE".equals(row.get("verdict"))) wrong.merge(problem,1,Integer::sum);
        }
        db.update("INSERT INTO standings(contest_id,user_id,solved,points,penalty,last_accepted_at,computed_version) VALUES (?,?,?,?,?,?,1) ON CONFLICT(contest_id,user_id) DO UPDATE SET solved=excluded.solved,points=excluded.points,penalty=excluded.penalty,last_accepted_at=excluded.last_accepted_at,computed_version=standings.computed_version+1",
            contestId,user,solved.size(),points,penalty,last == null ? null : java.sql.Timestamp.from(last));
    }
    private Path safePath(String key) {
        Path path = root.resolve(key).normalize();
        if (!path.startsWith(root)) throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR,"Invalid artifact path");
        return path;
    }
    private static String hash(byte[] data) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
    }
}
