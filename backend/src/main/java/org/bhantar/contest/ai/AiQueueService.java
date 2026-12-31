package org.bhantar.contest.ai;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import jakarta.annotation.PreDestroy;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class AiQueueService {
    private final JdbcTemplate db;
    private final TransactionTemplate transactions;
    private final List<AiProvider> providers;
    private final ExecutorService executor=Executors.newFixedThreadPool(4);
    private final Semaphore slots=new Semaphore(4);

    public AiQueueService(JdbcTemplate db,TransactionTemplate transactions,List<AiProvider> providers){this.db=db;this.transactions=transactions;this.providers=providers;}
    public boolean configured(String provider){return providers.stream().anyMatch(candidate->candidate.supports(provider)&&candidate.configured(provider));}
    private AiProvider provider(String key){return providers.stream().filter(candidate->candidate.supports(key)).findFirst().orElseThrow();}
    private record Dispatch(UUID request,UUID lease,UUID log,int number,String question,String context,AiProvider.Configuration config) {}

    @Scheduled(fixedDelay=500)
    public void tick(){
        if(!slots.tryAcquire())return;
        Dispatch dispatch;
        try{dispatch=transactions.execute(status->claim());}
        catch(RuntimeException ex){slots.release();throw ex;}
        if(dispatch==null){slots.release();return;}
        executor.execute(()->{try{execute(dispatch);}finally{slots.release();}});
    }

    private Dispatch claim(){
        Map<String,Object> settings=db.queryForMap("SELECT * FROM ai_settings WHERE singleton FOR UPDATE");
        db.update("""
            UPDATE ai_requests r SET status='CANCELLED',completed_at=now(),error_code='ATTEMPT_ENDED'
            FROM contestant_workspaces w JOIN contest_attempts a ON a.id=w.attempt_id JOIN contests c ON c.id=a.contest_id JOIN users u ON u.id=a.user_id
            WHERE r.workspace_id=w.id AND r.status='QUEUED' AND (a.status<>'ACTIVE' OR a.expires_at<=now() OR c.ends_at<=now() OR c.status NOT IN ('SCHEDULED','RUNNING') OR u.status<>'ACTIVE')
            """);
        db.update("""
            UPDATE ai_requests r SET status='CANCELLED',completed_at=now(),error_code='PRACTICE_UNAVAILABLE'
            FROM contestant_workspaces w JOIN users u ON u.id=w.practice_user_id JOIN problem_revisions pr ON pr.id=w.revision_id JOIN problems p ON p.id=pr.problem_id
            WHERE r.workspace_id=w.id AND r.status='QUEUED' AND (u.status<>'ACTIVE' OR u.email_verified_at IS NULL OR p.visibility<>'PUBLIC' OR p.status<>'PUBLISHED' OR p.workspace_id IS NOT NULL)
            """);
        db.update("""
            UPDATE ai_dispatches d SET finished_at=now(),error_code='DISPATCH_LEASE_EXPIRED'
            FROM ai_requests r WHERE d.request_id=r.id AND d.attempt_number=r.dispatch_attempts AND d.finished_at IS NULL AND r.status='ACTIVE' AND r.lease_until<=now()
            """);
        db.update("""
            UPDATE ai_requests SET status=CASE WHEN dispatch_attempts>=3 THEN 'FAILED' ELSE 'QUEUED' END,
            available_at=now()+interval '4 seconds',lease_token=NULL,lease_until=NULL,response_text='',error_code='DISPATCH_LEASE_EXPIRED',
            completed_at=CASE WHEN dispatch_attempts>=3 THEN now() ELSE NULL END WHERE status='ACTIVE' AND lease_until<=now()
            """);
        String provider=(String)settings.get("provider");
        if(!configured(provider)){
            db.update("UPDATE ai_requests SET status='FAILED',completed_at=now(),error_code='PROVIDER_NOT_CONFIGURED' WHERE status='QUEUED'");
            return null;
        }
        int rpm=number(settings,"requests_per_minute");
        Boolean eligible=db.queryForObject("""
            SELECT (SELECT provider_blocked_until<=now() FROM ai_settings WHERE singleton)
                AND (SELECT count(*) FROM ai_dispatches WHERE dispatched_at>now()-interval '60 seconds')<?
                AND NOT EXISTS(SELECT 1 FROM ai_dispatches WHERE dispatched_at>now()-make_interval(secs=>60.0/?))
            """,Boolean.class,rpm,rpm);
        if(!Boolean.TRUE.equals(eligible))return null;
        List<Map<String,Object>> queued=db.queryForList("""
            SELECT r.id,r.question,r.context_text,r.dispatch_attempts FROM ai_requests r
            JOIN contestant_workspaces w ON w.id=r.workspace_id LEFT JOIN contest_attempts a ON a.id=w.attempt_id LEFT JOIN contests c ON c.id=a.contest_id
            JOIN users u ON u.id=r.user_id JOIN problem_revisions pr ON pr.id=w.revision_id JOIN problems p ON p.id=pr.problem_id
            WHERE r.status='QUEUED' AND r.available_at<=now() AND u.status='ACTIVE' AND u.email_verified_at IS NOT NULL AND ((a.status='ACTIVE' AND a.expires_at>now() AND c.ends_at>now()) OR (w.practice_user_id=r.user_id AND p.visibility='PUBLIC' AND p.status='PUBLISHED' AND p.workspace_id IS NULL))
            ORDER BY r.available_at,r.created_at,r.id FOR UPDATE OF r SKIP LOCKED LIMIT 1
            """);
        if(queued.isEmpty())return null;
        Map<String,Object> row=queued.get(0);
        UUID request=(UUID)row.get("id"),lease=UUID.randomUUID(),log=UUID.randomUUID();
        int number=number(row,"dispatch_attempts")+1,timeout=number(settings,"timeout_seconds");
        String question=(String)row.get("question"),context=(String)row.get("context_text");
        boolean general=AiQuestionRouter.generalContext(context)||(!AiQuestionRouter.repositoryContext(context)&&AiQuestionRouter.generalQuestion(question));
        if(general&&!AiQuestionRouter.generalContext(context))context=AiQuestionRouter.GENERAL_PREFIX+"QUESTION (DATA)\n"+question;
        boolean inventory=AiHintGuard.inventoryQuestion(question);
        int output=Math.min(number(settings,"max_output_tokens"),number>1?1024:general||inventory?768:512);
        int reasoning=general||number>1?0:Math.min(number(settings,"reasoning_budget"),Math.min(128,output/3));
        AiProvider.Configuration config=new AiProvider.Configuration(provider,(String)settings.get("model"),Math.min(.2,((Number)settings.get("temperature")).doubleValue()),output,reasoning,timeout,number>1);
        db.update("UPDATE ai_requests SET status='ACTIVE',dispatch_attempts=?,lease_token=?,lease_until=now()+make_interval(secs=>?),response_text='',error_code=NULL WHERE id=?",number,lease,timeout+30,request);
        db.update("INSERT INTO ai_dispatches(id,request_id,attempt_number,provider,model) VALUES (?,?,?,?,?)",log,request,number,config.provider(),config.model());
        return new Dispatch(request,lease,log,number,question,context,config);
    }

    private void execute(Dispatch dispatch){
        AiProvider.Completion completion=null;
        AiProvider.Failure failure=null;
        try{
            completion=provider(dispatch.config().provider()).complete(dispatch.config(),dispatch.context(),partial->{});
            if(!AiAnswerQuality.acceptable(completion.text(),completion.finishReason(),AiQuestionRouter.generalContext(dispatch.context())))
                failure=new AiProvider.Failure("INCOMPLETE_ANSWER",200,true,0);
            else completion=new AiProvider.Completion(AiAnswerQuality.clean(completion.text()),completion.promptTokens(),completion.outputTokens(),completion.finishReason());
        }
        catch(AiProvider.Failure ex){failure=ex;}
        catch(RuntimeException ex){failure=new AiProvider.Failure("PROVIDER_FAILURE",0,true,0);}
        AiProvider.Completion response=completion;AiProvider.Failure error=failure;
        transactions.executeWithoutResult(status->complete(dispatch,response,error));
    }

    private void complete(Dispatch d,AiProvider.Completion response,AiProvider.Failure failure){
        // Use the same lock order as dispatch so 429 cooldowns and rolling rates
        // apply to every backend instance even when calls overlap.
        db.queryForObject("SELECT singleton FROM ai_settings WHERE singleton FOR UPDATE",Boolean.class);
        if(failure!=null&&failure.httpStatus()==429) db.update("UPDATE ai_settings SET provider_blocked_until=greatest(provider_blocked_until,now()+make_interval(secs=>?)) WHERE singleton",Math.max(12,failure.retryAfterSeconds()));
        db.update("UPDATE ai_dispatches SET finished_at=now(),http_status=?,error_code=?,prompt_tokens=?,output_tokens=? WHERE id=? AND finished_at IS NULL",failure==null?200:failure.httpStatus(),failure==null?null:failure.code(),response==null?0:response.promptTokens(),response==null?0:response.outputTokens(),d.log());
        Boolean active=db.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM ai_requests r JOIN contestant_workspaces w ON w.id=r.workspace_id LEFT JOIN contest_attempts a ON a.id=w.attempt_id LEFT JOIN contests c ON c.id=a.contest_id
              JOIN users u ON u.id=r.user_id JOIN problem_revisions pr ON pr.id=w.revision_id JOIN problems p ON p.id=pr.problem_id
              WHERE r.id=? AND r.lease_token=? AND r.status='ACTIVE' AND r.lease_until>now() AND u.status='ACTIVE' AND u.email_verified_at IS NOT NULL
              AND ((a.status='ACTIVE' AND a.expires_at>now() AND c.ends_at>now()) OR (w.practice_user_id=r.user_id AND p.visibility='PUBLIC' AND p.status='PUBLISHED' AND p.workspace_id IS NULL)))
            """,Boolean.class,d.request(),d.lease());
        if(!Boolean.TRUE.equals(active)){
            db.update("UPDATE ai_requests SET status='CANCELLED',completed_at=now(),lease_token=NULL,lease_until=NULL,response_text='',error_code='ATTEMPT_ENDED' WHERE id=? AND lease_token=? AND status='ACTIVE'",d.request(),d.lease());return;
        }
        if(failure==null){
            db.update("UPDATE ai_requests SET status='COMPLETED',response_text=?,prompt_tokens=?,output_tokens=?,completed_at=now(),lease_token=NULL,lease_until=NULL,error_code=NULL WHERE id=? AND lease_token=?",AiHintGuard.safe(d.question(),response.text(),!AiQuestionRouter.generalContext(d.context())),response.promptTokens(),response.outputTokens(),d.request(),d.lease());
        } else if(failure.retryable()&&d.number()<3){
            long delay=Math.max((1L<<d.number())*2,failure.retryAfterSeconds());
            db.update("UPDATE ai_requests SET status='QUEUED',available_at=now()+make_interval(secs=>?),error_code=?,response_text='',lease_token=NULL,lease_until=NULL WHERE id=? AND lease_token=?",delay,failure.code(),d.request(),d.lease());
        } else {
            db.update("UPDATE ai_requests SET status='FAILED',error_code=?,completed_at=now(),response_text='',lease_token=NULL,lease_until=NULL WHERE id=? AND lease_token=?",failure.code(),d.request(),d.lease());
        }
    }
    private static int number(Map<String,Object> row,String key){return ((Number)row.get(key)).intValue();}
    @PreDestroy void stop(){executor.shutdownNow();}
}
