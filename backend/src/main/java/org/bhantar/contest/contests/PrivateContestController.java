package org.bhantar.contest.contests;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.bhantar.contest.proctoring.ProctoringPolicy;
import org.bhantar.contest.tenancy.SubscriptionService;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/assessment-contests")
@PreAuthorize("hasAnyRole('SUPER_ADMIN','PERSONAL_CONTEST_MAKER')")
public class PrivateContestController {
    private final JdbcTemplate db;
    private final PrivateContestAccess access;
    private final ObjectMapper json;
    private final SubscriptionService subscriptions;

    public PrivateContestController(JdbcTemplate db, PrivateContestAccess access,ObjectMapper json,SubscriptionService subscriptions) {
        this.db=db; this.access=access;this.json=json;this.subscriptions=subscriptions;
    }

    public record Selection(@NotNull UUID problemId, @Min(0) @Max(100000) int points,@Min(0) @Max(100000) Integer negativePoints,Boolean partialScoring,Boolean isOptional) {}
    public record Draft(@NotBlank @Size(max=160) String slug, @NotBlank @Size(max=160) String title,
                        @Size(max=10000) String description, @Size(max=10000) String instructions,
                        @NotNull Instant startsAt, @NotNull Instant endsAt,
                        @Min(60) @Max(604800) int attemptDurationSeconds, @Min(1) @Max(100000) int maxParticipants,
                        Boolean randomizeQuestions,Boolean randomizeOptions, @Size(max=200) List<@Valid Selection> questions,ProctoringPolicy proctoring) {}

    @GetMapping
    public List<Map<String,Object>> list(JwtAuthenticationToken auth,@RequestParam(defaultValue="0") int offset,@RequestParam(defaultValue="25") int limit) {
        if (offset<0||limit<1||limit>100) throw new IllegalArgumentException("Invalid pagination");
        return db.queryForList("""
            SELECT c.id,c.slug,c.title,c.status,c.starts_at,c.ends_at,c.attempt_duration_seconds,c.max_participants,
            (SELECT count(*) FROM contest_problems cp WHERE cp.contest_id=c.id) AS question_count,
            (SELECT count(*) FROM contest_invitations i WHERE i.contest_id=c.id) AS invited_count
            FROM contests c WHERE c.visibility='PRIVATE' AND c.workspace_id IS NOT DISTINCT FROM ?::uuid
            ORDER BY c.starts_at DESC,c.id LIMIT ? OFFSET ?
            """,access.scope(auth),limit,offset);
    }

