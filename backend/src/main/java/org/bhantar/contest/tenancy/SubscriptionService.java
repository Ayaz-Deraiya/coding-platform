package org.bhantar.contest.tenancy;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class SubscriptionService {
    private final JdbcTemplate db;
    private final ObjectMapper json;

    public SubscriptionService(JdbcTemplate db, ObjectMapper json) {
        this.db = db;
        this.json = json;
    }

    public List<Map<String,Object>> publicPlans() {
        return db.queryForList("""
            SELECT plan_key,display_name,monthly_price_inr,contestant_limit,candidate_attempt_limit,
                   ai_request_limit,storage_limit_bytes,validity_days,contest_limit
            FROM subscription_plans WHERE public_listing AND enabled
            ORDER BY CASE plan_key WHEN 'TRIAL' THEN 0 WHEN 'STARTER' THEN 1 WHEN 'GROWTH' THEN 2
                WHEN 'BUSINESS' THEN 3 ELSE 4 END
            """);
    }

    public List<Map<String,Object>> allPlans() {
        return db.queryForList("SELECT * FROM subscription_plans ORDER BY plan_key");
    }

    public Map<String,Object> mine(UUID workspace) {
        return db.queryForList("""
            SELECT s.id,s.plan_key,p.display_name,s.status,s.starts_at,s.expires_at,
                   coalesce(s.custom_price_inr,p.monthly_price_inr) AS price_inr,
                   s.contestant_limit,s.candidate_attempt_limit,s.ai_request_limit,s.storage_limit_bytes,
                   s.additional_candidate_attempts,s.additional_ai_requests,
                   s.contests_used,p.contest_limit,
                   coalesce(u.candidate_attempts_used,0) AS candidate_attempts_used,
                   coalesce(u.ai_requests_used,0) AS ai_requests_used
            FROM workspace_subscriptions s JOIN subscription_plans p ON p.plan_key=s.plan_key
            LEFT JOIN subscription_usage u ON u.subscription_id=s.id
            WHERE s.workspace_id=?
            """, workspace).stream().findFirst().orElse(Map.of("status","UNASSIGNED"));
    }

    public List<Map<String,Object>> workspaces() {
        return db.queryForList("""
            SELECT w.id AS workspace_id,w.owner_id,u.handle,u.email,s.id AS subscription_id,
                   s.plan_key,p.display_name AS plan_name,s.status,s.starts_at,s.expires_at,
                   coalesce(s.custom_price_inr,p.monthly_price_inr) AS price_inr,
                   s.contestant_limit,s.candidate_attempt_limit,s.ai_request_limit,s.storage_limit_bytes,
                   s.additional_candidate_attempts,s.additional_ai_requests,
                   s.contests_used,p.contest_limit,
                   coalesce(usage.candidate_attempts_used,0) AS candidate_attempts_used,
                   coalesce(usage.ai_requests_used,0) AS ai_requests_used
            FROM contest_maker_workspaces w JOIN users u ON u.id=w.owner_id
            LEFT JOIN workspace_subscriptions s ON s.workspace_id=w.id
            LEFT JOIN subscription_plans p ON p.plan_key=s.plan_key
            LEFT JOIN subscription_usage usage ON usage.subscription_id=s.id
            ORDER BY u.handle,w.id
            """);
    }

    public List<Map<String,Object>> accounts() {
        return db.queryForList("""
            SELECT u.id AS owner_id,u.handle,u.email,w.id AS workspace_id,s.id AS subscription_id,
                   s.plan_key,p.display_name AS plan_name,s.status,s.starts_at,s.expires_at,
                   coalesce(s.custom_price_inr,p.monthly_price_inr) AS price_inr,
                   s.contestant_limit,s.candidate_attempt_limit,s.ai_request_limit,s.storage_limit_bytes,
                   s.additional_candidate_attempts,s.additional_ai_requests,
                   s.contests_used,p.contest_limit,
                   coalesce(usage.candidate_attempts_used,0) AS candidate_attempts_used,
                   coalesce(usage.ai_requests_used,0) AS ai_requests_used
            FROM users u
            LEFT JOIN contest_maker_workspaces w ON w.owner_id=u.id
            LEFT JOIN workspace_subscriptions s ON s.workspace_id=w.id
            LEFT JOIN subscription_plans p ON p.plan_key=s.plan_key
            LEFT JOIN subscription_usage usage ON usage.subscription_id=s.id
            WHERE u.status='ACTIVE'
              AND NOT EXISTS (SELECT 1 FROM user_roles r WHERE r.user_id=u.id AND r.role_key='SUPER_ADMIN')
            ORDER BY lower(u.handle),u.id
            """);
    }

    public Map<String,Object> accountDetails(UUID ownerId) {
        Map<String,Object> account=db.queryForList("""
            SELECT u.id AS owner_id,u.handle,u.email
            FROM users u
            WHERE u.id=? AND u.status='ACTIVE'
              AND NOT EXISTS (SELECT 1 FROM user_roles r WHERE r.user_id=u.id AND r.role_key='SUPER_ADMIN')
            """,ownerId).stream().findFirst()
            .orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"Account unavailable"));
        List<Map<String,Object>> rows=db.queryForList(
            "SELECT id,owner_id FROM contest_maker_workspaces WHERE owner_id=?",ownerId);
        if(rows.isEmpty())return Map.of("account",account,"workspace",Map.of(),
            "subscription",Map.of("status","UNASSIGNED"),
            "history",Map.of("modifications",List.of(),"payments",List.of()));
        UUID workspace=(UUID)rows.getFirst().get("id");
        return Map.of("account",account,"workspace",rows.getFirst(),
            "subscription",mine(workspace),"history",history(workspace));
    }

    public Map<String,Object> history(UUID workspace) {
        requireWorkspace(workspace);
        return Map.of(
            "modifications",db.queryForList("""
                SELECT m.id,m.actor_id,u.handle AS actor_handle,m.previous_values,m.updated_values,m.reason,m.created_at
                FROM subscription_modifications m LEFT JOIN users u ON u.id=m.actor_id
                WHERE m.workspace_id=? ORDER BY m.created_at DESC,m.id DESC LIMIT 100
                """,workspace),
            "payments",db.queryForList("""
                SELECT p.id,p.actor_id,u.handle AS actor_handle,p.amount_inr,p.transaction_reference,
                       p.received_at,p.notes,p.created_at
                FROM subscription_payments p JOIN users u ON u.id=p.actor_id
                WHERE p.workspace_id=? ORDER BY p.received_at DESC,p.id DESC LIMIT 100
                """,workspace));
    }

    public List<Map<String,Object>> planHistory(String planKey) {
        return db.queryForList("""
            SELECT m.id,m.actor_id,u.handle AS actor_handle,m.previous_values,m.updated_values,m.reason,m.created_at
            FROM subscription_plan_modifications m JOIN users u ON u.id=m.actor_id
            WHERE m.plan_key=? ORDER BY m.created_at DESC,m.id DESC LIMIT 100
            """,planKey);
    }

    @Transactional
    public Map<String,Object> assign(UUID workspace, UUID actor, Assignment request) throws Exception {
        lockWorkspace(workspace);
        Map<String,Object> plan=db.queryForList("""
            SELECT plan_key,monthly_price_inr,contestant_limit,candidate_attempt_limit,
                   ai_request_limit,storage_limit_bytes,validity_days
            FROM subscription_plans WHERE plan_key=? AND enabled FOR SHARE
            """,request.planKey()).stream().findFirst()
            .orElseThrow(()->new ResponseStatusException(HttpStatus.BAD_REQUEST,"Subscription plan is unavailable"));
        if (!List.of("TRIAL","ACTIVE","EXPIRED","SUSPENDED","REVOKED").contains(request.status())
                || ("TRIAL".equals(request.status()) && !"TRIAL".equals(request.planKey())))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Invalid subscription status for the selected plan");

        Instant start=request.startsAt()==null?Instant.now():request.startsAt();
        Instant end=request.expiresAt();
        if (end==null && plan.get("validity_days")!=null)
            end=start.plusSeconds(((Number)plan.get("validity_days")).longValue()*86400);
        if (end!=null && !end.isAfter(start))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Subscription expiration must be after its start");
        if("TRIAL".equals(request.planKey())&&end!=null
                &&end.isAfter(start.plusSeconds(((Number)plan.get("validity_days")).longValue()*86400)))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"A free trial cannot exceed the plan's validity period");

        BigDecimal price=request.customPriceInr()!=null?request.customPriceInr():(BigDecimal)plan.get("monthly_price_inr");
        Integer contestantLimit=request.contestantLimit()!=null?request.contestantLimit():(Integer)plan.get("contestant_limit");
        Integer attemptLimit=request.candidateAttemptLimit()!=null?request.candidateAttemptLimit():(Integer)plan.get("candidate_attempt_limit");
        Long aiLimit=request.aiRequestLimit()!=null?request.aiRequestLimit():((Number)plan.get("ai_request_limit")==null?null:((Number)plan.get("ai_request_limit")).longValue());
        Long storageLimit=request.storageLimitBytes()!=null?request.storageLimitBytes():((Number)plan.get("storage_limit_bytes")==null?null:((Number)plan.get("storage_limit_bytes")).longValue());
        int extraAttempts=request.additionalCandidateAttempts()==null?0:request.additionalCandidateAttempts();
        long extraAi=request.additionalAiRequests()==null?0:request.additionalAiRequests();

        Map<String,Object> previous=mine(workspace);
        UUID id=db.queryForList("SELECT id FROM workspace_subscriptions WHERE workspace_id=? FOR UPDATE",UUID.class,workspace)
            .stream().findFirst().orElseGet(UUID::randomUUID);
        db.update("""
            INSERT INTO workspace_subscriptions(id,workspace_id,plan_key,status,starts_at,expires_at,custom_price_inr,
                contestant_limit,candidate_attempt_limit,ai_request_limit,storage_limit_bytes,
                additional_candidate_attempts,additional_ai_requests,created_by,updated_by)
            VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
            ON CONFLICT(workspace_id) DO UPDATE SET plan_key=excluded.plan_key,status=excluded.status,
                starts_at=excluded.starts_at,expires_at=excluded.expires_at,custom_price_inr=excluded.custom_price_inr,
                contestant_limit=excluded.contestant_limit,candidate_attempt_limit=excluded.candidate_attempt_limit,
                ai_request_limit=excluded.ai_request_limit,storage_limit_bytes=excluded.storage_limit_bytes,
                additional_candidate_attempts=excluded.additional_candidate_attempts,
                additional_ai_requests=excluded.additional_ai_requests,
                contests_used=CASE WHEN workspace_subscriptions.plan_key='TRIAL' AND workspace_subscriptions.status='TRIAL'
                    AND workspace_subscriptions.expires_at>now() AND excluded.plan_key='TRIAL'
                    THEN workspace_subscriptions.contests_used ELSE 0 END,
                updated_by=excluded.updated_by,updated_at=now()
            """,id,workspace,request.planKey(),request.status(),Timestamp.from(start),end==null?null:Timestamp.from(end),
            price,contestantLimit,attemptLimit,aiLimit,storageLimit,extraAttempts,extraAi,actor,actor);
        db.update("""
            INSERT INTO subscription_usage(subscription_id) VALUES (?)
            ON CONFLICT(subscription_id) DO UPDATE SET candidate_attempts_used=0,ai_requests_used=0,updated_at=now()
            """,id);
        updateWorkspaceAccess(workspace,actor,request.status(),request.reason());
        Map<String,Object> updated=mine(workspace);
        db.update("""
            INSERT INTO subscription_modifications(id,subscription_id,workspace_id,actor_id,previous_values,updated_values,reason)
            VALUES (?,?,?, ?,?::jsonb,?::jsonb,?)
            """,UUID.randomUUID(),id,workspace,actor,json.writeValueAsString(previous),
            json.writeValueAsString(updated),request.reason());
        db.update("""
            INSERT INTO audit_events(id,actor_id,action,target_type,target_id,metadata_json)
            VALUES (?,?,?,'workspace_subscription',?,jsonb_build_object('planKey',?,'status',?,'reason',?))
            """,UUID.randomUUID(),actor,"SUBSCRIPTION_UPDATED",id,request.planKey(),request.status(),request.reason());
        if ("SUSPENDED".equals(request.status())||"REVOKED".equals(request.status())) terminateAttempts(workspace);
        return updated;
    }

    @Transactional
    public Map<String,Object> assignToAccount(UUID ownerId,UUID actor,Assignment request) throws Exception {
        if(db.queryForList("SELECT id FROM users WHERE id=? AND status='ACTIVE' FOR UPDATE",UUID.class,ownerId).isEmpty())
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Account unavailable");
        if(Boolean.TRUE.equals(db.queryForObject(
            "SELECT EXISTS(SELECT 1 FROM user_roles WHERE user_id=? AND role_key='SUPER_ADMIN')",Boolean.class,ownerId)))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,"The Super Admin account cannot receive a workspace subscription");
        UUID workspace=ensureAccountWorkspace(ownerId);
        assign(workspace,actor,request);
        return accountDetails(ownerId);
    }

    UUID ensureAccountWorkspace(UUID ownerId) {
        UUID workspace=db.queryForList("SELECT id FROM contest_maker_workspaces WHERE owner_id=? FOR UPDATE",UUID.class,ownerId)
            .stream().findFirst().orElseGet(()->{
                UUID created=UUID.randomUUID();
                db.update("INSERT INTO contest_maker_workspaces(id,owner_id) VALUES (?,?) ON CONFLICT(owner_id) DO NOTHING",created,ownerId);
                return db.queryForList("SELECT id FROM contest_maker_workspaces WHERE owner_id=? FOR UPDATE",UUID.class,ownerId)
                    .stream().findFirst().orElseThrow(()->new ResponseStatusException(HttpStatus.CONFLICT,"Workspace could not be created"));
            });
        db.update("""
            INSERT INTO workspace_memberships(workspace_id,user_id,membership_role)
            VALUES (?,?,'OWNER') ON CONFLICT DO NOTHING
            """,workspace,ownerId);
        return workspace;
    }

    void updateWorkspaceAccess(UUID workspace,UUID actor,String status,String reason) {
        UUID ownerId=db.queryForList("SELECT owner_id FROM contest_maker_workspaces WHERE id=?",UUID.class,workspace)
            .stream().findFirst().orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"Workspace unavailable"));
        if("SUSPENDED".equals(status)||"REVOKED".equals(status)) {
            int removed=db.update("DELETE FROM user_roles WHERE user_id=? AND role_key='PERSONAL_CONTEST_MAKER'",ownerId);
            if(removed==1)recordWorkspaceAccessAudit(actor,ownerId,workspace,"CONTEST_MAKER_REVOKED",reason);
            return;
        }
        db.update("""
            INSERT INTO workspace_memberships(workspace_id,user_id,membership_role)
            VALUES (?,?,'OWNER') ON CONFLICT DO NOTHING
            """,workspace,ownerId);
        int granted=db.update("""
            INSERT INTO user_roles(user_id,role_key) VALUES (?,'PERSONAL_CONTEST_MAKER')
            ON CONFLICT DO NOTHING
            """,ownerId);
        if(granted==1)recordWorkspaceAccessAudit(actor,ownerId,workspace,"CONTEST_MAKER_GRANTED",reason);
    }

    private void recordWorkspaceAccessAudit(UUID actor,UUID ownerId,UUID workspace,String action,String reason) {
        db.update("""
            INSERT INTO audit_events(id,actor_id,action,target_type,target_id,metadata_json)
            VALUES (?,?,?,'user',?,jsonb_build_object('workspaceId',?,'reason',?))
            """,UUID.randomUUID(),actor,action,ownerId,workspace,reason);
    }

    @Transactional
    public Map<String,Object> updatePlan(UUID actor, String planKey, PlanUpdate request) throws Exception {
        List<Map<String,Object>> before=db.queryForList("SELECT * FROM subscription_plans WHERE plan_key=? FOR UPDATE",planKey);
        if(before.isEmpty())throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Subscription plan unavailable");
        db.update("""
            UPDATE subscription_plans SET monthly_price_inr=?,contestant_limit=?,candidate_attempt_limit=?,
                ai_request_limit=?,storage_limit_bytes=?,validity_days=?,contest_limit=?,enabled=?,updated_at=now()
            WHERE plan_key=?
            """,request.monthlyPriceInr(),request.contestantLimit(),request.candidateAttemptLimit(),
            request.aiRequestLimit(),request.storageLimitBytes(),request.validityDays(),request.contestLimit(),
            request.enabled(),planKey);
        UUID planAuditTarget=UUID.nameUUIDFromBytes(("subscription-plan:"+planKey).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        Map<String,Object> after=db.queryForMap("SELECT * FROM subscription_plans WHERE plan_key=?",planKey);
        db.update("""
            INSERT INTO subscription_plan_modifications(id,plan_key,actor_id,previous_values,updated_values,reason)
            VALUES (?,?,?,?::jsonb,?::jsonb,?)
            """,UUID.randomUUID(),planKey,actor,json.writeValueAsString(before.getFirst()),
            json.writeValueAsString(after),request.reason());
        db.update("""
            INSERT INTO audit_events(id,actor_id,action,target_type,target_id,metadata_json)
            VALUES (?,?,?,'subscription_plan',?,jsonb_build_object('planKey',?,'reason',?))
            """,UUID.randomUUID(),actor,"SUBSCRIPTION_PLAN_UPDATED",planAuditTarget,planKey,request.reason());
        return Map.of("previous",before.getFirst(),"updated",after);
    }

    @Transactional
    public Map<String,Object> recordPayment(UUID workspace,UUID actor,Payment request) {
        requireWorkspace(workspace);
        UUID subscription=db.queryForList("SELECT id FROM workspace_subscriptions WHERE workspace_id=? FOR UPDATE",UUID.class,workspace)
            .stream().findFirst().orElseThrow(()->new ResponseStatusException(HttpStatus.CONFLICT,"Assign a subscription before recording payment"));
        UUID paymentId=UUID.randomUUID();
        db.update("""
            INSERT INTO subscription_payments(id,subscription_id,workspace_id,actor_id,amount_inr,transaction_reference,received_at,notes)
            VALUES (?,?,?,?,?,?,?,?)
            """,paymentId,subscription,workspace,actor,request.amountInr(),request.transactionReference(),
            Timestamp.from(request.receivedAt()),request.notes()==null?"":request.notes());
        db.update("""
            INSERT INTO audit_events(id,actor_id,action,target_type,target_id,metadata_json)
            VALUES (?,?,?,'subscription_payment',?,jsonb_build_object('amountInr',?,'reference',?))
            """,UUID.randomUUID(),actor,"SUBSCRIPTION_PAYMENT_RECORDED",paymentId,request.amountInr(),request.transactionReference());
        return Map.of("id",paymentId,"status","RECORDED");
    }

    @Transactional
    public void requireActive(UUID workspace) {
        if(workspace==null)return;
        Map<String,Object> current=db.queryForList("""
            SELECT id,status,starts_at,expires_at,contestant_limit,candidate_attempt_limit,ai_request_limit,
                   storage_limit_bytes,contests_used
            FROM workspace_subscriptions WHERE workspace_id=? FOR UPDATE
            """,workspace).stream().findFirst().orElseThrow(()->denied("No subscription is assigned to this workspace"));
        String status=(String)current.get("status");
        Timestamp starts=(Timestamp)current.get("starts_at");
        Timestamp expires=(Timestamp)current.get("expires_at");
        if(starts!=null&&starts.toInstant().isAfter(Instant.now()))
            throw denied("Subscription access starts on "+starts.toInstant());
        if(expires!=null && !expires.toInstant().isAfter(Instant.now()) && ("ACTIVE".equals(status)||"TRIAL".equals(status))){
            db.update("UPDATE workspace_subscriptions SET status='EXPIRED',updated_at=now() WHERE id=?",current.get("id"));
            status="EXPIRED";
        }
        if(!List.of("ACTIVE","TRIAL").contains(status))throw denied("Subscription is "+status.toLowerCase()+"; contact the business team to restore access");
        if(expires!=null&&!expires.toInstant().isAfter(Instant.now()))throw denied("Subscription has expired; contact the business team to restore access");
    }

    @Transactional
    public void reserveContest(UUID workspace) {
        requireActive(workspace);
        Map<String,Object> row=db.queryForMap("""
            SELECT s.id,s.plan_key,s.contests_used,p.contest_limit
            FROM workspace_subscriptions s JOIN subscription_plans p ON p.plan_key=s.plan_key
            WHERE s.workspace_id=? FOR UPDATE OF s
            """,workspace);
        Integer limit=(Integer)row.get("contest_limit");
        int used=((Number)row.get("contests_used")).intValue();
        if(limit!=null&&used>=limit)throw denied("The contest limit for this subscription has been reached");
        db.update("UPDATE workspace_subscriptions SET contests_used=contests_used+1,updated_at=now() WHERE id=?",row.get("id"));
    }

    @Transactional
    public int contestantLimit(UUID workspace) {
        requireActive(workspace);
        Integer limit=db.queryForList("SELECT contestant_limit FROM workspace_subscriptions WHERE workspace_id=?",workspace)
            .stream().findFirst().map(row->(Integer)row.get("contestant_limit")).orElse(null);
        return limit==null?Integer.MAX_VALUE:limit;
    }

    @Transactional
    public void reserveAttempt(UUID workspace) {
        requireActive(workspace);
        Map<String,Object> row=db.queryForMap("""
            SELECT s.id,s.candidate_attempt_limit,s.additional_candidate_attempts,u.candidate_attempts_used
            FROM workspace_subscriptions s JOIN subscription_usage u ON u.subscription_id=s.id
            WHERE s.workspace_id=? FOR UPDATE OF s,u
            """,workspace);
        Integer limit=(Integer)row.get("candidate_attempt_limit");
        int used=((Number)row.get("candidate_attempts_used")).intValue();
        int credits=((Number)row.get("additional_candidate_attempts")).intValue();
        if(limit!=null&&used>=limit&&used-limit>=credits)throw denied("The candidate attempt limit for this subscription has been reached");
        db.update("UPDATE subscription_usage SET candidate_attempts_used=candidate_attempts_used+1,updated_at=now() WHERE subscription_id=?",row.get("id"));
    }

    @Transactional
    public void reserveAiRequest(UUID workspace) {
        if(workspace==null)return;
        requireActive(workspace);
        incrementAiUsage(workspace);
    }

    @Transactional
    public void reserveAssessmentAiRequest(UUID workspace) {
        if(workspace==null)return;
        Map<String,Object> row=db.queryForList("SELECT status FROM workspace_subscriptions WHERE workspace_id=? FOR UPDATE",workspace)
            .stream().findFirst().orElseThrow(()->denied("No subscription is assigned to this workspace"));
        if(List.of("SUSPENDED","REVOKED").contains(row.get("status")))
            throw denied("Subscription access is suspended or revoked");
        incrementAiUsage(workspace);
    }

    private void incrementAiUsage(UUID workspace) {
        Map<String,Object> row=db.queryForMap("""
            SELECT s.id,s.ai_request_limit,s.additional_ai_requests,u.ai_requests_used
            FROM workspace_subscriptions s JOIN subscription_usage u ON u.subscription_id=s.id
            WHERE s.workspace_id=? FOR UPDATE OF s,u
            """,workspace);
        Long limit=row.get("ai_request_limit")==null?null:((Number)row.get("ai_request_limit")).longValue();
        long used=((Number)row.get("ai_requests_used")).longValue();
        long credits=((Number)row.get("additional_ai_requests")).longValue();
        if(limit!=null&&used>=limit&&used-limit>=credits)throw denied("The AI request limit for this subscription has been reached");
        db.update("UPDATE subscription_usage SET ai_requests_used=ai_requests_used+1,updated_at=now() WHERE subscription_id=?",row.get("id"));
    }

    @Transactional
    public void requireStorage(UUID workspace,long additionalBytes) {
        if(workspace==null)return;
        requireActive(workspace);
        checkStorage(workspace,additionalBytes);
    }

    @Transactional
    public void reserveAssessmentStorage(UUID workspace,long additionalBytes) {
        if(workspace==null)return;
        Map<String,Object> row=db.queryForList("SELECT status FROM workspace_subscriptions WHERE workspace_id=? FOR UPDATE",workspace)
            .stream().findFirst().orElseThrow(()->denied("No subscription is assigned to this workspace"));
        if(List.of("SUSPENDED","REVOKED").contains(row.get("status")))
            throw denied("Subscription access is suspended or revoked");
        checkStorage(workspace,additionalBytes);
    }

    private void checkStorage(UUID workspace,long additionalBytes) {
        Long limit=db.queryForList("SELECT storage_limit_bytes AS limit_bytes FROM workspace_subscriptions WHERE workspace_id=?",workspace)
            .stream().findFirst().map(row->(Long)row.get("limit_bytes")).orElse(null);
        if(limit==null)return;
        long used=db.queryForObject("""
            SELECT coalesce((SELECT sum(byte_size) FROM test_bundles WHERE workspace_id=?),0)
                 + coalesce((SELECT sum(pg_column_size(t.files_json)) FROM repository_templates t
                    JOIN problem_revisions r ON r.id=t.revision_id JOIN problems p ON p.id=r.problem_id
                    WHERE p.workspace_id=?),0)
                 + coalesce((SELECT sum(pg_column_size(r.statement_md)) FROM problem_revisions r
                    JOIN problems p ON p.id=r.problem_id WHERE p.workspace_id=?),0)
                 + coalesce((SELECT sum(byte_size) FROM proctoring_photos p
                    JOIN contest_attempts a ON a.id=p.attempt_id JOIN contests c ON c.id=a.contest_id
                    WHERE c.workspace_id=? AND p.expires_at>now()),0)
            """,Long.class,workspace,workspace,workspace,workspace);
        if(additionalBytes<0||used>limit||additionalBytes>limit-used)throw denied("The storage limit for this subscription would be exceeded");
    }

    @Transactional(readOnly=true)
    public boolean existingAttemptAllowed(UUID workspace,Timestamp startedAt) {
        if(workspace==null)return true;
        List<Map<String,Object>> rows=db.queryForList("SELECT status,expires_at FROM workspace_subscriptions WHERE workspace_id=?",workspace);
        if(rows.isEmpty())return false;
        Map<String,Object> row=rows.getFirst();
        String status=(String)row.get("status");
        Timestamp expires=(Timestamp)row.get("expires_at");
        if("ACTIVE".equals(status)||"TRIAL".equals(status))
            return expires==null||startedAt.before(expires);
        if("EXPIRED".equals(status))return expires!=null&&startedAt.before(expires);
        return false;
    }

    @Scheduled(fixedDelay=60000)
    @Transactional
    public void markExpired() throws Exception {
        List<Map<String,Object>> due=db.queryForList("""
            SELECT id,workspace_id,plan_key,status,starts_at,expires_at
            FROM workspace_subscriptions
            WHERE status IN ('ACTIVE','TRIAL') AND expires_at IS NOT NULL AND expires_at<=now()
            FOR UPDATE SKIP LOCKED
            """);
        for(Map<String,Object> row:due) {
            UUID id=(UUID)row.get("id"),workspace=(UUID)row.get("workspace_id");
            db.update("UPDATE workspace_subscriptions SET status='EXPIRED',updated_at=now() WHERE id=?",id);
            Map<String,Object> updated=mine(workspace);
            db.update("""
                INSERT INTO subscription_modifications(id,subscription_id,workspace_id,actor_id,previous_values,updated_values,reason)
                VALUES (?,?,?,NULL,?::jsonb,?::jsonb,'Subscription expired automatically')
                """,UUID.randomUUID(),id,workspace,json.writeValueAsString(row),json.writeValueAsString(updated));
            db.update("""
                INSERT INTO audit_events(id,actor_id,action,target_type,target_id,metadata_json)
                VALUES (?,NULL,'SUBSCRIPTION_EXPIRED','workspace_subscription',?,jsonb_build_object('planKey',?))
                """,UUID.randomUUID(),id,row.get("plan_key"));
        }
    }

    private void terminateAttempts(UUID workspace) {
        db.update("""
            UPDATE contest_attempts a SET status='EXPIRED',completed_at=now()
            FROM contests c WHERE a.contest_id=c.id AND c.workspace_id=? AND a.status='ACTIVE'
            """,workspace);
        db.update("""
            UPDATE proctoring_sessions ps SET closed_at=now()
            FROM contest_attempts a JOIN contests c ON c.id=a.contest_id
            WHERE ps.attempt_id=a.id AND c.workspace_id=? AND ps.closed_at IS NULL
            """,workspace);
        db.update("DELETE FROM active_seat_leases l USING contest_attempts a,contests c WHERE l.attempt_id=a.id AND a.contest_id=c.id AND c.workspace_id=?",workspace);
        db.update("""
            UPDATE ai_requests r SET status='CANCELLED',completed_at=now(),error_code='SUBSCRIPTION_REVOKED'
            FROM contestant_workspaces w,contest_attempts a,contests c
            WHERE r.workspace_id=w.id AND w.attempt_id=a.id AND a.contest_id=c.id AND c.workspace_id=? AND r.status IN ('QUEUED','ACTIVE')
            """,workspace);
    }

    private void requireWorkspace(UUID workspace) {
        if(db.queryForList("SELECT id FROM contest_maker_workspaces WHERE id=?",UUID.class,workspace).isEmpty())
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Workspace unavailable");
    }

    private void lockWorkspace(UUID workspace) {
        if(db.queryForList("SELECT id FROM contest_maker_workspaces WHERE id=? FOR UPDATE",UUID.class,workspace).isEmpty())
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Workspace unavailable");
    }

    private static ResponseStatusException denied(String message) {
        return new ResponseStatusException(HttpStatus.FORBIDDEN,message);
    }

    public record Assignment(String planKey,String status,Instant startsAt,Instant expiresAt,BigDecimal customPriceInr,
        Integer contestantLimit,Integer candidateAttemptLimit,Long aiRequestLimit,Long storageLimitBytes,
        Integer additionalCandidateAttempts,Long additionalAiRequests,String reason) {}
    public record PlanUpdate(BigDecimal monthlyPriceInr,Integer contestantLimit,Integer candidateAttemptLimit,
        Long aiRequestLimit,Long storageLimitBytes,Integer validityDays,Integer contestLimit,Boolean enabled,String reason) {}
    public record Payment(BigDecimal amountInr,String transactionReference,Instant receivedAt,String notes) {}
}
