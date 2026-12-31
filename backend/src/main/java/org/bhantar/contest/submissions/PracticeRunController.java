package org.bhantar.contest.submissions;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.bhantar.contest.contests.AttemptService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

@RestController
@RequestMapping("/api/v1")
public class PracticeRunController {
    private final JdbcTemplate db;
    private final byte[] workerToken;
    private final AttemptService attempts;
    public PracticeRunController(JdbcTemplate db, @Value("${app.worker-token}") String token, AttemptService attempts) {
        this.db=db; this.workerToken=token.getBytes(StandardCharsets.UTF_8); this.attempts=attempts;
    }
    public record RunRequest(@NotNull UUID problemId, @NotBlank String languageProfile,
                             @NotBlank String sourceCode, String input, String expected, UUID contestId) {}
    public record RunResult(UUID leaseToken, String verdict, String sourceSha256,
                            String testManifestSha256, String actualOutput, String errorOutput) {}
    private void worker(String supplied) {
        if (!MessageDigest.isEqual(workerToken,supplied.getBytes(StandardCharsets.UTF_8)))
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
    }
    @PostMapping("/runs")
    @Transactional
    public Map<String,Object> create(@Valid @RequestBody RunRequest request, JwtAuthenticationToken auth) throws Exception {
        if (!List.of("c17-gcc","cpp20-gcc","java21","python3").contains(request.languageProfile()))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Unsupported language");
        String input = request.input()==null ? "" : request.input();
        String expected = request.expected()==null || request.expected().isEmpty() ? null : request.expected();
        if (request.sourceCode().getBytes(StandardCharsets.UTF_8).length>65536 ||
            input.getBytes(StandardCharsets.UTF_8).length>65536 ||
            (expected!=null && expected.getBytes(StandardCharsets.UTF_8).length>65536))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Run input too large");
        UUID user=UUID.fromString(auth.getName()), attempt=null, revision;
        if(request.contestId()==null) {
            revision=db.queryForList("SELECT current_revision_id FROM problems WHERE id=? AND status='PUBLISHED' AND visibility='PUBLIC' AND workspace_id IS NULL AND question_type='CODING'",UUID.class,request.problemId())
                .stream().findFirst().orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"Problem unavailable"));
        } else {
            attempt=attempts.requireActive(request.contestId(),user);
            revision=db.queryForList("SELECT cp.problem_revision_id FROM contest_problems cp JOIN problem_revisions r ON r.id=cp.problem_revision_id JOIN problems p ON p.id=r.problem_id WHERE cp.contest_id=? AND p.id=? AND p.question_type='CODING'",UUID.class,request.contestId(),request.problemId())
                .stream().findFirst().orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"Problem unavailable"));
        }
        UUID id=UUID.randomUUID();
        db.update("INSERT INTO practice_runs(id,user_id,problem_revision_id,language_profile,source_code,source_sha256,input_text,expected_text,test_sha256,contest_attempt_id) VALUES (?,?,?,?,?,?,?,?,?,?)",
            id,user,revision,request.languageProfile(),request.sourceCode(),hash(request.sourceCode()),input,expected,hash(input+"\u0000"+(expected==null?"":expected)),attempt);
        return Map.of("runId",id,"state","QUEUED");
    }
    @GetMapping("/runs/{id}")
    public Map<String,Object> detail(@PathVariable UUID id,JwtAuthenticationToken auth) {
        return db.queryForList("SELECT id,language_profile,source_code,input_text,expected_text,state,verdict,actual_output,error_output,created_at,finished_at FROM practice_runs WHERE id=? AND user_id=?",id,UUID.fromString(auth.getName()))
            .stream().findFirst().orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND));
    }
    @GetMapping("/runs")
    public List<Map<String,Object>> recent(@RequestParam UUID problemId,JwtAuthenticationToken auth) {
        return db.queryForList("SELECT pr.id,pr.language_profile,pr.state,pr.verdict,pr.created_at FROM practice_runs pr JOIN problem_revisions r ON r.id=pr.problem_revision_id WHERE pr.user_id=? AND r.problem_id=? ORDER BY pr.created_at DESC LIMIT 20",UUID.fromString(auth.getName()),problemId);
    }
    @PostMapping("/internal/runs/claim")
    @Transactional
    public ResponseEntity<WorkerController.Job> claim(@RequestHeader("X-Worker-Token") String supplied,
                                                       @RequestHeader("X-Worker-Id") String workerId,
                                                       @RequestHeader(value="X-Repository-Worker",required=false) String repositoryWorker,
                                                       @RequestHeader(value="X-Assessment-Worker",required=false) String assessmentWorker) {
        worker(supplied);
        if (workerId.isBlank() || workerId.length()>100) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        db.update("UPDATE practice_runs SET state='FINISHED',verdict='INFRA_FAILURE',finished_at=now() WHERE state='LEASED' AND lease_until<now() AND attempts>=3");
        UUID lease=UUID.randomUUID();
        boolean modern="true".equals(assessmentWorker);
        List<Map<String,Object>> rows=db.queryForList("WITH next AS (SELECT p.id FROM practice_runs p JOIN problem_revisions r ON r.id=p.problem_revision_id WHERE (p.state='QUEUED' OR (p.state='LEASED' AND p.lease_until<now() AND p.attempts<3)) AND (p.language_profile NOT LIKE 'repository-%' OR ?) AND (NOT r.advanced_evaluation OR ?) ORDER BY p.created_at FOR UPDATE OF p SKIP LOCKED LIMIT 1) UPDATE practice_runs p SET state='LEASED',lease_owner=?,lease_token=?,lease_until=now()+interval '120 seconds',attempts=p.attempts+1 FROM next WHERE p.id=next.id RETURNING p.id,p.language_profile,p.source_code,p.source_sha256,p.input_text,p.expected_text,p.test_sha256,p.attempts,p.problem_revision_id","true".equals(repositoryWorker),modern,workerId,lease);
        if (rows.isEmpty()) return ResponseEntity.noContent().build();
        Map<String,Object> row=rows.get(0);
        UUID id=(UUID)row.get("id");
        String expected=(String)row.get("expected_text");
        WorkerController.Evaluation evaluation=null;
        if(modern&&!((String)row.get("language_profile")).startsWith("repository-")){Map<String,Object> limits=db.queryForMap("SELECT advanced_evaluation,coalesce((limits_json->>'timeLimitMs')::int,5000) AS time_limit,coalesce((limits_json->>'memoryLimitMiB')::int,512) AS memory_limit FROM problem_revisions WHERE id=?",row.get("problem_revision_id"));if(Boolean.TRUE.equals(limits.get("advanced_evaluation")))evaluation=new WorkerController.Evaluation(((Number)limits.get("time_limit")).intValue(),((Number)limits.get("memory_limit")).intValue(),false);}
        return ResponseEntity.ok(new WorkerController.Job(id,id,((Number)row.get("attempts")).intValue(),lease,
            (String)row.get("language_profile"),expected==null?"NONE":"EXACT",(String)row.get("source_code"),
            (String)row.get("source_sha256"),(String)row.get("test_sha256"),
            List.of(new WorkerController.TestCase("custom",(String)row.get("input_text"),expected==null?"":expected)),evaluation));
    }
    @PostMapping("/internal/runs/{id}/heartbeat")
    public void heartbeat(@PathVariable UUID id,@RequestHeader("X-Worker-Token") String supplied,
                          @RequestHeader("X-Lease-Token") UUID lease) {
        worker(supplied);
        if (db.update("UPDATE practice_runs SET lease_until=now()+interval '120 seconds' WHERE id=? AND state='LEASED' AND lease_token=? AND lease_until>now()",id,lease)==0)
            throw new ResponseStatusException(HttpStatus.CONFLICT,"Stale run lease");
    }
    @PostMapping("/internal/runs/{id}/result")
    @Transactional
    public Map<String,String> result(@PathVariable UUID id,@RequestHeader("X-Worker-Token") String supplied,
                                     @RequestBody RunResult result) {
        worker(supplied);
        if (!List.of("EXECUTED","ACCEPTED","WRONG_ANSWER","COMPILATION_ERROR","RUNTIME_ERROR","TIME_LIMIT_EXCEEDED","MEMORY_LIMIT_EXCEEDED","OUTPUT_LIMIT_EXCEEDED","INFRA_FAILURE").contains(result.verdict()))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid verdict");
        String output=result.actualOutput()==null?"":result.actualOutput();
        String error=result.errorOutput()==null?"":result.errorOutput();
        if (output.length()>1048576 || error.length()>65536) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Output too large");
        int changed=db.update("UPDATE practice_runs SET state='FINISHED',verdict=?,actual_output=?,error_output=?,finished_at=now(),lease_until=NULL WHERE id=? AND state='LEASED' AND lease_token=? AND lease_until>now() AND source_sha256=? AND test_sha256=?",
            result.verdict(),output,error,id,result.leaseToken(),result.sourceSha256(),result.testManifestSha256());
        if (changed==0) {
            Integer duplicate=db.queryForObject("SELECT count(*) FROM practice_runs WHERE id=? AND state='FINISHED' AND lease_token=?",Integer.class,id,result.leaseToken());
            if (duplicate!=null && duplicate>0) return Map.of("status","FINISHED");
            throw new ResponseStatusException(HttpStatus.CONFLICT,"Stale or invalid run result");
        }
        return Map.of("status","FINISHED");
    }
    private static String hash(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (Exception ex) { throw new IllegalStateException(ex); }
    }
}
