package org.bhantar.contest.contests;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bhantar.contest.tenancy.SubscriptionService;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class AttemptService {
    public static final int CONTEST_SEAT_LIMIT = 20;
    private final JdbcTemplate db;
    private final SubscriptionService subscriptions;

    public AttemptService(JdbcTemplate db,SubscriptionService subscriptions) { this.db = db;this.subscriptions=subscriptions; }

    @Transactional
    public Map<String,Object> start(UUID contest, UUID user, boolean consent) {
        // Serialize a user's attempts across contests and admission within each contest.
        db.queryForObject("SELECT id FROM users WHERE id=? FOR UPDATE",UUID.class,user);
        List<Map<String,Object>> contests = db.queryForList("""
            SELECT c.id,c.visibility,c.max_participants,c.proctoring_policy::text AS policy,c.attempt_duration_seconds,c.workspace_id
            FROM contests c JOIN registrations r ON r.contest_id=c.id AND r.user_id=? AND r.status='ACTIVE'
            WHERE c.id=? AND c.status IN ('SCHEDULED','RUNNING') AND now()>=c.starts_at AND now()<c.ends_at
            AND (c.visibility='PUBLIC' OR EXISTS(SELECT 1 FROM contest_invitations i WHERE i.contest_id=c.id AND i.user_id=r.user_id AND i.accepted_at IS NOT NULL))
            FOR UPDATE OF c
            """, user, contest);
        if (contests.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Assessment unavailable");
        expireContest(contest);
        db.update("DELETE FROM active_seat_leases l USING contest_attempts a WHERE l.attempt_id=a.id AND l.user_id=? AND (l.lease_until<=now() OR a.status<>'ACTIVE')",user);
        Map<String,Object> config = contests.get(0);
        List<Map<String,Object>> existing = db.queryForList("SELECT id,status,expires_at,started_at FROM contest_attempts WHERE contest_id=? AND user_id=?",contest,user);
        UUID attempt = existing.isEmpty()?null:(UUID)existing.get(0).get("id");
        boolean monitoring=Boolean.TRUE.equals(db.queryForObject("SELECT coalesce((proctoring_policy->>'camera')::boolean,false) OR coalesce((proctoring_policy->>'tabSwitch')::boolean,false) OR coalesce((proctoring_policy->>'fullscreen')::boolean,false) FROM contests WHERE id=?",Boolean.class,contest));
        if(monitoring&&!consent&&(attempt==null||!Boolean.TRUE.equals(db.queryForObject("SELECT proctoring_consented_at IS NOT NULL FROM contest_attempts WHERE id=?",Boolean.class,attempt))))throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Assessment monitoring consent is required");
        if (!existing.isEmpty() && "ACTIVE".equals(existing.get(0).get("status"))
                && !subscriptions.existingAttemptAllowed((UUID)config.get("workspace_id"),(java.sql.Timestamp)existing.get(0).get("started_at")))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,"This assessment is no longer available under the workspace subscription");
        if (!existing.isEmpty() && !"ACTIVE".equals(existing.get(0).get("status")))
            return view(contest,user);
        List<UUID> leases = db.queryForList("SELECT attempt_id FROM active_seat_leases WHERE user_id=?",UUID.class,user);
        if (!leases.isEmpty() && !leases.get(0).equals(attempt))
            throw new ResponseStatusException(HttpStatus.CONFLICT,"You already have an active attempt in another contest");
        if (leases.isEmpty()&&attempt==null) {
            UUID workspace=(UUID)config.get("workspace_id");
            int limit=workspace==null?CONTEST_SEAT_LIMIT:subscriptions.contestantLimit(workspace);
            int occupied=workspace==null
                ?db.queryForObject("SELECT count(*) FROM active_seat_leases l JOIN contest_attempts a ON a.id=l.attempt_id WHERE a.contest_id=? AND l.lease_until>now()",Integer.class,contest)
                :db.queryForObject("SELECT count(*) FROM active_seat_leases l JOIN contest_attempts a ON a.id=l.attempt_id JOIN contests c ON c.id=a.contest_id WHERE c.workspace_id=? AND a.status='ACTIVE' AND l.lease_until>now()",Integer.class,workspace);
            if(occupied>=limit)return Map.of("status","WAITING","limit",limit);
        }
        if (attempt==null) {
            Number capacity = (Number)config.get("max_participants");
            if (capacity!=null && db.queryForObject("SELECT count(*) FROM contest_attempts WHERE contest_id=?",Integer.class,contest)>=capacity.intValue())
                return Map.of("status","FULL","limit",capacity.intValue());
            if(config.get("workspace_id")!=null)subscriptions.reserveAttempt((UUID)config.get("workspace_id"));
            attempt=UUID.randomUUID();
            db.update("""
                INSERT INTO contest_attempts(id,contest_id,user_id,expires_at)
                SELECT ?,id,?,CASE WHEN attempt_duration_seconds IS NULL THEN ends_at ELSE least(ends_at,now()+make_interval(secs=>attempt_duration_seconds)) END FROM contests WHERE id=?
                """,attempt,user,contest);
        }
        db.update("""
            INSERT INTO active_seat_leases(user_id,attempt_id,lease_until)
            SELECT user_id,id,least(expires_at,now()+interval '90 seconds') FROM contest_attempts WHERE id=?
            ON CONFLICT(user_id) DO UPDATE SET lease_until=excluded.lease_until
            """,attempt);
        if(monitoring&&consent)db.update("UPDATE contest_attempts SET proctoring_consented_at=coalesce(proctoring_consented_at,now()) WHERE id=?",attempt);
        return view(contest,user);
    }

    @Transactional
    public Map<String,Object> heartbeat(UUID contest, UUID user) {
        lockContest(contest);
        expireContest(contest);
        UUID attempt = requireActive(contest,user);
        db.update("UPDATE active_seat_leases l SET lease_until=least(a.expires_at,now()+interval '90 seconds') FROM contest_attempts a WHERE l.attempt_id=a.id AND a.id=?",attempt);
        return view(contest,user);
    }

    @Transactional
    public Map<String,Object> finish(UUID contest, UUID user) {
        lockContest(contest);
        expireContest(contest);
        Map<String,Object> current = view(contest,user);
        if (!"ACTIVE".equals(current.get("status")) && !"RECONNECT".equals(current.get("status"))) return current;
        UUID attempt=(UUID)current.get("attemptId");
        db.update("UPDATE contest_attempts SET status='SUBMITTED',completed_at=now() WHERE id=? AND status='ACTIVE'",attempt);
        db.update("UPDATE proctoring_sessions SET closed_at=now() WHERE attempt_id=? AND closed_at IS NULL",attempt);
        db.update("UPDATE ai_requests SET status='CANCELLED',completed_at=now(),error_code='ATTEMPT_ENDED' WHERE status='QUEUED' AND workspace_id IN(SELECT id FROM contestant_workspaces WHERE attempt_id=?)",attempt);
        db.update("DELETE FROM active_seat_leases WHERE attempt_id=?",attempt);
        return view(contest,user);
    }

    public Map<String,Object> view(UUID contest, UUID user) {
        return db.queryForList("""
            SELECT a.id AS "attemptId",a.contest_id AS "contestId",a.started_at AS "startedAt",a.expires_at AS "expiresAt",(a.proctoring_consented_at IS NOT NULL) AS consented,
            CASE WHEN a.status='ACTIVE' AND (a.expires_at<=now() OR c.ends_at<=now()) THEN 'EXPIRED'
                 WHEN a.status='ACTIVE' AND (l.lease_until IS NULL OR l.lease_until<=now()) THEN 'RECONNECT' ELSE a.status END AS status
            FROM contest_attempts a JOIN contests c ON c.id=a.contest_id LEFT JOIN active_seat_leases l ON l.attempt_id=a.id
            WHERE a.contest_id=? AND a.user_id=?
            """,contest,user).stream().findFirst().orElse(Map.of("status","NOT_STARTED"));
    }

    public UUID requireActive(UUID contest, UUID user) {
        return db.queryForList("""
            SELECT a.id,a.started_at,c.workspace_id FROM contest_attempts a JOIN active_seat_leases l ON l.attempt_id=a.id
            JOIN contests c ON c.id=a.contest_id JOIN users u ON u.id=a.user_id
            WHERE a.contest_id=? AND a.user_id=? AND a.status='ACTIVE' AND a.expires_at>now() AND l.lease_until>now()
            AND c.status IN ('SCHEDULED','RUNNING') AND now()>=c.starts_at AND now()<c.ends_at AND u.status='ACTIVE'
            FOR UPDATE OF a,l
            """,contest,user).stream().findFirst()
            .filter(row->subscriptions.existingAttemptAllowed((UUID)row.get("workspace_id"),(java.sql.Timestamp)row.get("started_at")))
            .map(row->(UUID)row.get("id"))
            .orElseThrow(()->new ResponseStatusException(HttpStatus.FORBIDDEN,"Start or reconnect to your active assessment first"));
    }

    @Transactional
    public void expire() { expireContest(null); }

    private void lockContest(UUID contest) {
        db.queryForList("SELECT id FROM contests WHERE id=? FOR UPDATE",UUID.class,contest);
    }

    private void expireContest(UUID contest) {
        db.update("""
            UPDATE contest_attempts a SET status='EXPIRED',completed_at=now() FROM contests c,users u
            WHERE a.contest_id=c.id AND a.user_id=u.id AND a.status='ACTIVE'
            AND (?::uuid IS NULL OR a.contest_id=?::uuid)
            AND (a.expires_at<=now() OR c.ends_at<=now() OR c.status IN ('CANCELLED','ARCHIVED','ENDED') OR u.status<>'ACTIVE')
            """,contest,contest);
        db.update("DELETE FROM active_seat_leases l USING contest_attempts a WHERE a.id=l.attempt_id AND (?::uuid IS NULL OR a.contest_id=?::uuid) AND (l.lease_until<=now() OR a.status<>'ACTIVE')",contest,contest);
    }
}
