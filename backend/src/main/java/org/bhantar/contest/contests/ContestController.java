package org.bhantar.contest.contests;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import org.bhantar.contest.problems.OptionOrder;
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
    private final AttemptService attempts;
    private final ObjectMapper json;
    public ContestController(JdbcTemplate db, AttemptService attempts,ObjectMapper json) { this.db = db; this.attempts=attempts;this.json=json; }
    public record NewContest(@NotBlank String slug, @NotNull Instant startsAt, @NotNull Instant endsAt, @NotBlank String format) {}
    public record BindProblem(@NotNull UUID problemId, int position, int points, Boolean isOptional) {}
    @GetMapping
    public List<Map<String,Object>> list() {
        return db.queryForList("SELECT id,slug,title,status,starts_at,ends_at,format,visibility,proctoring_policy::text AS proctoring_policy FROM contests WHERE workspace_id IS NULL AND visibility='PUBLIC' AND status IN ('SCHEDULED','RUNNING','ENDED') ORDER BY starts_at DESC");
    }
    @GetMapping("/admin")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public List<Map<String,Object>> adminList() {
        return db.queryForList("SELECT c.id,c.slug,c.status,c.starts_at,c.ends_at,c.format,count(cp.problem_revision_id) AS problem_count FROM contests c LEFT JOIN contest_problems cp ON cp.contest_id=c.id WHERE c.workspace_id IS NULL AND c.visibility='PUBLIC' GROUP BY c.id ORDER BY c.starts_at DESC");
    }
    @GetMapping("/{id}")
    public Map<String,Object> detail(@PathVariable UUID id) {
        return db.queryForList("SELECT id,slug,status,starts_at,ends_at,format,proctoring_policy::text AS proctoring_policy FROM contests WHERE id=? AND workspace_id IS NULL AND visibility='PUBLIC' AND status IN ('SCHEDULED','RUNNING','ENDED')",id)
            .stream().findFirst().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }
    @GetMapping("/{id}/problems")
    public List<Map<String,Object>> problems(@PathVariable UUID id, JwtAuthenticationToken auth) throws Exception {
        UUID user = UUID.fromString(auth.getName());
        List<Map<String,Object>> allowed = db.queryForList("""
            SELECT c.visibility,c.status,c.randomize_questions,c.randomize_options FROM contests c JOIN registrations r ON r.contest_id=c.id AND r.user_id=? AND r.status='ACTIVE'
            WHERE c.id=? AND c.status IN ('SCHEDULED','RUNNING','ENDED') AND now()>=c.starts_at
            AND (c.visibility='PUBLIC' OR EXISTS(SELECT 1 FROM contest_invitations i WHERE i.contest_id=c.id AND i.user_id=r.user_id AND i.accepted_at IS NOT NULL))
            """,user,id);
        if (allowed.isEmpty()) throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Contest problems unavailable");
        Map<String,Object> contest=allowed.get(0);
        UUID attempt=null;
        if (!"ENDED".equals(contest.get("status")) || !"PUBLIC".equals(contest.get("visibility"))) attempt=attempts.requireActive(id,user);
        String order=Boolean.TRUE.equals(contest.get("randomize_questions"))&&attempt!=null?"md5(cp.position::text || ?::text)":"cp.position::text";
        String query="""
            SELECT p.id,p.slug,pr.statement_md,cp.position,cp.points,cp.negative_points,cp.partial_scoring,cp.is_optional,p.question_type,pr.id AS revision_id,
            coalesce(pr.question_metadata->>'category',p.category) AS category,coalesce(pr.question_metadata->>'difficulty',p.difficulty) AS difficulty,
            coalesce(rt.ai_enabled,false) AS ai_enabled,
            (EXISTS(SELECT 1 FROM submissions s WHERE s.contest_id=cp.contest_id AND s.user_id=? AND s.problem_revision_id=cp.problem_revision_id)
             OR EXISTS(SELECT 1 FROM mcq_contest_answers a WHERE a.contest_id=cp.contest_id AND a.user_id=? AND a.problem_revision_id=cp.problem_revision_id)) AS attempted,
            p.visibility,pr.mcq_options::text AS mcq_options,pr.mcq_multiple,pr.topic_tags::text AS topic_tags,pr.starter_code::text AS starter_code,pr.limits_json::text AS limits_json
            FROM contest_problems cp JOIN problem_revisions pr ON pr.id=cp.problem_revision_id JOIN problems p ON p.id=pr.problem_id
            LEFT JOIN repository_templates rt ON rt.revision_id=pr.id WHERE cp.contest_id=?
            """;
        List<Map<String,Object>> rows=attempt!=null&&Boolean.TRUE.equals(contest.get("randomize_questions"))?db.queryForList(query+" ORDER BY "+order,user,user,id,attempt):db.queryForList(query+" ORDER BY cp.position",user,user,id);
        if(attempt!=null&&Boolean.TRUE.equals(contest.get("randomize_options")))for(var row:rows)if("MCQ".equals(row.get("question_type"))){List<String> options=json.readValue((String)row.get("mcq_options"),new TypeReference<>(){});row.put("mcq_options",json.writeValueAsString(OptionOrder.permutation(attempt,(UUID)row.get("revision_id"),options.size()).stream().map(options::get).toList()));}
        return rows;
    }
    @GetMapping("/{id}/registration")
    @PreAuthorize("isAuthenticated()")
    public Map<String,Object> registration(@PathVariable UUID id, JwtAuthenticationToken auth) {
        Boolean registered=db.queryForObject("SELECT EXISTS(SELECT 1 FROM registrations r JOIN contests c ON c.id=r.contest_id WHERE r.contest_id=? AND r.user_id=? AND r.status='ACTIVE' AND (c.visibility='PUBLIC' OR EXISTS(SELECT 1 FROM contest_invitations i WHERE i.contest_id=c.id AND i.user_id=r.user_id AND i.accepted_at IS NOT NULL)))",
            Boolean.class,id,UUID.fromString(auth.getName()));
        return Map.of("registered",Boolean.TRUE.equals(registered));
    }
    @GetMapping("/{id}/standings")
    public List<Map<String,Object>> standings(@PathVariable UUID id) {
        List<Map<String,Object>> contests = db.queryForList("SELECT (freeze_at IS NOT NULL AND now()>=freeze_at AND now()<ends_at) AS frozen FROM contests WHERE id=? AND workspace_id IS NULL AND visibility='PUBLIC' AND status IN ('SCHEDULED','RUNNING','ENDED')",id);
        if (contests.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        Map<String,Object> contest = contests.get(0);
        if (Boolean.TRUE.equals(contest.get("frozen")))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Standings frozen");
        return db.queryForList("SELECT u.handle,s.solved,s.points,s.penalty FROM standings s JOIN users u ON u.id=s.user_id WHERE s.contest_id=? ORDER BY s.solved DESC,s.points DESC,s.penalty ASC,u.handle ASC LIMIT 500",id);
    }
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public Map<String,Object> create(@Valid @RequestBody NewContest request, JwtAuthenticationToken auth) {
        if (!request.slug().matches("[a-z0-9]+(?:-[a-z0-9]+)*") || !request.endsAt().isAfter(request.startsAt())
            || !List.of("ICPC","POINTS","MCQ","MIXED").contains(request.format())) throw new IllegalArgumentException("Invalid contest");
        UUID id = UUID.randomUUID();
        db.update("INSERT INTO contests(id,slug,title,starts_at,ends_at,format,scoring_policy_json,created_by) VALUES (?,?,?,?,?,?,'{}'::jsonb,?)",
            id,request.slug(),request.slug(),java.sql.Timestamp.from(request.startsAt()),java.sql.Timestamp.from(request.endsAt()),request.format(),UUID.fromString(auth.getName()));
        return Map.of("id",id,"status","DRAFT");
    }
    @PostMapping("/{id}/problems")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    @Transactional
    public Map<String,Object> bind(@PathVariable UUID id, @Valid @RequestBody BindProblem request) {
        if (request.position() < 1 || request.points() < 0) throw new IllegalArgumentException("Invalid position or points");
        List<Map<String,Object>> drafts=db.queryForList("SELECT format FROM contests WHERE id=? AND workspace_id IS NULL AND visibility='PUBLIC' AND status='DRAFT' FOR UPDATE",id);
        if (drafts.isEmpty()) throw new ResponseStatusException(HttpStatus.CONFLICT,"Contest is not a draft");
        String contestFormat=drafts.get(0).get("format").toString();
        List<Map<String,Object>> questions=db.queryForList("SELECT p.current_revision_id,p.question_type,r.negative_marks,r.partial_scoring FROM problems p JOIN problem_revisions r ON r.id=p.current_revision_id WHERE p.id=? AND p.workspace_id IS NULL AND p.status='PUBLISHED' AND p.visibility='PUBLIC'",request.problemId());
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
        int negative=questionType.equals("MCQ")?((Number)questions.get(0).get("negative_marks")).intValue():0;
        boolean partial=questionType.equals("REPOSITORY")||Boolean.TRUE.equals(questions.get(0).get("partial_scoring"));
        db.update("INSERT INTO contest_problems(contest_id,position,problem_revision_id,points,negative_points,partial_scoring,is_optional) VALUES (?,?,?,?,?,?,?)",
            id,request.position(),revision,request.points(),negative,partial,Boolean.TRUE.equals(request.isOptional()));
        return Map.of("revisionId",revision);
    }
    @PostMapping("/{id}/schedule")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public Map<String,Object> schedule(@PathVariable UUID id) {
        int changed = db.update("UPDATE contests SET status='SCHEDULED',version=version+1 WHERE id=? AND workspace_id IS NULL AND visibility='PUBLIC' AND status='DRAFT' AND starts_at>now() AND EXISTS (SELECT 1 FROM contest_problems WHERE contest_id=?)",id,id);
        if (changed == 0) throw new ResponseStatusException(HttpStatus.CONFLICT,"Contest needs a future start and at least one problem");
        return Map.of("status","SCHEDULED");
    }
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    @Transactional
    public void delete(@PathVariable UUID id, JwtAuthenticationToken auth) {
        List<Map<String,Object>> matches = db.queryForList("SELECT slug,status FROM contests WHERE id=? AND workspace_id IS NULL AND visibility='PUBLIC' FOR UPDATE",id);
        if (matches.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        String slug = matches.get(0).get("slug").toString();
        String status = matches.get(0).get("status").toString();
        if (List.of("SCHEDULED","RUNNING").contains(status))
            throw new ResponseStatusException(HttpStatus.CONFLICT,"Scheduled or running contests cannot be deleted");

        int detachedSubmissions = db.update("UPDATE submissions SET contest_id=NULL,contest_attempt_id=NULL WHERE contest_id=?",id);
        db.update("UPDATE practice_runs SET contest_attempt_id=NULL WHERE contest_attempt_id IN(SELECT id FROM contest_attempts WHERE contest_id=?)",id);
        db.update("DELETE FROM contestant_workspaces WHERE attempt_id IN(SELECT id FROM contest_attempts WHERE contest_id=?)",id);
        db.update("DELETE FROM contest_attempts WHERE contest_id=?",id);
        db.update("DELETE FROM mcq_contest_answers WHERE contest_id=?",id);
        db.update("DELETE FROM registrations WHERE contest_id=?",id);
        db.update("DELETE FROM standings WHERE contest_id=?",id);
        db.update("DELETE FROM contest_problems WHERE contest_id=?",id);
        db.update("DELETE FROM contests WHERE id=?",id);
        db.update("INSERT INTO audit_events(id,actor_id,action,target_type,target_id,metadata_json) VALUES (?,?,?,'contest',?,jsonb_build_object('slug',?,'status',?,'detached_submissions',?))",
            UUID.randomUUID(),UUID.fromString(auth.getName()),"CONTEST_DELETED",id,slug,status,detachedSubmissions);
    }
    @PostMapping("/{id}/register")
    public Map<String,Object> register(@PathVariable UUID id, JwtAuthenticationToken auth) {
        int inserted = db.update("INSERT INTO registrations(contest_id,user_id) SELECT id,? FROM contests WHERE id=? AND workspace_id IS NULL AND visibility='PUBLIC' AND status IN ('SCHEDULED','RUNNING') ON CONFLICT (contest_id,user_id) DO UPDATE SET status='ACTIVE'",
            UUID.fromString(auth.getName()),id);
        if (inserted == 0) throw new ResponseStatusException(HttpStatus.CONFLICT,"Contest unavailable or already registered");
        return Map.of("status","REGISTERED");
    }
}
