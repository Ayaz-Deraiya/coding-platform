package org.bhantar.contest.analytics;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class ContestAnalyticsService {
    private final JdbcTemplate db;
    public ContestAnalyticsService(JdbcTemplate db){this.db=db;}

    public Map<String,Object> overview(UUID contest){
        Map<String,Object> totals=db.queryForMap("""
            SELECT (SELECT count(*) FROM contest_invitations i WHERE i.contest_id=c.id) AS invited,
                   (SELECT count(*) FROM contest_attempts a WHERE a.contest_id=c.id) AS started,
                   (SELECT count(*) FROM contest_attempts a JOIN active_seat_leases l ON l.attempt_id=a.id WHERE a.contest_id=c.id AND a.status='ACTIVE' AND a.expires_at>now() AND l.lease_until>now()) AS active,
                   (SELECT count(*) FROM contest_attempts a WHERE a.contest_id=c.id AND a.status='SUBMITTED') AS completed,
                   (SELECT count(*) FROM submissions s WHERE s.contest_id=c.id AND s.state='FINISHED') AS completed_submissions,
                   (SELECT round(avg(coalesce(s.points,0)),2) FROM contest_attempts a LEFT JOIN standings s ON s.contest_id=a.contest_id AND s.user_id=a.user_id WHERE a.contest_id=c.id AND a.status IN ('SUBMITTED','EXPIRED')) AS average_score,
                   (SELECT max(coalesce(s.points,0)) FROM contest_attempts a LEFT JOIN standings s ON s.contest_id=a.contest_id AND s.user_id=a.user_id WHERE a.contest_id=c.id) AS highest_score,
                   (SELECT coalesce(sum(points),0) FROM contest_problems WHERE contest_id=c.id) AS total_marks,
                   (SELECT count(*) FROM ai_requests r JOIN contestant_workspaces w ON w.id=r.workspace_id JOIN contest_attempts a ON a.id=w.attempt_id WHERE a.contest_id=c.id AND (r.status<>'CANCELLED' OR r.dispatch_attempts>0)) AS ai_requests,
                   c.title,c.status,c.results_released
            FROM contests c WHERE c.id=?
            """,contest);
        long invited=((Number)totals.get("invited")).longValue(),started=((Number)totals.get("started")).longValue();
        totals.put("completion_rate",invited==0?0:100.0*((Number)totals.get("completed")).longValue()/invited);
        totals.put("average_ai_requests",started==0?0:((Number)totals.get("ai_requests")).doubleValue()/started);
        totals.put("questions",db.queryForList("""
            SELECT p.id,p.slug,p.question_type,cp.points,cp.position,cp.is_optional,
            CASE WHEN p.question_type='MCQ' THEN (SELECT count(*) FROM mcq_contest_answers WHERE contest_id=cp.contest_id AND problem_revision_id=cp.problem_revision_id)
                ELSE (SELECT count(DISTINCT user_id) FROM submissions WHERE contest_id=cp.contest_id AND problem_revision_id=cp.problem_revision_id AND state='FINISHED') END AS completed,
            CASE WHEN p.question_type='MCQ' THEN (SELECT count(*) FROM mcq_contest_answers WHERE contest_id=cp.contest_id AND problem_revision_id=cp.problem_revision_id AND is_correct)
                ELSE (SELECT count(DISTINCT user_id) FROM submissions WHERE contest_id=cp.contest_id AND problem_revision_id=cp.problem_revision_id AND verdict='ACCEPTED') END AS solved,
            (SELECT round(100.0*sum((j.result_json->>'passedTests')::numeric)/nullif(sum((j.result_json->>'totalTests')::numeric),0),2)
                FROM submissions s JOIN judge_attempts j ON j.submission_id=s.id AND j.attempt_no=s.current_attempt_no WHERE s.contest_id=cp.contest_id AND s.problem_revision_id=cp.problem_revision_id AND s.state='FINISHED' AND s.verdict<>'INFRA_FAILURE') AS testcase_success_rate
            FROM contest_problems cp JOIN problem_revisions r ON r.id=cp.problem_revision_id JOIN problems p ON p.id=r.problem_id WHERE cp.contest_id=? ORDER BY cp.position
            """,contest));
        return totals;
    }

    public List<Map<String,Object>> participants(UUID contest,int offset,int limit){
        return db.queryForList("""
            SELECT i.id AS invitation_id,i.email,coalesce(nullif(i.display_name,''),u.handle,i.email) AS name,i.user_id,a.id AS attempt_id,
                CASE WHEN a.id IS NULL THEN CASE WHEN i.accepted_at IS NULL THEN 'INVITED' ELSE 'REGISTERED' END
                WHEN a.status='ACTIVE' AND a.expires_at<=now() THEN 'EXPIRED'
                WHEN a.status='ACTIVE' AND (l.lease_until IS NULL OR l.lease_until<=now()) THEN 'DISCONNECTED' ELSE a.status END AS assessment_status,
                a.completed_at AS submission_time,coalesce(s.points,0) AS total_marks,coalesce(mcq.points,0) AS mcq_marks,coalesce(coding.dsa_points,0) AS dsa_marks,coalesce(coding.repository_points,0) AS repository_marks,
                coalesce(events.tab_count,0) AS tab_switch_count,coalesce(events.tab_duration,0) AS tab_absence_ms,
                coalesce(metrics.face_absence_count,0) AS face_absence_count,coalesce(metrics.face_absence_ms,0) AS face_absence_ms,coalesce(metrics.mismatch_count,0) AS mismatch_count,coalesce(metrics.multiple_face_count,0) AS multiple_face_count,
                coalesce(metrics.monitored_ms,0) AS monitored_ms,coalesce(metrics.unmonitored_ms,0) AS unmonitored_ms,
                CASE WHEN coalesce((c.proctoring_policy->>'camera')::boolean,false) AND coalesce((c.proctoring_policy->>'facePresence')::boolean,false) AND metrics.monitored_ms>=10000
                   THEN round((coalesce((c.proctoring_policy->>'availabilityWeight')::numeric,40)*metrics.available_ms + coalesce((c.proctoring_policy->>'singleFaceWeight')::numeric,35)*metrics.single_face_ms + coalesce((c.proctoring_policy->>'usableWeight')::numeric,25)*metrics.usable_ms)/nullif(metrics.monitored_ms+metrics.unmonitored_ms,0))::int ELSE NULL END AS camera_confidence_score,
                coalesce(ai.used,0) AS ai_requests_used,
                CASE WHEN NOT(coalesce((c.proctoring_policy->>'camera')::boolean,false) OR coalesce((c.proctoring_policy->>'tabSwitch')::boolean,false) OR coalesce((c.proctoring_policy->>'fullscreen')::boolean,false)) THEN 'NOT_CONFIGURED'
                    WHEN a.id IS NULL THEN 'NOT_STARTED' WHEN sessions.session_count=0 THEN 'MONITORING_UNAVAILABLE' WHEN events.pending>0 THEN 'PENDING_REVIEW' ELSE 'REVIEWED_OR_NO_INCIDENTS' END AS review_status,
                (a.status='ACTIVE' AND (sessions.latest_heartbeat IS NULL OR sessions.latest_heartbeat<now()-interval '45 seconds') AND (coalesce((c.proctoring_policy->>'camera')::boolean,false) OR coalesce((c.proctoring_policy->>'tabSwitch')::boolean,false) OR coalesce((c.proctoring_policy->>'fullscreen')::boolean,false))) AS heartbeat_missing,
                coalesce(sessions.sequence_gaps,0) AS sequence_gaps,coalesce(sessions.invalid_signatures,0) AS invalid_signatures
            FROM contest_invitations i JOIN contests c ON c.id=i.contest_id LEFT JOIN users u ON u.id=i.user_id
            LEFT JOIN contest_attempts a ON a.contest_id=c.id AND a.user_id=i.user_id LEFT JOIN active_seat_leases l ON l.attempt_id=a.id
            LEFT JOIN standings s ON s.contest_id=c.id AND s.user_id=i.user_id
            LEFT JOIN LATERAL(SELECT sum(CASE WHEN m.is_correct THEN cp.points ELSE -cp.negative_points END) AS points FROM mcq_contest_answers m JOIN contest_problems cp ON cp.contest_id=m.contest_id AND cp.problem_revision_id=m.problem_revision_id WHERE m.contest_id=c.id AND m.user_id=i.user_id) mcq ON true
            LEFT JOIN LATERAL(SELECT sum(points) FILTER(WHERE question_type='CODING') AS dsa_points,sum(points) FILTER(WHERE question_type='REPOSITORY') AS repository_points FROM (
                SELECT p.question_type,max(CASE WHEN sub.verdict='ACCEPTED' THEN cp.points WHEN cp.partial_scoring AND sub.verdict<>'INFRA_FAILURE' THEN floor(cp.points*(j.result_json->>'passedTests')::numeric/nullif((j.result_json->>'totalTests')::numeric,0)) ELSE 0 END) AS points
                FROM submissions sub JOIN contest_problems cp ON cp.contest_id=sub.contest_id AND cp.problem_revision_id=sub.problem_revision_id JOIN problem_revisions r ON r.id=cp.problem_revision_id JOIN problems p ON p.id=r.problem_id LEFT JOIN judge_attempts j ON j.submission_id=sub.id AND j.attempt_no=sub.current_attempt_no
                WHERE sub.contest_id=c.id AND sub.user_id=i.user_id AND sub.state='FINISHED' GROUP BY p.question_type,cp.problem_revision_id) scored) coding ON true
            LEFT JOIN LATERAL(SELECT count(*) FILTER(WHERE e.event_type='TAB_HIDDEN') AS tab_count,sum(e.duration_ms) FILTER(WHERE e.event_type='TAB_HIDDEN') AS tab_duration,
                count(*) FILTER(WHERE e.review_status='PENDING' AND e.event_type NOT IN ('INITIAL_PHOTO','SCHEDULED_PHOTO','RECONNECTED')) AS pending
                FROM proctoring_events e JOIN proctoring_sessions ps ON ps.id=e.session_id WHERE ps.attempt_id=a.id) events ON true
            LEFT JOIN LATERAL(SELECT sum(m.available_ms) AS available_ms,sum(m.single_face_ms) AS single_face_ms,sum(m.usable_ms) AS usable_ms,sum(m.monitored_ms) AS monitored_ms,sum(m.unmonitored_ms) AS unmonitored_ms,sum(m.face_absence_ms) AS face_absence_ms,sum(m.face_absence_count) AS face_absence_count,sum(m.mismatch_count) AS mismatch_count,sum(m.multiple_face_count) AS multiple_face_count
                FROM (SELECT DISTINCT ON(pm.session_id) pm.* FROM proctoring_metrics pm JOIN proctoring_sessions ps ON ps.id=pm.session_id WHERE ps.attempt_id=a.id ORDER BY pm.session_id,pm.reported_at DESC,pm.id DESC) m) metrics ON true
            LEFT JOIN LATERAL(SELECT count(*) AS session_count,max(last_heartbeat) AS latest_heartbeat,sum(sequence_gaps) AS sequence_gaps,sum(invalid_signatures) AS invalid_signatures FROM proctoring_sessions WHERE attempt_id=a.id) sessions ON true
            LEFT JOIN LATERAL(SELECT count(*) AS used FROM ai_requests r JOIN contestant_workspaces w ON w.id=r.workspace_id WHERE w.attempt_id=a.id AND (r.status<>'CANCELLED' OR r.dispatch_attempts>0)) ai ON true
            WHERE c.id=? ORDER BY i.created_at,i.id LIMIT ? OFFSET ?
            """,contest,limit,offset);
    }

    public Map<String,Object> detail(UUID contest,UUID attempt,int offset,int limit){
        Map<String,Object> info=db.queryForMap("SELECT a.id,a.user_id,u.handle,a.status,a.started_at,a.expires_at,a.completed_at,c.proctoring_policy::text AS policy FROM contest_attempts a JOIN users u ON u.id=a.user_id JOIN contests c ON c.id=a.contest_id WHERE a.id=? AND a.contest_id=?",attempt,contest);
        info.put("events",db.queryForList("SELECT e.id,e.event_type,e.started_at,e.ended_at,e.duration_ms,e.confidence,e.image_quality,e.reason,e.review_status,e.sequence,ps.id AS session_id FROM proctoring_events e JOIN proctoring_sessions ps ON ps.id=e.session_id WHERE ps.attempt_id=? ORDER BY e.started_at,e.id LIMIT ? OFFSET ?",attempt,limit,offset));
        info.put("metrics",db.queryForList("SELECT m.* FROM proctoring_metrics m JOIN proctoring_sessions ps ON ps.id=m.session_id WHERE ps.attempt_id=? ORDER BY reported_at DESC LIMIT 500",attempt));
        info.put("photos",db.queryForList("SELECT p.id,p.event_id,p.kind,p.created_at,p.expires_at FROM proctoring_photos p WHERE p.attempt_id=? AND p.expires_at>now() ORDER BY p.created_at,p.id LIMIT 500",attempt));
        info.put("sessions",db.queryForList("SELECT id,started_at,expires_at,closed_at,last_heartbeat,last_sequence,sequence_gaps,invalid_signatures FROM proctoring_sessions WHERE attempt_id=? ORDER BY started_at",attempt));
        info.put("submissions",db.queryForList("SELECT s.id,p.slug,s.language_profile,s.state,s.verdict,s.submitted_at,(j.result_json->>'passedTests')::int AS passed_tests,(j.result_json->>'totalTests')::int AS total_tests FROM submissions s JOIN problem_revisions r ON r.id=s.problem_revision_id JOIN problems p ON p.id=r.problem_id LEFT JOIN judge_attempts j ON j.submission_id=s.id AND j.attempt_no=s.current_attempt_no WHERE s.contest_attempt_id=? ORDER BY s.submitted_at DESC LIMIT 100",attempt));
        info.put("ai_requests",db.queryForList("SELECT r.id,r.question,r.status,r.response_text,r.error_code,r.dispatch_attempts,r.prompt_tokens,r.output_tokens,r.created_at FROM ai_requests r JOIN contestant_workspaces w ON w.id=r.workspace_id WHERE w.attempt_id=? ORDER BY r.created_at DESC LIMIT 100",attempt));
        info.put("repository_changes",db.queryForList("SELECT c.workspace_id,c.version,c.path,c.operation,c.changed_at,p.slug FROM repository_changes c JOIN contestant_workspaces w ON w.id=c.workspace_id JOIN problem_revisions r ON r.id=w.revision_id JOIN problems p ON p.id=r.problem_id WHERE w.attempt_id=? ORDER BY c.changed_at DESC LIMIT 500",attempt));
        return info;
    }
}