    @GetMapping("/{id}")
    public Map<String,Object> detail(@PathVariable UUID id,JwtAuthenticationToken auth) {
        UUID scope=access.scope(auth);
        Map<String,Object> contest=db.queryForList("""
            SELECT id,slug,title,description,instructions,status,starts_at,ends_at,attempt_duration_seconds,max_participants,randomize_questions,randomize_options,results_released,proctoring_policy::text AS proctoring_policy
            FROM contests WHERE id=? AND visibility='PRIVATE' AND workspace_id IS NOT DISTINCT FROM ?::uuid
            """,id,scope).stream().findFirst().orElseThrow(PrivateContestController::unavailable);
        contest.put("questions",db.queryForList("SELECT p.id AS problem_id,p.slug,cp.position,cp.points,cp.negative_points,cp.partial_scoring,cp.is_optional,cp.problem_revision_id FROM contest_problems cp JOIN problem_revisions r ON r.id=cp.problem_revision_id JOIN problems p ON p.id=r.problem_id WHERE cp.contest_id=? ORDER BY cp.position",id));
        return contest;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public Map<String,Object> create(@Valid @RequestBody Draft request,JwtAuthenticationToken auth) throws Exception {
        validate(request);
        UUID scope=access.scope(auth), id=UUID.randomUUID();
        subscriptions.reserveContest(scope);
        db.update("""
            INSERT INTO contests(id,slug,title,description,instructions,starts_at,ends_at,format,scoring_policy_json,created_by,workspace_id,visibility,attempt_duration_seconds,max_participants,randomize_questions,randomize_options,proctoring_policy)
            VALUES (?,?,?,?,?,?,?,'MIXED','{}',?,?,'PRIVATE',?,?,?,?,?::jsonb)
            """,id,request.slug(),request.title(),text(request.description()),text(request.instructions()),Timestamp.from(request.startsAt()),Timestamp.from(request.endsAt()),UUID.fromString(auth.getName()),scope,request.attemptDurationSeconds(),request.maxParticipants(),Boolean.TRUE.equals(request.randomizeQuestions()),Boolean.TRUE.equals(request.randomizeOptions()),policy(request));
        bind(id,scope,request.questions());
        return Map.of("id",id,"status","DRAFT");
    }

    @PutMapping("/{id}")
    @Transactional
    public Map<String,Object> update(@PathVariable UUID id,@Valid @RequestBody Draft request,JwtAuthenticationToken auth) throws Exception {
        validate(request);
        UUID scope=access.scope(auth);
        subscriptions.requireActive(scope);
        access.lockDraft(id,scope);
        db.update("UPDATE contests SET slug=?,title=?,description=?,instructions=?,starts_at=?,ends_at=?,attempt_duration_seconds=?,max_participants=?,randomize_questions=?,randomize_options=?,proctoring_policy=?::jsonb WHERE id=?",request.slug(),request.title(),text(request.description()),text(request.instructions()),Timestamp.from(request.startsAt()),Timestamp.from(request.endsAt()),request.attemptDurationSeconds(),request.maxParticipants(),Boolean.TRUE.equals(request.randomizeQuestions()),Boolean.TRUE.equals(request.randomizeOptions()),policy(request),id);
        db.update("DELETE FROM contest_problems WHERE contest_id=?",id);
        bind(id,scope,request.questions());
        return Map.of("id",id,"status","DRAFT");
    }

    @PostMapping("/{id}/publish")
    @Transactional
    public Map<String,Object> publish(@PathVariable UUID id,JwtAuthenticationToken auth) {
        UUID scope=access.scope(auth);
        subscriptions.requireActive(scope);
        access.lockDraft(id,scope);
        int changed=db.update("""
            UPDATE contests SET status='SCHEDULED',version=version+1 WHERE id=? AND status='DRAFT' AND starts_at>now()
            AND EXISTS(SELECT 1 FROM contest_problems WHERE contest_id=?) AND EXISTS(SELECT 1 FROM contest_invitations WHERE contest_id=? AND expires_at>=starts_at)
            """,id,id,id);
        if(changed==0) throw new ResponseStatusException(HttpStatus.CONFLICT,"Choose questions, valid invitations and a future start time");
        return Map.of("id",id,"status","SCHEDULED");
    }

    @PostMapping("/{id}/cancel")
    @Transactional
    public Map<String,Object> cancel(@PathVariable UUID id,JwtAuthenticationToken auth) {
        int changed=db.update("UPDATE contests SET status='CANCELLED',version=version+1 WHERE id=? AND visibility='PRIVATE' AND workspace_id IS NOT DISTINCT FROM ?::uuid AND status IN ('DRAFT','SCHEDULED')",id,access.scope(auth));
        if(changed==0) throw unavailable();
        return Map.of("id",id,"status","CANCELLED");
    }

    @PostMapping("/{id}/release-results")
    @Transactional
    public Map<String,Object> release(@PathVariable UUID id,JwtAuthenticationToken auth) {
        Map<String,Object> contest=access.owned(id,access.scope(auth),true);
        if(!"ENDED".equals(contest.get("status")))throw new ResponseStatusException(HttpStatus.CONFLICT,"Assessment has not ended");
        int changed=db.update("""
            UPDATE contests c SET results_released=true WHERE c.id=? AND (NOT coalesce((c.proctoring_policy->>'reviewRequired')::boolean,false) OR NOT EXISTS(
                SELECT 1 FROM proctoring_events e JOIN proctoring_sessions ps ON ps.id=e.session_id JOIN contest_attempts a ON a.id=ps.attempt_id WHERE a.contest_id=c.id AND e.review_status IN ('PENDING','CLARIFICATION') AND e.event_type NOT IN ('INITIAL_PHOTO','SCHEDULED_PHOTO','RECONNECTED')))
            """,id);
        if(changed==0)throw new ResponseStatusException(HttpStatus.CONFLICT,"Complete the required monitoring review before releasing results");
        return Map.of("resultsReleased",true);
    }

    @PostMapping("/{id}/duplicate")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public Map<String,Object> duplicate(@PathVariable UUID id,JwtAuthenticationToken auth) {
        subscriptions.reserveContest(access.scope(auth));
        UUID newId=UUID.randomUUID();
        int changed=db.update("""
            INSERT INTO contests(id,slug,title,description,instructions,starts_at,ends_at,format,scoring_policy_json,created_by,workspace_id,visibility,attempt_duration_seconds,max_participants,randomize_questions,randomize_options,proctoring_policy)
            SELECT ?,left(slug,120)||'-'||left(?::text,8),left(title,155)||' copy',description,instructions,now()+interval '1 day',now()+interval '1 day'+(ends_at-starts_at),format,scoring_policy_json,created_by,workspace_id,visibility,attempt_duration_seconds,max_participants,randomize_questions,randomize_options,proctoring_policy
            FROM contests WHERE id=? AND visibility='PRIVATE' AND workspace_id IS NOT DISTINCT FROM ?::uuid
            """,newId,newId,id,access.scope(auth));
        if(changed==0) throw unavailable();
        db.update("INSERT INTO contest_problems(contest_id,position,problem_revision_id,points,negative_points,partial_scoring,is_optional) SELECT ?,position,problem_revision_id,points,negative_points,partial_scoring,is_optional FROM contest_problems WHERE contest_id=?",newId,id);
        return Map.of("id",newId,"status","DRAFT");
    }


    private void bind(UUID id,UUID scope,List<Selection> questions) {
        if(questions==null) return;
        if(questions.stream().map(Selection::problemId).distinct().count()!=questions.size()) throw new IllegalArgumentException("Duplicate questions");
        int position=0;
        for(Selection question:questions) {
            Map<String,Object> selected=db.queryForList("""
                SELECT p.current_revision_id,p.question_type,r.negative_marks,r.partial_scoring FROM problems p JOIN problem_revisions r ON r.id=p.current_revision_id WHERE p.id=? AND p.status='PUBLISHED'
                AND (p.workspace_id IS NULL AND p.visibility='PUBLIC' OR p.workspace_id IS NOT NULL AND p.workspace_id=?::uuid)
                """,question.problemId(),scope).stream().findFirst().orElseThrow(()->new ResponseStatusException(HttpStatus.BAD_REQUEST,"Question unavailable"));
            boolean mcq="MCQ".equals(selected.get("question_type"));
            int negative=mcq?(question.negativePoints()==null?((Number)selected.get("negative_marks")).intValue():question.negativePoints()):0;
            boolean partial=!mcq&&(question.partialScoring()==null?Boolean.TRUE.equals(selected.get("partial_scoring"))||"REPOSITORY".equals(selected.get("question_type")):question.partialScoring());
            db.update("INSERT INTO contest_problems(contest_id,position,problem_revision_id,points,negative_points,partial_scoring,is_optional) VALUES (?,?,?,?,?,?,?)",id,++position,selected.get("current_revision_id"),question.points(),negative,partial,Boolean.TRUE.equals(question.isOptional()));
        }
    }

    private static void validate(Draft request) {
        if(!request.slug().matches("[a-z0-9]+(?:-[a-z0-9]+)*") || !request.endsAt().isAfter(request.startsAt())
            || java.time.Duration.between(request.startsAt(),request.endsAt()).getSeconds()<request.attemptDurationSeconds()) throw new IllegalArgumentException("Invalid contest schedule or duration");
    }
    private String policy(Draft request) throws Exception {ProctoringPolicy policy=request.proctoring()==null?ProctoringPolicy.defaults():request.proctoring();policy.validate();return db.queryForObject("SELECT mandatory_proctoring_policy(?::jsonb)::text",String.class,json.writeValueAsString(policy));}
    private static String text(String value) { return value==null?"":value; }
    private static ResponseStatusException unavailable() { return new ResponseStatusException(HttpStatus.NOT_FOUND,"Private contest unavailable"); }
}
