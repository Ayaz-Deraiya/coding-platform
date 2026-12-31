package org.bhantar.contest.interview;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import jakarta.annotation.PreDestroy;
import org.bhantar.contest.ai.AiProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class InterviewContextSummarizer {
    private static final Logger LOG = LoggerFactory.getLogger(InterviewContextSummarizer.class);
    private static final int MAX_ATTEMPTS = 3;
    private final JdbcTemplate db;
    private final DynamicInterviewAiService ai;
    private final ExecutorService executor = new ThreadPoolExecutor(2,2,0,TimeUnit.MILLISECONDS,
        new ArrayBlockingQueue<>(20),Thread.ofPlatform().daemon().name("interview-memory-",1).factory(),
        new ThreadPoolExecutor.AbortPolicy());

    public InterviewContextSummarizer(JdbcTemplate db, DynamicInterviewAiService ai) {
        this.db = db;
        this.ai = ai;
    }

    public void queueIfNeeded(UUID sessionId, Map<String, Object> invitation, List<Map<String, Object>> turns) {
        if (turns.isEmpty() || unsummarizedCharacters(turns, invitation) < summaryThreshold(invitation)) return;
        int queued = db.update("""
            UPDATE interview_sessions SET context_summary_status='PENDING',context_summary_retry_at=now()
            WHERE id=? AND status='ACTIVE' AND context_summary_status IN ('IDLE','READY','FAILED')
              AND context_summary_attempts<3 AND coalesce(context_summary_retry_at,now())<=now()
            """, sessionId);
        if (queued > 0) dispatch(sessionId, invitation, turns);
    }

    @Scheduled(initialDelay = 10000, fixedDelay = 5000)
    public void recoverPendingSummaries() {
        db.update("""
            UPDATE interview_sessions SET
                context_summary_status=CASE WHEN context_summary_attempts<3 THEN 'PENDING' ELSE 'FAILED' END,
                context_summary_started_at=NULL,
                context_summary_retry_at=CASE WHEN context_summary_attempts<3
                    THEN now()+make_interval(secs=>12) ELSE NULL END
            WHERE status='ACTIVE' AND context_summary_status='GENERATING'
              AND context_summary_started_at<now()-interval '5 minutes'
            """);
        List<Map<String, Object>> pending = db.queryForList("""
            SELECT s.id,i.id AS invitation_id,i.status,i.role_title,i.job_description,i.resume_text,
                i.experience_level,i.workspace_id,s.preferred_language_profile,s.context_summary,
                s.context_summary_through_turn_id,a.context_tokens
            FROM interview_sessions s JOIN interview_invitations i ON i.id=s.invitation_id
            CROSS JOIN ai_settings a
            WHERE s.status='ACTIVE' AND s.context_summary_status='PENDING'
              AND coalesce(s.context_summary_retry_at,now())<=now()
            ORDER BY s.started_at,s.id LIMIT 20
            """);
        for (Map<String, Object> row : pending) {
            UUID sessionId = (UUID) row.get("id");
            List<Map<String, Object>> turns = turns(sessionId);
            dispatch(sessionId, row, turns);
        }
    }

    private void dispatch(UUID sessionId, Map<String, Object> invitation, List<Map<String, Object>> turns) {
        int claimed = db.update("""
            UPDATE interview_sessions SET context_summary_status='GENERATING',
                context_summary_started_at=now(),context_summary_attempts=context_summary_attempts+1,
                context_summary_retry_at=NULL
            WHERE id=? AND status='ACTIVE' AND context_summary_status='PENDING'
              AND context_summary_attempts<3 AND coalesce(context_summary_retry_at,now())<=now()
            """, sessionId);
        if (claimed == 0) return;
        UUID throughTurnId = uuid(turns.getLast().get("id"));
        try {
            executor.execute(() -> summarize(sessionId, invitation, turns, throughTurnId));
        } catch (java.util.concurrent.RejectedExecutionException error) {
            scheduleRetry(sessionId, error);
        }
    }

    private void summarize(UUID sessionId, Map<String, Object> invitation, List<Map<String, Object>> turns,
            UUID throughTurnId) {
        try {
            String summary = ai.summarizeContext(invitation, turns);
            db.update("""
                UPDATE interview_sessions SET context_summary=?,context_summary_through_turn_id=?,
                    context_summary_status='READY',context_summary_started_at=NULL,
                    context_summary_attempts=0,context_summary_retry_at=NULL
                WHERE id=? AND status='ACTIVE' AND context_summary_status='GENERATING'
                """, summary, throughTurnId, sessionId);
        } catch (Exception error) {
            scheduleRetry(sessionId, error);
            LOG.warn("Interview context summary failed for session {} ({})", sessionId,
                error instanceof ResponseStatusException response
                    ? response.getStatusCode().value() : error.getClass().getSimpleName());
        }
    }

    private void scheduleRetry(UUID sessionId, Exception error) {
        int attempts = db.queryForList("""
            SELECT context_summary_attempts FROM interview_sessions
            WHERE id=? AND status='ACTIVE' AND context_summary_status='GENERATING'
            """, sessionId).stream().findFirst()
            .map(row -> ((Number) row.get("context_summary_attempts")).intValue()).orElse(MAX_ATTEMPTS);
        AiProvider.Failure providerFailure = error instanceof AiProvider.Failure failure ? failure : null;
        int status = providerFailure != null ? providerFailure.httpStatus()
            : error instanceof ResponseStatusException response ? response.getStatusCode().value() : 0;
        long retryAfter = providerFailure == null ? 0 : providerFailure.retryAfterSeconds();
        boolean retryable = providerFailure != null ? providerFailure.retryable()
            : status == 429 || status >= 500 && status <= 599;
        boolean retry = retryable && attempts < MAX_ATTEMPTS;
        long delay = status == 429 || status == 503
            ? Math.max(12, retryAfter) : Math.min(20, attempts * 5);
        db.update("""
            UPDATE interview_sessions SET
                context_summary_status=?,context_summary_started_at=NULL,
                context_summary_retry_at=CASE WHEN ? THEN now()+make_interval(secs=>?) ELSE NULL END
            WHERE id=? AND status='ACTIVE' AND context_summary_status='GENERATING'
            """, retry ? "PENDING" : "FAILED", retry, delay, sessionId);
    }

    private List<Map<String, Object>> turns(UUID sessionId) {
        return db.queryForList("""
            SELECT id,speaker,content,turn_type FROM interview_turns
            WHERE session_id=? ORDER BY created_at,id
            """, sessionId);
    }

    private static int unsummarizedCharacters(List<Map<String, Object>> turns, Map<String, Object> invitation) {
        Object markerValue = invitation.get("context_summary_through_turn_id");
        String marker = markerValue == null ? "" : String.valueOf(markerValue);
        boolean found = marker.isBlank();
        int characters = 0;
        for (Map<String, Object> turn : turns) {
            if (!found && marker.equals(String.valueOf(turn.get("id")))) {
                found = true;
                continue;
            }
            if (found) characters += String.valueOf(turn.get("content")).length() + 40;
        }
        return found ? characters : turns.stream()
            .skip(Math.max(0, turns.size() - 12L))
            .mapToInt(turn -> String.valueOf(turn.get("content")).length() + 40).sum();
    }

    private static int summaryThreshold(Map<String, Object> invitation) {
        int tokens = invitation.get("context_tokens") instanceof Number number ? number.intValue() : 6000;
        return Math.max(6000, Math.min(14000, tokens * 2));
    }

    private static UUID uuid(Object value) {
        return value instanceof UUID id ? id : UUID.fromString(String.valueOf(value));
    }

    @PreDestroy
    void stop() {
        executor.shutdownNow();
    }
}
