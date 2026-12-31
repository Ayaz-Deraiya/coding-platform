package org.bhantar.contest.ai;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.bhantar.contest.contests.AttemptService;
import org.bhantar.contest.tenancy.SubscriptionService;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/ai")
public class AiController {
    private static final int HINTS_PER_MINUTE=3;
    private final JdbcTemplate db;
    private final AttemptService attempts;
    private final AiContextService contexts;
    private final AiQueueService queue;
    private final SubscriptionService subscriptions;

    public AiController(JdbcTemplate db,AttemptService attempts,AiContextService contexts,AiQueueService queue,SubscriptionService subscriptions){
        this.db=db;this.attempts=attempts;this.contexts=contexts;this.queue=queue;this.subscriptions=subscriptions;
    }
    public record Ask(@NotNull UUID workspaceId,@NotBlank @Size(max=2000) String question,@Size(max=240) String openedFile,@Size(max=2000) String selectedCode) {}

    @PostMapping("/requests")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> ask(@Valid @RequestBody Ask request,@RequestHeader("Idempotency-Key") UUID key,JwtAuthenticationToken auth) throws Exception {
        UUID user=UUID.fromString(auth.getName());
        Map<String,Object> scope=workspace(request.workspaceId(),user);
        if(scope.get("contest_id")!=null)attempts.requireActive((UUID)scope.get("contest_id"),user);
        db.queryForObject("SELECT id FROM users WHERE id=? FOR UPDATE",UUID.class,user);
        String requestIdentity=request.workspaceId()+"\u0000"+request.question();
        if(request.openedFile()!=null||request.selectedCode()!=null)requestIdentity+="\u0000"+request.openedFile()+"\u0000"+request.selectedCode();
        String hash=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(requestIdentity.getBytes(StandardCharsets.UTF_8)));
        List<Map<String,Object>> existing=db.queryForList("SELECT id,request_hash FROM ai_requests WHERE user_id=? AND idempotency_key=?",user,key);
        if(!existing.isEmpty()){
            if(!hash.equals(existing.get(0).get("request_hash")))throw new ResponseStatusException(HttpStatus.CONFLICT,"Idempotency key reused");
            return status((UUID)existing.get(0).get("id"),auth);
        }
        Map<String,Object> settings=db.queryForMap("SELECT provider,context_tokens,contestant_allowance FROM ai_settings WHERE singleton");
        if(!Boolean.TRUE.equals(scope.get("ai_enabled")))throw new ResponseStatusException(HttpStatus.FORBIDDEN,"AI assistance is disabled for this question");
        if(Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM ai_requests WHERE user_id=? AND status IN ('QUEUED','ACTIVE'))",Boolean.class,user)))throw new ResponseStatusException(HttpStatus.CONFLICT,"You already have an outstanding AI request");
        Map<String,Object> rate=hintRate(user,scope);
        if(((Number)rate.get("remaining")).intValue()==0)throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,"Your next hint becomes available in "+rate.get("resetInSeconds")+" seconds");
        if(scope.get("attempt_id")!=null&&assessmentRemaining(scope)==0)throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,"AI hint allowance for this assessment is exhausted");
        String question=AiContextService.redact(request.question());
        UUID id=UUID.randomUUID();
        boolean general=AiQuestionRouter.generalQuestion(question,scope);
        String localAnswer=AiHintGuard.directAnswerRequested(question)?AiHintGuard.redirect():general?AiProgrammingKnowledge.answer(question,(String)scope.get("framework")):contexts.exactAnswer(request.workspaceId(),scope,question,request.openedFile());
        if(localAnswer!=null){
            chargeWorkspaceAi(scope);
            db.update("INSERT INTO ai_requests(id,workspace_id,user_id,idempotency_key,request_hash,question,context_text,status,response_text,completed_at) VALUES (?,?,?,?,?,?,?,'COMPLETED',?,now())",id,request.workspaceId(),user,key,hash,question,general?AiQuestionRouter.GENERAL_PREFIX:AiQuestionRouter.REPOSITORY_PREFIX,localAnswer);
            return status(id,auth);
        }
        if(!queue.configured((String)settings.get("provider")))throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"AI provider is currently unavailable. You can continue working.");
        String context=contexts.build(request.workspaceId(),scope,question,request.openedFile(),request.selectedCode(),((Number)settings.get("context_tokens")).intValue());
        chargeWorkspaceAi(scope);
        db.update("INSERT INTO ai_requests(id,workspace_id,user_id,idempotency_key,request_hash,question,context_text) VALUES (?,?,?,?,?,?,?)",id,request.workspaceId(),user,key,hash,question,context);
        return status(id,auth);
    }

    @GetMapping("/requests/{id}")
    public Map<String,Object> status(@PathVariable UUID id,JwtAuthenticationToken auth){
        UUID user=UUID.fromString(auth.getName());
        return db.queryForList("""
            SELECT r.id,r.workspace_id,r.question,r.status,r.response_text,r.error_code,r.dispatch_attempts,r.created_at,r.completed_at,
                CASE WHEN r.context_text LIKE 'MODE: REPOSITORY_GUIDANCE%' THEN true WHEN r.context_text LIKE 'MODE: GENERAL_PROGRAMMING%' THEN false ELSE NULL END AS repository_mode,
                CASE WHEN r.status='QUEUED' THEN 1+(SELECT count(*) FROM ai_requests prior WHERE prior.status='QUEUED' AND (prior.available_at,prior.created_at,prior.id)<(r.available_at,r.created_at,r.id)) ELSE 0 END AS queue_position,
                CASE WHEN r.status='QUEUED' THEN ceil(greatest(0,extract(epoch FROM greatest(now(),r.available_at,s.provider_blocked_until,coalesce((SELECT max(dispatched_at)+make_interval(secs=>60.0/s.requests_per_minute) FROM ai_dispatches),now()))-now())) + (SELECT count(*) FROM ai_requests prior WHERE prior.status='QUEUED' AND (prior.available_at,prior.created_at,prior.id)<(r.available_at,r.created_at,r.id))*60.0/s.requests_per_minute)::int ELSE 0 END AS estimated_wait_seconds
            FROM ai_requests r CROSS JOIN ai_settings s WHERE r.id=? AND r.user_id=?
            """,id,user).stream().findFirst().map(AiController::guarded).orElseThrow(AiController::unavailable);
    }

    @DeleteMapping("/requests/{id}")
    public Map<String,Object> cancel(@PathVariable UUID id,JwtAuthenticationToken auth){
        UUID user=UUID.fromString(auth.getName());
        int changed=db.update("UPDATE ai_requests SET status='CANCELLED',completed_at=now(),error_code='USER_CANCELLED' WHERE id=? AND user_id=? AND status='QUEUED'",id,user);
        Map<String,Object> result=status(id,auth);
        if(changed==0&&!"CANCELLED".equals(result.get("status")))throw new ResponseStatusException(HttpStatus.CONFLICT,"Only queued requests can be cancelled");
        return result;
    }

    @GetMapping("/workspaces/{id}")
    public Map<String,Object> history(@PathVariable UUID id,JwtAuthenticationToken auth){
        UUID user=UUID.fromString(auth.getName());
        Map<String,Object> scope=workspace(id,user);
        List<Map<String,Object>> history=db.queryForList("SELECT id,question,status,response_text,error_code,created_at,completed_at,CASE WHEN context_text LIKE 'MODE: REPOSITORY_GUIDANCE%' THEN true WHEN context_text LIKE 'MODE: GENERAL_PROGRAMMING%' THEN false ELSE NULL END AS repository_mode FROM ai_requests WHERE workspace_id=? AND user_id=? ORDER BY created_at DESC LIMIT 100",id,user);
        Map<String,Object> result=new java.util.LinkedHashMap<>(hintRate(user,scope));
        result.put("enabled",scope.get("ai_enabled"));result.put("requests",history.stream().map(AiController::guarded).toList());
        result.put("hasPending",Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM ai_requests WHERE user_id=? AND status IN ('QUEUED','ACTIVE'))",Boolean.class,user)));
        if(scope.get("attempt_id")!=null)result.put("assessmentRemaining",assessmentRemaining(scope));
        return result;
    }

    private Map<String,Object> hintRate(UUID user,Map<String,Object> scope){
        int allowance=Math.min(HINTS_PER_MINUTE,Math.max(1,((Number)scope.get("ai_request_allowance")).intValue()));
        var recent=db.queryForMap("""
            SELECT count(*) AS used,coalesce(ceil(extract(epoch FROM min(created_at)+interval '60 seconds'-now()))::int,0) AS reset_in_seconds
            FROM ai_requests WHERE user_id=? AND created_at>now()-interval '60 seconds' AND (status<>'CANCELLED' OR dispatch_attempts>0)
            """,user);
        int used=((Number)recent.get("used")).intValue();
        return Map.of("allowance",allowance,"used",used,"remaining",Math.max(0,allowance-used),"resetInSeconds",Math.max(0,((Number)recent.get("reset_in_seconds")).intValue()));
    }

    private int assessmentRemaining(Map<String,Object> scope){
        int limit=db.queryForObject("SELECT contestant_allowance FROM ai_settings WHERE singleton",Integer.class);
        int used=db.queryForObject("SELECT count(*) FROM ai_requests r JOIN contestant_workspaces w ON w.id=r.workspace_id WHERE w.attempt_id=? AND (r.status<>'CANCELLED' OR r.dispatch_attempts>0)",Integer.class,scope.get("attempt_id"));
        return Math.max(0,limit-used);
    }

    private static Map<String,Object> guarded(Map<String,Object> row){
        Boolean repositoryMode=(Boolean)row.remove("repository_mode");
        row.put("response_text","COMPLETED".equals(row.get("status"))?AiHintGuard.safe((String)row.get("question"),(String)row.get("response_text"),repositoryMode!=null?repositoryMode:!AiQuestionRouter.generalQuestion((String)row.get("question"))):"");
        return row;
    }

    private Map<String,Object> workspace(UUID id,UUID user){
        return db.queryForList("""
            SELECT a.id AS attempt_id,a.contest_id,p.workspace_id,w.revision_id,w.framework,t.repository_name,coalesce(a.user_id,w.practice_user_id) AS user_id,t.ai_enabled,t.ai_request_allowance,f.editable_paths::text AS editable_paths,f.restricted_paths::text AS restricted_paths,r.statement_md
            FROM contestant_workspaces w LEFT JOIN contest_attempts a ON a.id=w.attempt_id JOIN repository_templates t ON t.revision_id=w.revision_id JOIN repository_framework_templates f ON f.revision_id=w.revision_id AND f.framework=w.framework JOIN problem_revisions r ON r.id=w.revision_id JOIN problems p ON p.id=r.problem_id
            WHERE w.id=? AND (a.user_id=? OR (w.practice_user_id=? AND p.workspace_id IS NULL AND p.visibility='PUBLIC' AND p.status='PUBLISHED'))
            """,id,user,user).stream().findFirst().orElseThrow(AiController::unavailable);
    }
    private void chargeWorkspaceAi(Map<String,Object> scope) {
            UUID workspace=(UUID)scope.get("workspace_id");
            if(workspace==null)return;
            if(scope.get("attempt_id")!=null)subscriptions.reserveAssessmentAiRequest(workspace);
            else subscriptions.reserveAiRequest(workspace);
    }
    private static ResponseStatusException unavailable(){return new ResponseStatusException(HttpStatus.NOT_FOUND,"AI request or workspace unavailable");}
}
