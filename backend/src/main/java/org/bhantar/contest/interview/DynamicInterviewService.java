package org.bhantar.contest.interview;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.HexFormat;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import jakarta.annotation.PreDestroy;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;

@Service
public class DynamicInterviewService {
    private static final Logger LOG = LoggerFactory.getLogger(DynamicInterviewService.class);
    private static final Set<String> MONITORING_EVENT_TYPES = Set.of(
        "TAB_HIDDEN", "FULLSCREEN_EXIT", "CAMERA_INTERRUPTED", "MICROPHONE_INTERRUPTED",
        "LOW_LIGHT", "FACE_ABSENCE", "MULTIPLE_FACES", "POSSIBLE_HEAD_TURN",
        "SPEECH_RECOGNITION_INTERRUPTED");
    private final JdbcTemplate db;
    private final DynamicInterviewAiService ai;
    private final InterviewContextSummarizer contextSummarizer;
    private final ObjectMapper json;
    private final TransactionTemplate transactions;
    // Keep costly drafting/review off the spoken-turn and clarification lanes.
    private final ExecutorService questionGenerator = liveWorkers("voice",4);
    private final ExecutorService codingGenerator = liveWorkers("coding",2);
    private final ExecutorService clarificationGenerator = liveWorkers("clarification",2);

    private static ExecutorService liveWorkers(String name,int size) {
        return new ThreadPoolExecutor(size,size,0,TimeUnit.MILLISECONDS,new ArrayBlockingQueue<>(16),
            Thread.ofPlatform().daemon().name("interview-"+name+"-",1).factory(),new ThreadPoolExecutor.AbortPolicy());
    }

    public DynamicInterviewService(JdbcTemplate db, DynamicInterviewAiService ai, ObjectMapper json,
            PlatformTransactionManager transactionManager, InterviewContextSummarizer contextSummarizer) {
        this.db = db;
        this.ai = ai;
        this.contextSummarizer = contextSummarizer;
        this.json = json;
        this.transactions = new TransactionTemplate(transactionManager);
    }

    public Map<String, Object> invitation(String token) {
        Map<String, Object> invitation = invitationRow(token);
        if ("PENDING".equals(invitation.get("status")) && Boolean.TRUE.equals(invitation.get("expired"))) {
            db.update("UPDATE interview_invitations SET status='EXPIRED' WHERE id=? AND status='PENDING'",
                invitation.get("id"));
            invitation.put("status", "EXPIRED");
        }
        return publicView(invitation);
    }

    /** Pending polls need only indexed session state, even with a large code transcript. */
    public Map<String, Object> progress(String token) {
        validateToken(token);
        var row = db.queryForList("""
            SELECT s.status,s.question_generation_status,s.question_generation_phase,s.expires_at<=now() AS expired
            FROM interview_invitations i JOIN interview_sessions s ON s.invitation_id=i.id
            WHERE i.token_hash=? AND i.status IN ('ACTIVE','COMPLETED')
            """, InterviewInvitationToken.hash(token)).stream().findFirst()
            .orElseThrow(DynamicInterviewService::unavailable);
        if ("ACTIVE".equals(row.get("status")) &&
                ("PENDING".equals(row.get("question_generation_status")) ||
                    "GENERATING".equals(row.get("question_generation_status")))) {
            if (Boolean.TRUE.equals(row.get("expired"))) {
                throw new ResponseStatusException(HttpStatus.GONE,"This interview has reached its time limit.");
            }
            return Map.of("pending",true,"phase",row.get("question_generation_phase") instanceof String phase?phase:"INTERVIEWER");
        }
        return invitation(token);
    }

