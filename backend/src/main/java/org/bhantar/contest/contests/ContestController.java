package org.bhantar.contest.contests;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

@RestController
@RequestMapping("/api/v1/contests")
public class ContestController {
    private final JdbcTemplate db;
    public ContestController(JdbcTemplate db) { this.db = db; }
    public record NewContest(@NotBlank String slug, @NotNull Instant startsAt, @NotNull Instant endsAt, @NotBlank String format) {}
    public record BindProblem(@NotNull UUID problemId, int position, int points) {}
    @GetMapping
    public List<Map<String,Object>> list() {
        return db.queryForList("SELECT id,slug,status,starts_at,ends_at,format FROM contests WHERE status IN ('SCHEDULED','RUNNING','ENDED') ORDER BY starts_at DESC");
    }
    @GetMapping("/admin")
    @PreAuthorize("hasAnyRole('CONTEST_ADMIN','PLATFORM_ADMIN')")
    public List<Map<String,Object>> adminList() {
        return db.queryForList("SELECT c.id,c.slug,c.status,c.starts_at,c.ends_at,c.format,count(cp.problem_revision_id) AS problem_count FROM contests c LEFT JOIN contest_problems cp ON cp.contest_id=c.id GROUP BY c.id ORDER BY c.starts_at DESC");
    }
    @GetMapping("/{id}")
    public Map<String,Object> detail(@PathVariable UUID id) {
        return db.queryForList("SELECT id,slug,status,starts_at,ends_at,format FROM contests WHERE id=? AND status IN ('SCHEDULED','RUNNING','ENDED')",id)
            .stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }
    @GetMapping("/{id}/problems")
    public List<Map<String,Object>> problems(@PathVariable UUID id, JwtAuthenticationToken auth) {
        UUID user = UUID.fromString(auth.getName());
        Integer allowed = db.queryForObject("SELECT count(*) FROM contests c JOIN registrations r ON r.contest_id=c.id AND r.user_id=? AND r.status='ACTIVE' WHERE c.id=? AND c.status IN ('SCHEDULED','RUNNING','ENDED') AND now()>=c.starts_at",Integer.class,user,id);
        if (allowed == null || allowed == 0) throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Contest problems unavailable");
        return db.queryForList("SELECT p.id,p.slug,pr.statement_md,cp.position,cp.points,p.question_type,p.category,p.difficulty,p.visibility,pr.mcq_options::text AS mcq_options FROM contest_problems cp JOIN problem_revisions pr ON pr.id=cp.problem_revision_id JOIN problems p ON p.id=pr.problem_id WHERE cp.contest_id=? ORDER BY cp.position",id);
    }
    @GetMapping("/{id}/registration")
    @PreAuthorize("isAuthenticated()")
    public Map<String,Object> registration(@PathVariable UUID id, JwtAuthenticationToken auth) {
        Boolean registered=db.queryForObject("SELECT EXISTS(SELECT 1 FROM registrations WHERE contest_id=? AND user_id=? AND status='ACTIVE')",
            Boolean.class,id,UUID.fromString(auth.getName()));
        return Map.of("registered",Boolean.TRUE.equals(registered));
    }
    @GetMapping("/{id}/standings")
    public List<Map<String,Object>> standings(@PathVariable UUID id) {
        List<Map<String,Object>> contests = db.queryForList("SELECT (freeze_at IS NOT NULL AND now()>=freeze_at AND now()<ends_at) AS frozen FROM contests WHERE id=? AND status IN ('SCHEDULED','RUNNING','ENDED')",id);
        if (contests.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        Map<String,Object> contest = contests.get(0);
        if (Boolean.TRUE.equals(contest.get("frozen")))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Standings frozen");
        return db.queryForList("SELECT u.handle,s.solved,s.points,s.penalty FROM standings s JOIN users u ON u.id=s.user_id WHERE s.contest_id=? ORDER BY s.solved DESC,s.points DESC,s.penalty ASC,u.handle ASC LIMIT 500",id);
    }
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasAnyRole('CONTEST_ADMIN','PLATFORM_ADMIN')")
    public Map<String,Object> create(@Valid @RequestBody NewContest request, JwtAuthenticationToken auth) {
        if (!request.slug().matches("[a-z0-9]+(?:-[a-z0-9]+)*") || !request.endsAt().isAfter(request.startsAt())
            || !List.of("ICPC","POINTS","MCQ","MIXED").contains(request.format())) throw new IllegalArgumentException("Invalid contest");
        UUID id = UUID.randomUUID();
        db.update("INSERT INTO contests(id,slug,starts_at,ends_at,format,scoring_policy_json,created_by) VALUES (?,?,?,?,?,'{}'::jsonb,?)",
            id,request.slug(),java.sql.Timestamp.from(request.startsAt()),java.sql.Timestamp.from(request.endsAt()),request.format(),UUID.fromString(auth.getName()));
        return Map.of("id",id,"status","DRAFT");
    }
    @PostMapping("/{id}/problems")
    @PreAuthorize("hasAnyRole('CONTEST_ADMIN','PLATFORM_ADMIN')")
    @Transactional
    public Map<String,Object> bind(@PathVariable UUID id, @Valid @RequestBody BindProblem request) {
        if (request.position() < 1 || request.points() < 0) throw new IllegalArgumentException("Invalid position or points");
        List<Map<String,Object>> drafts=db.queryForList("SELECT format FROM contests WHERE id=? AND status='DRAFT' FOR UPDATE",id);
        if (drafts.isEmpty()) throw new ResponseStatusException(HttpStatus.CONFLICT,"Contest is not a draft");
        String contestFormat=drafts.get(0).get("format").toString();
        List<Map<String,Object>> questions=db.queryForList("SELECT current_revision_id,question_type FROM problems WHERE id=? AND status='PUBLISHED' AND visibility='PUBLIC'",request.problemId());
        if (questions.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Problem is not published");
        String questionType=questions.get(0).get("question_type").toString();
        boolean matchesFormat=contestFormat.equals("MIXED")
            || (contestFormat.equals("MCQ") && questionType.equals("MCQ"))
            || (!contestFormat.equals("MCQ") && !questionType.equals("MCQ"));
        if (!matchesFormat)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Question type does not match the contest format");
        UUID revision=(UUID)questions.get(0).get("current_revision_id");
        if (revision == null)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Problem is not published");
        db.update("INSERT INTO contest_problems(contest_id,position,problem_revision_id,points) VALUES (?,?,?,?)",
            id,request.position(),revision,request.points());
        return Map.of("revisionId",revision);
    }
    @PostMapping("/{id}/schedule")
    @PreAuthorize("hasAnyRole('CONTEST_ADMIN','PLATFORM_ADMIN')")
    public Map<String,Object> schedule(@PathVariable UUID id) {
        int changed = db.update("UPDATE contests SET status='SCHEDULED',version=version+1 WHERE id=? AND status='DRAFT' AND starts_at>now() AND EXISTS (SELECT 1 FROM contest_problems WHERE contest_id=?)",id,id);
        if (changed == 0) throw new ResponseStatusException(HttpStatus.CONFLICT,"Contest needs a future start and at least one problem");
        return Map.of("status","SCHEDULED");
    }
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasAnyRole('CONTEST_ADMIN','PLATFORM_ADMIN')")
    @Transactional
    public void delete(@PathVariable UUID id, JwtAuthenticationToken auth) {
        List<Map<String,Object>> matches = db.queryForList("SELECT slug,status FROM contests WHERE id=? FOR UPDATE",id);
        if (matches.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        String slug = matches.get(0).get("slug").toString();
        String status = matches.get(0).get("status").toString();
        if (List.of("SCHEDULED","RUNNING").contains(status))
            throw new ResponseStatusException(HttpStatus.CONFLICT,"Scheduled or running contests cannot be deleted");

        int detachedSubmissions = db.update("UPDATE submissions SET contest_id=NULL WHERE contest_id=?",id);
        db.update("DELETE FROM registrations WHERE contest_id=?",id);
        db.update("DELETE FROM standings WHERE contest_id=?",id);
        db.update("DELETE FROM contest_problems WHERE contest_id=?",id);
        db.update("DELETE FROM contests WHERE id=?",id);
        db.update("INSERT INTO audit_events(id,actor_id,action,target_type,target_id,metadata_json) VALUES (?,?,?,'contest',?,jsonb_build_object('slug',?,'status',?,'detached_submissions',?))",
            UUID.randomUUID(),UUID.fromString(auth.getName()),"CONTEST_DELETED",id,slug,status,detachedSubmissions);
    }
    @PostMapping("/{id}/register")
    public Map<String,Object> register(@PathVariable UUID id, JwtAuthenticationToken auth) {
        int inserted = db.update("INSERT INTO registrations(contest_id,user_id) SELECT id,? FROM contests WHERE id=? AND status IN ('SCHEDULED','RUNNING') ON CONFLICT (contest_id,user_id) DO UPDATE SET status='ACTIVE'",
            UUID.fromString(auth.getName()),id);
        if (inserted == 0) throw new ResponseStatusException(HttpStatus.CONFLICT,"Contest unavailable or already registered");
        return Map.of("status","REGISTERED");
    }
}
