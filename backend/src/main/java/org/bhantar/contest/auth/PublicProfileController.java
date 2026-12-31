package org.bhantar.contest.auth;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/users")
public class PublicProfileController {
    private final JdbcTemplate db;
    private final Path root;
    public PublicProfileController(JdbcTemplate db,@Value("${app.artifact-root}") String root) {
        this.db=db; this.root=Path.of(root).toAbsolutePath().normalize();
    }
    private UUID user(String handle) {
        return db.queryForList("SELECT id FROM users WHERE handle=? AND status='ACTIVE'",UUID.class,handle)
            .stream().findFirst().orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"User not found"));
    }
    @GetMapping("/{handle}")
    public Map<String,Object> profile(@PathVariable String handle) {
        UUID id=user(handle);
        Map<String,Object> stats=db.queryForMap("SELECT count(*) AS submissions,count(*) FILTER (WHERE s.verdict='ACCEPTED') AS accepted,count(DISTINCT r.problem_id) FILTER (WHERE s.verdict='ACCEPTED') AS solved FROM submissions s JOIN problem_revisions r ON r.id=s.problem_revision_id LEFT JOIN contests c ON c.id=s.contest_id WHERE s.user_id=? AND s.workspace_id IS NULL AND NOT s.private_assessment AND EXISTS (SELECT 1 FROM problem_revisions pr JOIN problems p ON p.id=pr.problem_id WHERE pr.id=s.problem_revision_id AND p.workspace_id IS NULL AND p.visibility='PUBLIC') AND (s.contest_id IS NULL OR (c.status='ENDED' AND c.workspace_id IS NULL AND c.visibility='PUBLIC'))",id);
        return Map.of("handle",handle,"submissions",stats.get("submissions"),"accepted",stats.get("accepted"),"solved",stats.get("solved"));
    }
    @GetMapping("/{handle}/submissions")
    public Map<String,Object> submissions(@PathVariable String handle,@RequestParam(defaultValue="1") int page) {
        if (page<1 || page>100000) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid page");
        UUID id=user(handle);
        String visible="s.user_id=? AND s.workspace_id IS NULL AND NOT s.private_assessment AND EXISTS (SELECT 1 FROM problem_revisions pr JOIN problems p ON p.id=pr.problem_id WHERE pr.id=s.problem_revision_id AND p.workspace_id IS NULL AND p.visibility='PUBLIC') AND (s.contest_id IS NULL OR (c.status='ENDED' AND c.workspace_id IS NULL AND c.visibility='PUBLIC'))";
        Long total=db.queryForObject("SELECT count(*) FROM submissions s LEFT JOIN contests c ON c.id=s.contest_id WHERE "+visible,Long.class,id);
        List<Map<String,Object>> items=db.queryForList("SELECT s.id,s.problem_revision_id,r.problem_id,p.slug AS problem_slug,s.language_profile,s.submitted_at,s.state,s.verdict FROM submissions s JOIN problem_revisions r ON r.id=s.problem_revision_id JOIN problems p ON p.id=r.problem_id LEFT JOIN contests c ON c.id=s.contest_id WHERE "+visible+" ORDER BY s.submitted_at DESC,s.id DESC LIMIT 10 OFFSET ?",id,(page-1)*10);
        return Map.of("items",items,"page",page,"total",total,"totalPages",((total==null?0:total)+9)/10);
    }
    @GetMapping("/{handle}/submissions/{submissionId}")
    public Map<String,Object> submission(@PathVariable String handle,@PathVariable UUID submissionId) throws Exception {
        UUID id=user(handle);
        Map<String,Object> row=db.queryForList("SELECT s.id,p.slug AS problem_slug,s.language_profile,s.submitted_at,s.state,s.verdict,s.source_key,(a.result_json->>'passedTests')::integer AS passed_tests,(a.result_json->>'totalTests')::integer AS total_tests,(a.result_json->>'failedTestCase')::integer AS failed_test_case FROM submissions s JOIN problem_revisions r ON r.id=s.problem_revision_id JOIN problems p ON p.id=r.problem_id LEFT JOIN contests c ON c.id=s.contest_id LEFT JOIN judge_attempts a ON a.submission_id=s.id AND a.attempt_no=s.current_attempt_no WHERE s.id=? AND s.user_id=? AND p.workspace_id IS NULL AND p.visibility='PUBLIC' AND s.workspace_id IS NULL AND NOT s.private_assessment AND (s.contest_id IS NULL OR (c.status='ENDED' AND c.workspace_id IS NULL AND c.visibility='PUBLIC'))",submissionId,id)
            .stream().findFirst().orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND));
        Path source=root.resolve((String)row.remove("source_key")).normalize();
        if (!source.startsWith(root)) throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR);
        row.put("source_code",Files.readString(source));
        return row;
    }

    @GetMapping("/by-submission/{submissionId}")
    public Map<String,Object> submissionById(@PathVariable UUID submissionId) throws Exception {
        String handle=db.queryForList("SELECT u.handle FROM submissions s JOIN users u ON u.id=s.user_id LEFT JOIN contests c ON c.id=s.contest_id WHERE s.id=? AND u.status='ACTIVE' AND s.workspace_id IS NULL AND NOT s.private_assessment AND EXISTS (SELECT 1 FROM problem_revisions pr JOIN problems p ON p.id=pr.problem_id WHERE pr.id=s.problem_revision_id AND p.workspace_id IS NULL AND p.visibility='PUBLIC') AND (s.contest_id IS NULL OR (c.status='ENDED' AND c.workspace_id IS NULL AND c.visibility='PUBLIC'))",String.class,submissionId)
            .stream().findFirst().orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND));
        Map<String,Object> row=submission(handle,submissionId);
        row.put("handle",handle);
        return row;
    }
}