    public Map<String, Object> start(String token, boolean consent, boolean monitoringConsent) {
        if (!consent) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "Consent to AI processing is required before starting the interview");
        }
        if (!monitoringConsent) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "Consent to metadata-only interview monitoring is required before starting");
        }
        StartState initial = transactions.execute(status -> {
            Map<String, Object> invitation = activeInvitation(token, true);
            Map<String, Object> existing = sessionHeader((UUID) invitation.get("id"));
            db.update("""
                UPDATE interview_invitations
                SET consented_at=coalesce(consented_at,now()),
                    monitoring_consented_at=coalesce(monitoring_consented_at,now())
                WHERE id=? AND status IN ('PENDING','ACTIVE')
                """, invitation.get("id"));
            invitation.put("monitoring_consented", true);
            if (existing != null) {
                return new StartState(invitation, existing, (UUID) existing.get("id"), false);
            }
            UUID sessionId = UUID.randomUUID();
            int inserted = db.update("""
                INSERT INTO interview_sessions(id,user_id,invitation_id,duration_seconds,expires_at,
                    question_generation_status,question_generation_task)
                VALUES (?,NULL,?,?,now()+make_interval(secs=>?),'PENDING','QUESTION')
                ON CONFLICT(invitation_id) DO NOTHING
                """, sessionId, invitation.get("id"), invitation.get("duration_seconds"),
                invitation.get("duration_seconds"));
            if (inserted == 0) {
                Map<String, Object> created = sessionHeader((UUID) invitation.get("id"));
                if (created == null) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "Interview is being prepared");
                }
                return new StartState(invitation, created, (UUID) created.get("id"), false);
            }
            db.update("UPDATE interview_invitations SET status='ACTIVE' WHERE id=? AND status='PENDING'",
                invitation.get("id"));
            Map<String, Object> created = sessionHeader((UUID) invitation.get("id"));
            return new StartState(invitation, created, sessionId, true);
        });
        if (initial.created() || "PENDING".equals(initial.session().get("question_generation_status"))
                || "FAILED".equals(initial.session().get("question_generation_status"))) {
            scheduleGeneration(initial.sessionId());
        }
        return publicView(initial.invitation(), session((UUID) initial.invitation().get("id")));
    }

    public Map<String, Object> answer(String token, InterviewController.AddTurn request) {
        AnswerState saved = transactions.execute(status -> saveAnswer(token, request));
        if (!saved.expired() && !saved.alreadyAnswered()) scheduleGeneration(saved.sessionId());
        return publicView(saved.invitation(), session(saved.invitationId()));
    }

    private AnswerState saveAnswer(String token, InterviewController.AddTurn request) {
        Map<String, Object> invitation = activeInvitation(token, false);
        UUID invitationId = (UUID) invitation.get("id");
        Map<String, Object> current = sessionHeader(invitationId);
        if (current == null || !"ACTIVE".equals(current.get("status"))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This interview is not accepting answers");
        }
        UUID sessionId = (UUID) current.get("id");
        if (Boolean.TRUE.equals(current.get("expired"))) {
            complete(invitationId, current);
            queueAssessmentAfterCommit(sessionId);
            return new AnswerState(invitation, invitationId, sessionId, true, true);
        }
        String answer = request.content().trim();
        List<Map<String, Object>> previous = db.queryForList("""
            SELECT id,content FROM interview_turns
            WHERE session_id=? AND client_turn_id=?
            """, sessionId, request.clientTurnId());
        UUID answerId;
        if (!previous.isEmpty()) {
            if (!answer.equals(previous.getFirst().get("content"))) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "This response identifier was already used for another answer");
            }
            answerId = (UUID) previous.getFirst().get("id");
        } else {
            Map<String, Object> last = db.queryForList("""
                SELECT id,speaker,turn_type FROM interview_turns WHERE session_id=?
                ORDER BY created_at DESC,id DESC LIMIT 1
                """, sessionId).stream().findFirst().orElse(Map.of());
            if (!"INTERVIEWER".equals(last.get("speaker"))) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Wait for the interviewer to prepare the next question");
            }
            if ("CLARIFICATION".equals(last.get("turn_type"))) {
                last = db.queryForList("""
                    SELECT id,speaker,turn_type FROM interview_turns
                    WHERE session_id=? AND speaker='INTERVIEWER' AND turn_type<>'CLARIFICATION'
                    ORDER BY created_at DESC,id DESC LIMIT 1
                    """, sessionId).stream().findFirst().orElse(Map.of());
            }
            boolean codeResponse = "CODE".equals(last.get("turn_type"));
            if (!"INTERVIEWER".equals(last.get("speaker"))) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Wait for the interviewer to prepare the next question");
            }
            db.update("""
                INSERT INTO interview_turns(id,session_id,client_turn_id,speaker,content,turn_type,responds_to_turn_id)
                VALUES (?,?,?,'CANDIDATE',?,?,?)
                ON CONFLICT(session_id,client_turn_id) DO NOTHING
                """, UUID.randomUUID(), sessionId, request.clientTurnId(), answer,
                codeResponse ? "CODE_RESPONSE" : "CONVERSATION", codeResponse ? last.get("id") : null);
            answerId = db.queryForObject("""
                SELECT id FROM interview_turns WHERE session_id=? AND client_turn_id=?
                """, UUID.class, sessionId, request.clientTurnId());
        }

        int answers = db.queryForObject("""
            SELECT count(*) FROM interview_turns
            WHERE session_id=? AND speaker='CANDIDATE' AND turn_type<>'CLARIFICATION'
            """, Integer.class, sessionId);
        boolean alreadyAnswered = Boolean.TRUE.equals(db.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM interview_turns WHERE reply_to_turn_id=?)
            """, Boolean.class, answerId));
        if (!alreadyAnswered && (!previous.isEmpty()
                ? !"GENERATING".equals(current.get("question_generation_status")) : true)) {
            db.update("""
                UPDATE interview_sessions SET question_generation_status='PENDING',question_generation_phase=NULL,
                    question_generation_task='QUESTION',question_generation_turn_id=NULL,
                    question_generation_reply_id=?,question_generation_error=NULL,
                    question_generation_attempts=0,question_generation_retry_at=now()
                WHERE id=? AND status='ACTIVE'
                """, answerId, sessionId);
        }
        return new AnswerState(invitation, invitationId, sessionId, false, alreadyAnswered);
    }

    private record StartState(Map<String, Object> invitation, Map<String, Object> session,
            UUID sessionId, boolean created) {}
    private record AnswerState(Map<String, Object> invitation, UUID invitationId, UUID sessionId,
            boolean expired, boolean alreadyAnswered) {}
    private record StoredResponse(Map<String, Object> invitation, UUID invitationId, UUID sessionId) {}

    public Map<String, Object> completeCode(String token, UUID turnId, UUID clientTurnId, String sourceCode) {
        if (sourceCode == null || sourceCode.isBlank()
                || sourceCode.getBytes(StandardCharsets.UTF_8).length > 65536) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Code must contain up to 64 KB of source");
        }
        StoredResponse saved = transactions.execute(status -> {
            Map<String, Object> invitation = activeInvitation(token, false);
            UUID invitationId = (UUID) invitation.get("id");
            Map<String, Object> current = sessionHeader(invitationId);
            if (current == null || !"ACTIVE".equals(current.get("status"))
                    || Boolean.TRUE.equals(current.get("expired"))) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "This interview is not accepting answers");
            }
            UUID sessionId = (UUID) current.get("id");
            List<Map<String, Object>> challenges = db.queryForList("""
                SELECT c.turn_id FROM interview_code_challenges c
                JOIN interview_turns t ON t.id=c.turn_id
                WHERE c.turn_id=? AND c.session_id=? AND t.turn_type='CODE'
                FOR UPDATE OF c
                """, turnId, sessionId);
            if (challenges.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Coding task unavailable");
            }
            List<Map<String, Object>> previous = db.queryForList("""
                SELECT id,content,turn_type,responds_to_turn_id FROM interview_turns
                WHERE session_id=? AND client_turn_id=?
                """, sessionId, clientTurnId);
            if (!previous.isEmpty()) {
                Map<String, Object> prior = previous.getFirst();
                if (!sourceCode.equals(prior.get("content")) || !"CODE_RESPONSE".equals(prior.get("turn_type"))
                        || !turnId.equals(prior.get("responds_to_turn_id"))) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "This response identifier was already used for another answer");
                }
                if ("FAILED".equals(current.get("question_generation_status"))) {
                    db.update("""
                        UPDATE interview_sessions SET question_generation_status='PENDING',question_generation_phase=NULL,
                            question_generation_task='QUESTION',question_generation_reply_id=?,
                            question_generation_error=NULL,question_generation_attempts=0,
                            question_generation_retry_at=now() WHERE id=?
                        """, prior.get("id"), sessionId);
                }
                return new StoredResponse(invitation, invitationId, sessionId);
            }
            if ("PENDING".equals(current.get("question_generation_status")) || "GENERATING".equals(current.get("question_generation_status"))) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Wait for the interviewer to finish responding");
            }
            Boolean submitted = db.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM interview_turns
                    WHERE session_id=? AND speaker='CANDIDATE' AND turn_type='CODE_RESPONSE'
                      AND responds_to_turn_id=?)
                """, Boolean.class, sessionId, turnId);
            if (Boolean.TRUE.equals(submitted)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "This coding task was already completed");
            }
            db.update("""
                INSERT INTO interview_turns(id,session_id,client_turn_id,speaker,content,turn_type,responds_to_turn_id)
                VALUES (?,?,?,'CANDIDATE',?,'CODE_RESPONSE',?)
                ON CONFLICT(session_id,client_turn_id) DO NOTHING
                """, UUID.randomUUID(), sessionId, clientTurnId, sourceCode, turnId);
            UUID replyId = db.queryForObject("""
                SELECT id FROM interview_turns WHERE session_id=? AND client_turn_id=?
                """, UUID.class, sessionId, clientTurnId);
            // Saving the submission and creating its spoken debrief are one commit.
            // A slow provider or a saturated generation pool cannot strand this turn.
            int count = db.queryForObject("""
                SELECT count(*) FROM interview_turns
                WHERE session_id=? AND speaker='CANDIDATE' AND turn_type<>'CLARIFICATION'
                """,Integer.class,sessionId);
            if(count>=20) {
                complete(invitationId,current);
                queueAssessmentAfterCommit(sessionId);
            } else {
                int minutes=current.get("estimated_minutes") instanceof Number estimate?estimate.intValue():30;
                insertQuestion(sessionId,replyId,DynamicInterviewAiService.codeDebrief(sourceCode,minutes));
                db.update("""
                    UPDATE interview_sessions SET question_generation_status='READY',question_generation_phase=NULL,
                        question_generation_task='QUESTION',question_generation_turn_id=NULL,
                        question_generation_reply_id=NULL,question_generation_error=NULL,
                        question_generation_started_at=NULL,question_generation_attempts=0,
                        question_generation_retry_at=NULL
                    WHERE id=? AND status='ACTIVE'
                    """,sessionId);
            }
            return new StoredResponse(invitation, invitationId, sessionId);
        });
        var updated = session(saved.invitationId());
        if (updated != null && "PENDING".equals(updated.get("question_generation_status"))) {
            scheduleGeneration(saved.sessionId());
        }
        return publicView(saved.invitation(),updated);
    }

    public Map<String, Object> clarifyCode(String token, UUID turnId, UUID clientTurnId, String content) {
        if (content == null || content.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Clarification cannot be empty");
        }
        StoredResponse saved = transactions.execute(status -> {
            Map<String, Object> invitation = activeInvitation(token, false);
            UUID invitationId = (UUID) invitation.get("id");
            Map<String, Object> current = sessionHeader(invitationId);
            if (current == null || !"ACTIVE".equals(current.get("status"))
                    || Boolean.TRUE.equals(current.get("expired"))) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "This interview is not accepting clarifications");
            }
            UUID sessionId = (UUID) current.get("id");
            List<Map<String, Object>> challenges = db.queryForList("""
                SELECT c.turn_id FROM interview_code_challenges c
                WHERE c.turn_id=? AND c.session_id=? FOR UPDATE
                """, turnId, sessionId);
            if (challenges.isEmpty()) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Coding task unavailable");
            }
            List<Map<String, Object>> previous = db.queryForList("""
                SELECT id,content,turn_type,responds_to_turn_id FROM interview_turns
                WHERE session_id=? AND client_turn_id=?
                """, sessionId, clientTurnId);
            if (!previous.isEmpty()) {
                Map<String, Object> prior = previous.getFirst();
                if (!content.trim().equals(prior.get("content")) || !"CLARIFICATION".equals(prior.get("turn_type"))
                        || !turnId.equals(prior.get("responds_to_turn_id"))) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "This response identifier was already used for another clarification");
                }
                if ("FAILED".equals(current.get("question_generation_status"))) {
                    db.update("""
                        UPDATE interview_sessions SET question_generation_status='PENDING',question_generation_phase=NULL,
                            question_generation_task='CLARIFICATION',question_generation_turn_id=?,
                            question_generation_reply_id=?,question_generation_error=NULL,
                            question_generation_attempts=0,question_generation_retry_at=now() WHERE id=?
                        """, turnId, prior.get("id"), sessionId);
                }
                return new StoredResponse(invitation, invitationId, sessionId);
            }
            if ("GENERATING".equals(current.get("question_generation_status"))) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Wait for the interviewer to finish responding");
            }
            Boolean submitted = db.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM interview_turns
                    WHERE session_id=? AND speaker='CANDIDATE' AND turn_type='CODE_RESPONSE'
                      AND responds_to_turn_id=?)
                """, Boolean.class, sessionId, turnId);
            if (Boolean.TRUE.equals(submitted)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "This coding task was already completed");
            }
            db.update("""
                INSERT INTO interview_turns(id,session_id,client_turn_id,speaker,content,turn_type,responds_to_turn_id)
                VALUES (?,?,?,'CANDIDATE',?,'CLARIFICATION',?)
                ON CONFLICT(session_id,client_turn_id) DO NOTHING
                """, UUID.randomUUID(), sessionId, clientTurnId, content.trim(), turnId);
            UUID replyId = db.queryForObject("""
                SELECT id FROM interview_turns WHERE session_id=? AND client_turn_id=?
                """, UUID.class, sessionId, clientTurnId);
            db.update("""
                UPDATE interview_sessions SET question_generation_status='PENDING',question_generation_phase=NULL,
                    question_generation_task='CLARIFICATION',question_generation_turn_id=?,
                    question_generation_reply_id=?,question_generation_error=NULL,
                    question_generation_attempts=0,question_generation_retry_at=now()
                WHERE id=? AND status='ACTIVE'
                """, turnId, replyId, sessionId);
            return new StoredResponse(invitation, invitationId, sessionId);
        });
        scheduleGeneration(saved.sessionId());
        return publicView(saved.invitation(), session(saved.invitationId()));
    }

    public Map<String, Object> retryQuestion(String token) {
        Map<String, Object> invitation = activeInvitation(token, false);
        Map<String, Object> current = sessionHeader((UUID) invitation.get("id"));
        if (current == null || !"ACTIVE".equals(current.get("status"))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This interview is not active");
        }
        db.update("""
            UPDATE interview_sessions SET question_generation_status='PENDING',question_generation_phase=NULL,
                question_generation_attempts=0,question_generation_retry_at=now(),
                question_generation_error=NULL
            WHERE id=? AND status='ACTIVE' AND question_generation_status='FAILED'
            """, current.get("id"));
        scheduleGeneration((UUID) current.get("id"));
        return publicView(invitation, session((UUID) invitation.get("id")));
    }

    private record GenerationTask(String type, UUID turnId, UUID replyId) {}

    private void scheduleGeneration(UUID sessionId) {
        GenerationTask task = transactions.execute(status -> {
            int claimed = db.update("""
                UPDATE interview_sessions SET question_generation_status='GENERATING',
                    question_generation_phase=CASE WHEN question_generation_task='CLARIFICATION' THEN 'CLARIFICATION' ELSE 'INTERVIEWER' END,
                    question_generation_started_at=now(),question_generation_error=NULL,
                    question_generation_attempts=question_generation_attempts+1,
                    question_generation_retry_at=NULL
                WHERE id=? AND status='ACTIVE' AND question_generation_status IN ('PENDING','FAILED')
                  AND question_generation_attempts<3
                  AND coalesce(question_generation_retry_at,now())<=now()
                """, sessionId);
            if (claimed == 0) return null;
            Map<String, Object> row = db.queryForList("""
                SELECT question_generation_task,question_generation_turn_id,question_generation_reply_id
                FROM interview_sessions WHERE id=?
                """, sessionId).getFirst();
            return new GenerationTask((String) row.get("question_generation_task"),
                (UUID) row.get("question_generation_turn_id"), (UUID) row.get("question_generation_reply_id"));
        });
        if (task == null) return;
        try {
            var executor="CLARIFICATION".equals(task.type())?clarificationGenerator:questionGenerator;
            executor.execute(() -> generate(sessionId, task));
        } catch (java.util.concurrent.RejectedExecutionException error) {
            retryOrFailGeneration(sessionId, task, error);
            LOG.warn("Interview question queue is unavailable for session {}", sessionId);
        }
    }

    private void generate(UUID sessionId, GenerationTask task) {
        try {
            Map<String, Object> invitation = db.queryForList("""
                SELECT i.id,i.status,i.role_title,i.job_description,i.resume_text,i.experience_level,
                    i.workspace_id,i.duration_seconds,i.expires_at,i.expires_at<=now() AS expired,
                    a.context_tokens,s.estimated_minutes,s.preferred_language_profile,s.context_summary,
                    s.context_summary_through_turn_id,
                    extract(epoch from s.expires_at-now())::int AS remaining_seconds,
                    (SELECT metadata_json->>'private_outline' FROM interview_turns
                     WHERE session_id=s.id AND metadata_json->>'private_outline' IS NOT NULL LIMIT 1) AS interview_outline
                FROM interview_sessions s JOIN interview_invitations i ON i.id=s.invitation_id
                CROSS JOIN ai_settings a
                WHERE s.id=? AND s.status='ACTIVE' AND s.question_generation_status='GENERATING'
                """, sessionId).stream().findFirst().orElse(null);
            if (invitation == null) return;
            List<Map<String, Object>> contextTurns = turns(sessionId);
            // A summary is optional. The existing summary plus unsummarized turns
            // remain available while the memory agent prepares its next snapshot.
            try {
                contextSummarizer.queueIfNeeded(sessionId, invitation, contextTurns);
            } catch (RuntimeException unavailable) {
                LOG.warn("Interview memory dispatch failed for session {} ({})",sessionId,unavailable.getClass().getSimpleName());
            }
            if ("CLARIFICATION".equals(task.type())) {
                String response = ai.answerClarification(invitation, contextTurns, task.turnId(), task.replyId());
                transactions.execute(status -> {
                    if (!generationStillActive(sessionId, task)) return null;
                    db.update("""
                        INSERT INTO interview_turns(id,session_id,client_turn_id,speaker,content,turn_type,responds_to_turn_id)
                        VALUES (?,?,?,'INTERVIEWER',?,'CLARIFICATION',?)
                        ON CONFLICT(session_id,client_turn_id) DO NOTHING
                        """, UUID.randomUUID(), sessionId, UUID.randomUUID(), response, task.replyId());
                    readyGeneration(sessionId);
                    return null;
                });
                return;
            }
            int answerCount = (int) contextTurns.stream()
                .filter(turn -> "CANDIDATE".equals(turn.get("speaker")) && !"CLARIFICATION".equals(turn.get("turn_type")))
                .count();
            if (DynamicInterviewAiService.codingDue(invitation,contextTurns,answerCount)) {
                codingGenerator.execute(()->{
                    try {
                        if (!generationStillActive(sessionId,task))return;
                        nextTurn(sessionId,task,invitation,contextTurns,answerCount);
                    } catch (Exception error) {
                        retryOrFailGeneration(sessionId,task,error);
                        LOG.warn("Coding preparation failed for session {} ({})",sessionId,error.getClass().getSimpleName());
                    }
                });
                return;
            }
            nextTurn(sessionId,task,invitation,contextTurns,answerCount);
        } catch (Exception error) {
            retryOrFailGeneration(sessionId, task, error);
            LOG.warn("Interview question generation failed for session {} ({})", sessionId,
                error instanceof ResponseStatusException response
                    ? response.getStatusCode().value() : error.getClass().getSimpleName());
        }
    }

    private void nextTurn(UUID sessionId,GenerationTask task,Map<String,Object> invitation,
            List<Map<String,Object>> contextTurns,int answerCount) {
        var next = ai.nextQuestion(invitation,contextTurns,answerCount,phase -> {
            int changed = db.update("""
                UPDATE interview_sessions SET question_generation_phase=?
                WHERE id=? AND status='ACTIVE' AND question_generation_status='GENERATING'
                  AND question_generation_task=? AND question_generation_turn_id IS NOT DISTINCT FROM ?
                  AND question_generation_reply_id IS NOT DISTINCT FROM ?
                """,phase,sessionId,task.type(),task.turnId(),task.replyId());
            if (changed==0) throw new IllegalStateException("Generation task superseded");
        });
        transactions.execute(status -> {
            if (!generationStillActive(sessionId, task)) return null;
            Map<String, Object> current = sessionById(sessionId);
            if (current == null || Boolean.TRUE.equals(current.get("expired")) || next.complete()) {
                complete((UUID) invitation.get("id"), current);
                queueAssessmentAfterCommit(sessionId);
            } else {
                insertQuestion(sessionId, task.replyId(), next);
                readyGeneration(sessionId);
            }
            return null;
        });
    }

    private boolean generationStillActive(UUID sessionId, GenerationTask task) {
        return Boolean.TRUE.equals(db.queryForObject("""
            SELECT EXISTS(SELECT 1 FROM interview_sessions
                WHERE id=? AND status='ACTIVE' AND question_generation_status='GENERATING'
                  AND question_generation_task=? AND question_generation_turn_id IS NOT DISTINCT FROM ?
                  AND question_generation_reply_id IS NOT DISTINCT FROM ?)
            """, Boolean.class, sessionId, task.type(), task.turnId(), task.replyId()));
    }

    private void readyGeneration(UUID sessionId) {
        db.update("""
            UPDATE interview_sessions SET question_generation_status='READY',question_generation_phase=NULL,
                question_generation_started_at=NULL,question_generation_error=NULL,
                question_generation_task='QUESTION',question_generation_turn_id=NULL,
                question_generation_reply_id=NULL,question_generation_attempts=0,
                question_generation_retry_at=NULL
            WHERE id=? AND status='ACTIVE' AND question_generation_status='GENERATING'
            """, sessionId);
    }

    private void retryOrFailGeneration(UUID sessionId, GenerationTask task, Exception error) {
        int status = error instanceof ResponseStatusException response
            ? response.getStatusCode().value() : 0;
        boolean retryable = status == 429 || status == 500 || status == 502 || status == 503 || status == 504;
        int attempts = db.queryForList("""
            SELECT question_generation_attempts FROM interview_sessions
            WHERE id=? AND status='ACTIVE' AND question_generation_status='GENERATING'
              AND question_generation_task=? AND question_generation_turn_id IS NOT DISTINCT FROM ?
              AND question_generation_reply_id IS NOT DISTINCT FROM ?
            """, sessionId, task.type(), task.turnId(), task.replyId()).stream().findFirst()
            .map(row -> ((Number) row.get("question_generation_attempts")).intValue()).orElse(3);
        boolean retry = retryable && attempts < 3;
        int delaySeconds = status == 429 ? 12 : Math.min(8, 1 + attempts * 2);
        db.update("""
            UPDATE interview_sessions SET question_generation_status=?,question_generation_phase=NULL,
                question_generation_started_at=NULL,
                question_generation_retry_at=CASE WHEN ? THEN now()+make_interval(secs=>?) ELSE NULL END,
                question_generation_error='QUESTION_GENERATION_UNAVAILABLE'
            WHERE id=? AND status='ACTIVE' AND question_generation_status='GENERATING'
              AND question_generation_task=? AND question_generation_turn_id IS NOT DISTINCT FROM ?
              AND question_generation_reply_id IS NOT DISTINCT FROM ?
            """, retry ? "PENDING" : "FAILED", retry, delaySeconds, sessionId,
            task.type(), task.turnId(), task.replyId());
    }

    @Scheduled(initialDelay = 5000, fixedDelay = 5000)
    public void recoverQuestionGeneration() {
        db.update("""
            UPDATE interview_sessions SET
                question_generation_status=CASE WHEN question_generation_attempts<3 THEN 'PENDING' ELSE 'FAILED' END,
                question_generation_started_at=NULL,
                question_generation_retry_at=CASE WHEN question_generation_attempts<3 THEN now() ELSE NULL END,
                question_generation_phase=NULL,question_generation_error='QUESTION_GENERATION_INTERRUPTED'
            WHERE status='ACTIVE' AND question_generation_status='GENERATING'
              AND question_generation_started_at<now()-interval '120 seconds'
            """);
        List<UUID> pending = db.query("""
            SELECT id FROM interview_sessions
            WHERE status='ACTIVE' AND question_generation_status='PENDING'
              AND coalesce(question_generation_retry_at,now())<=now()
            ORDER BY started_at,id LIMIT 20
            """, (row, index) -> row.getObject("id", UUID.class));
        pending.forEach(this::scheduleGeneration);
    }

    @Transactional
    public Map<String, Object> finish(String token) {
        Map<String, Object> invitation = activeInvitation(token, false);
        UUID invitationId = (UUID) invitation.get("id");
        Map<String, Object> session = session(invitationId);
        if (session == null) throw new ResponseStatusException(HttpStatus.CONFLICT, "Start the interview first");
        boolean wasActive = "ACTIVE".equals(session.get("status"));
        if (wasActive) complete(invitationId, session);
        if (wasActive) queueAssessmentAfterCommit((UUID) session.get("id"));
        return publicView(invitation, session(invitationId));
    }

    public Map<String, Object> recordMonitoringEvents(
            String token, List<DynamicInterviewController.MonitoringEvent> events) {
        Map<String, Object> invitation = monitoringInvitationRow(token);
        if (!"ACTIVE".equals(invitation.get("status"))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                "Monitoring events can only be recorded during an active interview");
        }
        UUID invitationId = (UUID) invitation.get("id");
        Map<String, Object> current = db.queryForList("""
            SELECT id,status,started_at,expires_at<=now() AS expired
            FROM interview_sessions WHERE invitation_id=?
            """, invitationId).stream().findFirst().orElse(null);
        if (current == null || !"ACTIVE".equals(current.get("status"))
                || Boolean.TRUE.equals(current.get("expired"))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                "Monitoring events can only be recorded during an active interview");
        }
        if (invitation.get("monitoring_consented_at") == null) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                "Metadata-only monitoring consent is required");
        }

        UUID sessionId = (UUID) current.get("id");
        Instant sessionStarted = ((Timestamp) current.get("started_at")).toInstant();
        Instant latestAllowed = Instant.now().plusSeconds(10);
        Integer recentEvents = db.queryForObject("""
            SELECT count(*) FROM interview_monitoring_events
            WHERE session_id=? AND created_at>now()-interval '10 minutes'
            """, Integer.class, sessionId);
        if (recentEvents != null && recentEvents >= 600) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                "Too many monitoring events were submitted for this interview");
        }
        int accepted = 0;
        for (DynamicInterviewController.MonitoringEvent event : events) {
            if (event.type() == null || !MONITORING_EVENT_TYPES.contains(event.type())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Unsupported interview monitoring event type");
            }
            Instant started = Instant.ofEpochMilli(event.startedAt());
            Instant ended = Instant.ofEpochMilli(event.endedAt());
            if (started.isBefore(sessionStarted.minusSeconds(30))
                    || ended.isBefore(started)
                    || ended.isAfter(latestAllowed)
                    || Duration.between(started, ended).compareTo(Duration.ofHours(2)) > 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Interview monitoring event timestamps are invalid");
            }
            accepted += db.update("""
                INSERT INTO interview_monitoring_events(
                    id,invitation_id,session_id,event_type,started_at,ended_at,confidence,image_quality)
                VALUES (?,?,?,?,?,?,?,?)
                ON CONFLICT(id) DO NOTHING
                """, event.id(), invitationId, sessionId, event.type(), Timestamp.from(started),
                Timestamp.from(ended), event.confidence(), event.imageQuality());
        }
        return Map.of("accepted", accepted);
    }

    private Map<String, Object> monitoringInvitationRow(String token) {
        validateToken(token);
        return db.queryForList("""
            SELECT id,status,monitoring_consented_at
            FROM interview_invitations WHERE token_hash=?
            """, InterviewInvitationToken.hash(token)).stream().findFirst()
            .orElseThrow(DynamicInterviewService::unavailable);
    }

    public Map<String, Object> createCodeRun(String token, UUID turnId, String sourceCode) {
        Map<String, Object> invitation = activeInvitation(token, false);
        UUID invitationId = (UUID) invitation.get("id");
        Map<String, Object> current = sessionHeader(invitationId);
        if (current == null || !"ACTIVE".equals(current.get("status")) || Boolean.TRUE.equals(current.get("expired"))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This interview is not accepting code runs");
        }
        UUID sessionId = (UUID) current.get("id");
        if (sourceCode.getBytes(StandardCharsets.UTF_8).length > 65536) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Code exceeds the 64 KB limit");
        }
        List<Map<String, Object>> challengeRows = db.queryForList("""
            SELECT c.language_profile,c.tests_json::text AS tests_json,
                t.metadata_json->>'function_exercise' AS function_exercise
            FROM interview_code_challenges c
            JOIN interview_turns t ON t.id=c.turn_id
            WHERE c.turn_id=? AND c.session_id=? AND t.turn_type='CODE'
              AND NOT EXISTS (SELECT 1 FROM interview_turns response
                  WHERE response.session_id=c.session_id AND response.speaker='CANDIDATE'
                    AND response.turn_type='CODE_RESPONSE' AND response.responds_to_turn_id=c.turn_id)
            """, turnId, sessionId);
        if (challengeRows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Coding task unavailable");
        }
        Integer recentRuns = db.queryForObject("""
            SELECT count(*) FROM interview_code_runs
            WHERE turn_id=? AND created_at>now()-interval '10 minutes'
            """, Integer.class, turnId);
        if (recentRuns != null && recentRuns >= 20) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                "Too many code runs for this exercise. Please wait before trying again.");
        }
        Map<String, Object> challenge = challengeRows.getFirst();
        UUID runId = UUID.randomUUID();
        if (challenge.get("function_exercise") instanceof String exercise) {
            sourceCode = InterviewSolution.forTask(exercise).wrap((String) challenge.get("language_profile"),sourceCode);
            if (sourceCode.getBytes(StandardCharsets.UTF_8).length>65536) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"The solution and its test runner exceed 64 KB.");
            }
        }
        String codeHash = hash(sourceCode);
        String tests = (String) challenge.get("tests_json");
        db.update("""
            INSERT INTO interview_code_runs(id,turn_id,session_id,language_profile,source_code,
                source_sha256,test_manifest_sha256)
            VALUES (?,?,?,?,?,?,?)
            """, runId, turnId, sessionId, challenge.get("language_profile"), sourceCode,
            codeHash, hash(tests));
        return Map.of("runId", runId, "turnId", turnId, "state", "QUEUED");
    }

    public Map<String, Object> codeRun(String token, UUID runId) {
        validateToken(token);
        return db.queryForList("""
            SELECT r.id,r.turn_id,r.state,r.verdict,r.actual_output,r.error_output,r.created_at,r.finished_at
            FROM interview_code_runs r
            JOIN interview_sessions s ON s.id=r.session_id
            JOIN interview_invitations i ON i.id=s.invitation_id
            WHERE r.id=? AND i.token_hash=? AND i.status IN ('ACTIVE','COMPLETED')
            """, runId, InterviewInvitationToken.hash(token)).stream().findFirst()
            .orElseThrow(DynamicInterviewService::unavailable);
    }

    private Map<String, Object> activeInvitation(String token, boolean allowPending) {
        Map<String, Object> invitation = invitationRow(token);
        String status = (String) invitation.get("status");
        if ("PENDING".equals(status) && Boolean.TRUE.equals(invitation.get("expired"))) {
            db.update("UPDATE interview_invitations SET status='EXPIRED' WHERE id=?", invitation.get("id"));
            throw unavailable();
        }
        if ("ACTIVE".equals(status)) return invitation;
        if (allowPending && "PENDING".equals(status)) return invitation;
        if ("COMPLETED".equals(status)) {
            throw new ResponseStatusException(HttpStatus.GONE, "This interview has already been completed");
        }
        throw unavailable();
    }

    private static void validateToken(String token) {
        if (token == null || !token.matches("[A-Za-z0-9_-]{43}")) throw unavailable();
    }

    private Map<String, Object> invitationRow(String token) {
        validateToken(token);
        return db.queryForList("""
            SELECT i.id,i.candidate_name,i.role_title,i.status,
                i.duration_seconds,i.expires_at,i.expires_at<=now() AS expired,
                i.monitoring_consented_at
            FROM interview_invitations i
            WHERE i.token_hash=?
            """, InterviewInvitationToken.hash(token)).stream().findFirst()
            .orElseThrow(DynamicInterviewService::unavailable);
    }

    private Map<String, Object> session(UUID invitationId) {
        var row = sessionHeader(invitationId);
        if (row != null) row.put("turns", turns((UUID) row.get("id")));
        return row;
    }

    private Map<String, Object> sessionHeader(UUID invitationId) {
        return db.queryForList("""
            SELECT s.id,s.status,s.duration_seconds,s.estimated_minutes,s.started_at,s.expires_at,s.completed_at,
                s.expires_at<=now() AS expired,s.assessment_status,s.question_generation_status,s.question_generation_phase,
                s.question_generation_error,s.preferred_language_profile
            FROM interview_sessions s WHERE s.invitation_id=?
            """, invitationId).stream().findFirst().orElse(null);
    }

    private Map<String, Object> sessionById(UUID sessionId) {
        return db.queryForList("""
            SELECT s.id,s.status,s.duration_seconds,s.estimated_minutes,s.started_at,s.expires_at,s.completed_at,
                s.expires_at<=now() AS expired,s.assessment_status,s.question_generation_status,s.question_generation_phase,
                s.question_generation_error
            FROM interview_sessions s WHERE s.id=?
            """, sessionId).stream().findFirst().orElse(null);
    }

    private List<Map<String, Object>> turns(UUID sessionId) {
        return db.queryForList("""
            SELECT t.id,t.client_turn_id,t.speaker,t.content,t.created_at,t.reply_to_turn_id,t.responds_to_turn_id,
                t.turn_type,(t.metadata_json - 'private_outline')::text AS metadata_json,
                run.verdict AS code_run_verdict,run.actual_output AS code_run_output
            FROM interview_turns t
            LEFT JOIN LATERAL (
                SELECT verdict,actual_output FROM interview_code_runs
                WHERE turn_id=t.id AND state='FINISHED' ORDER BY created_at DESC LIMIT 1
            ) run ON t.turn_type='CODE'
            WHERE t.session_id=? ORDER BY t.created_at,t.id
            """, sessionId);
    }

    private void insertQuestion(UUID sessionId, UUID replyTo, DynamicInterviewAiService.NextQuestion next) {
        UUID turnId = UUID.randomUUID();
        String metadata;
        try {
            metadata = json.writeValueAsString(next.metadata());
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("Could not store interview question metadata", error);
        }
        db.update("""
            INSERT INTO interview_turns(id,session_id,client_turn_id,speaker,content,reply_to_turn_id,turn_type,metadata_json,created_at)
            VALUES (?,?,?,'INTERVIEWER',?,?,?,?::jsonb,
                greatest(clock_timestamp(),(SELECT created_at+interval '1 microsecond' FROM interview_turns WHERE id=?)))
            ON CONFLICT(reply_to_turn_id) DO NOTHING
            """, turnId, sessionId, UUID.randomUUID(), next.question(), replyTo, next.turnType(), metadata, replyTo);
        if ("CODE".equals(next.turnType())) {
            db.update("UPDATE interview_sessions SET preferred_language_profile=? WHERE id=?",next.languageProfile(),sessionId);
            List<Map<String, String>> tests = next.tests().stream()
                .map(test -> Map.of("input", test.input(), "expected", test.expected())).toList();
            try {
                db.update("""
                    INSERT INTO interview_code_challenges(turn_id,session_id,language_profile,tests_json)
                    VALUES (?,?,?,?::jsonb)
                    """, turnId, sessionId, next.languageProfile(), json.writeValueAsString(tests));
            } catch (JsonProcessingException error) {
                throw new IllegalStateException("Could not store private coding tests", error);
            }
        }
        db.update("""
            UPDATE interview_sessions SET estimated_minutes=?
            WHERE id=? AND estimated_minutes IS NULL
            """, next.estimatedMinutes(), sessionId);
    }

    private void complete(UUID invitationId, Map<String, Object> session) {
        UUID sessionId = (UUID) session.get("id");
        Integer answers = db.queryForObject("""
            SELECT count(*) FROM interview_turns
            WHERE session_id=? AND speaker='CANDIDATE' AND turn_type<>'CLARIFICATION'
            """, Integer.class, sessionId);
        db.update("""
            UPDATE interview_sessions SET status='COMPLETED',completed_at=coalesce(completed_at,now()),
                assessment_status=CASE WHEN ?>0 THEN 'PENDING' ELSE 'NOT_REQUESTED' END
            WHERE id=? AND status='ACTIVE'
            """, answers, sessionId);
        db.update("UPDATE interview_invitations SET status='COMPLETED' WHERE id=? AND status='ACTIVE'",
            invitationId);
    }

    private void queueAssessmentAfterCommit(UUID sessionId) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    ai.queueAssessment(sessionId);
                }
            });
        } else {
            ai.queueAssessment(sessionId);
        }
    }

    private Map<String, Object> publicView(Map<String, Object> invitation) {
        return publicView(invitation, session((UUID) invitation.get("id")));
    }

    private Map<String, Object> publicView(Map<String, Object> invitation, Map<String, Object> session) {
        Map<String, Object> result = new java.util.LinkedHashMap<>();
        result.put("candidate_name", invitation.get("candidate_name"));
        result.put("role_title", invitation.get("role_title"));
        result.put("status", session == null ? invitation.get("status")
            : "COMPLETED".equals(session.get("status")) ? "COMPLETED" : "ACTIVE");
        result.put("duration_seconds", invitation.get("duration_seconds"));
        result.put("expires_at", invitation.get("expires_at"));
        result.put("monitoring_consented", invitation.get("monitoring_consented") != null
            ? invitation.get("monitoring_consented")
            : invitation.get("monitoring_consented_at") != null);
        result.put("session", session == null ? Map.of() : session);
        return result;
    }

    private static ResponseStatusException unavailable() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Interview invitation unavailable");
    }

    private static String hash(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256 is unavailable", error);
        }
    }

    @PreDestroy
    void stopQuestionGenerator() {
        questionGenerator.shutdownNow();
        codingGenerator.shutdownNow();
        clarificationGenerator.shutdownNow();
    }
}
