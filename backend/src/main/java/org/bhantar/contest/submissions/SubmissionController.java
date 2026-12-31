package org.bhantar.contest.submissions;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.bhantar.contest.contests.AttemptService;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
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
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

@RestController
@RequestMapping("/api/v1/submissions")
public class SubmissionController {
    private final JdbcTemplate db;
    private final Path root;
    private final AttemptService attempts;
    public SubmissionController(JdbcTemplate db, @Value("${app.artifact-root}") String root, AttemptService attempts) {
        this.db = db; this.root = Path.of(root).toAbsolutePath().normalize(); this.attempts=attempts;
    }
    public record Submit(UUID contestId, @NotNull UUID problemId, @NotBlank String languageProfile,
                         @NotBlank String sourceCode) {}

    @PostMapping
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Transactional
    public Map<String,Object> submit(@Valid @RequestBody Submit request,
            @RequestHeader("Idempotency-Key") UUID key, JwtAuthenticationToken auth) throws Exception {
        UUID user = UUID.fromString(auth.getName());
        if (!List.of("c17-gcc","cpp20-gcc","java21","python3").contains(request.languageProfile()))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Unsupported language");
        byte[] source = request.sourceCode().getBytes(StandardCharsets.UTF_8);
        if (source.length > 65536) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Source too large");
        String sourceHash = hash(source);
        String requestHash = hash((request.contestId() + ":" + request.problemId() + ":" + request.languageProfile() + ":" + sourceHash).getBytes(StandardCharsets.UTF_8));
        List<Map<String,Object>> existing = db.queryForList("SELECT id,request_sha256,state,submitted_at FROM submissions WHERE user_id=? AND idempotency_key=?",user,key);
        if (!existing.isEmpty()) {
            Map<String,Object> old = existing.get(0);
            if (!requestHash.equals(old.get("request_sha256"))) throw new ResponseStatusException(HttpStatus.CONFLICT,"Idempotency key reused with different request");
            return Map.of("submissionId",old.get("id"),"status",old.get("state"),"submittedAt",old.get("submitted_at"));
        }
        UUID revision, workspace=null, attempt=null;
        boolean privateAssessment=false;
        if (request.contestId() == null) {
            revision = db.queryForList("SELECT current_revision_id FROM problems WHERE id=? AND status='PUBLISHED' AND visibility='PUBLIC' AND workspace_id IS NULL AND question_type='CODING'",UUID.class,request.problemId())
                .stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,"Problem unavailable"));
        } else {
            attempt=attempts.requireActive(request.contestId(),user);
            Map<String,Object> assigned=db.queryForList("SELECT cp.problem_revision_id,c.workspace_id,c.visibility FROM contest_problems cp JOIN contests c ON c.id=cp.contest_id JOIN problem_revisions pr ON pr.id=cp.problem_revision_id JOIN problems p ON p.id=pr.problem_id WHERE cp.contest_id=? AND pr.problem_id=? AND p.question_type='CODING'",request.contestId(),request.problemId())
                .stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN,"Contest submission unavailable"));
            revision=(UUID)assigned.get("problem_revision_id"); workspace=(UUID)assigned.get("workspace_id"); privateAssessment="PRIVATE".equals(assigned.get("visibility"));
        }
        UUID submission = UUID.randomUUID(), job = UUID.randomUUID();
        Path folder = root.resolve("sources");
        Files.createDirectories(folder);
        Path file = folder.resolve(submission + ".txt");
        Files.write(file,source);
        try {
            db.update("INSERT INTO submissions(id,user_id,contest_id,problem_revision_id,language_profile,source_key,source_sha256,idempotency_key,request_sha256,workspace_id,contest_attempt_id,private_assessment) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
                submission,user,request.contestId(),revision,request.languageProfile(),"sources/" + submission + ".txt",sourceHash,key,requestHash,workspace,attempt,privateAssessment);
            db.update("INSERT INTO judge_jobs(id,submission_id,attempt_no,priority) VALUES (?,?,1,0)",job,submission);
            db.update("INSERT INTO outbox_events(id,aggregate_id,event_type,payload_json) VALUES (?,?,'SUBMISSION_QUEUED','{}'::jsonb)",UUID.randomUUID(),submission);
        } catch (Exception ex) { Files.deleteIfExists(file); throw ex; }
        return Map.of("submissionId",submission,"status","QUEUED");
    }
    @GetMapping("/{id}")
    public Map<String,Object> detail(@PathVariable UUID id, JwtAuthenticationToken auth) throws Exception {
        Map<String,Object> row=db.queryForList("SELECT s.id,s.contest_id,s.problem_revision_id,r.problem_id,s.language_profile,s.submitted_at,s.state,s.verdict,s.source_key,(a.result_json->>'passedTests')::integer AS passed_tests,(a.result_json->>'totalTests')::integer AS total_tests,(a.result_json->>'failedTestCase')::integer AS failed_test_case FROM submissions s JOIN problem_revisions r ON r.id=s.problem_revision_id LEFT JOIN judge_attempts a ON a.submission_id=s.id AND a.attempt_no=s.current_attempt_no WHERE s.id=? AND s.user_id=?",id,UUID.fromString(auth.getName()))
            .stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        Path source=root.resolve((String)row.remove("source_key")).normalize();
        if (!source.startsWith(root)) throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR);
        row.put("source_code",Files.readString(source));
        return row;
    }
    @GetMapping
    public List<Map<String,Object>> mine(JwtAuthenticationToken auth) {
        return db.queryForList("SELECT s.id,s.contest_id,s.problem_revision_id,r.problem_id,s.language_profile,s.submitted_at,s.state,s.verdict,(a.result_json->>'passedTests')::integer AS passed_tests,(a.result_json->>'totalTests')::integer AS total_tests FROM submissions s JOIN problem_revisions r ON r.id=s.problem_revision_id LEFT JOIN judge_attempts a ON a.submission_id=s.id AND a.attempt_no=s.current_attempt_no WHERE s.user_id=? ORDER BY s.submitted_at DESC LIMIT 100",UUID.fromString(auth.getName()));
    }
    private static String hash(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
}
