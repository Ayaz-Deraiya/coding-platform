package org.bhantar.contest.interview;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/interviews")
public class InterviewController {
    static final int DEFAULT_DURATION_SECONDS = 3600;
    static final String OPENING = "Welcome to the Online Judge voice interview preview. This milestone tests speech recognition and spoken prompts. Dynamic AI follow-up questions and coding tasks are not enabled yet. You can use the microphone or type your responses.";
    private final JdbcTemplate db;

    public InterviewController(JdbcTemplate db) {
        this.db = db;
    }

    public record AddTurn(@NotNull UUID clientTurnId, @NotBlank @Size(max = 65536) String content) {}

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public Map<String, Object> create(JwtAuthenticationToken auth) {
        UUID userId = userId(auth);
        UUID sessionId = UUID.randomUUID();
        db.update("""
            INSERT INTO interview_sessions(id,user_id,duration_seconds,expires_at)
            VALUES (?, ?, ?, now() + make_interval(secs => ?))
            """, sessionId, userId, DEFAULT_DURATION_SECONDS, DEFAULT_DURATION_SECONDS);
        db.update("""
            INSERT INTO interview_turns(id,session_id,client_turn_id,speaker,content)
            VALUES (?,?,?,'INTERVIEWER',?)
            """, UUID.randomUUID(), sessionId, UUID.randomUUID(), OPENING);
        return session(sessionId, userId);
    }

    @GetMapping
    public List<Map<String, Object>> list(JwtAuthenticationToken auth) {
        UUID userId = userId(auth);
        return db.queryForList("""
            SELECT s.id,s.status,s.duration_seconds,s.started_at,s.expires_at,s.completed_at,
                count(t.id)::int AS turn_count
            FROM interview_sessions s
            LEFT JOIN interview_turns t ON t.session_id=s.id
            WHERE s.user_id=?
            GROUP BY s.id
            ORDER BY s.started_at DESC
            LIMIT 20
            """, userId);
    }

    @GetMapping("/{id}")
    public Map<String, Object> get(@PathVariable UUID id, JwtAuthenticationToken auth) {
        return session(id, userId(auth));
    }

    @PostMapping("/{id}/turns")
    @Transactional
    public Map<String, Object> addCandidateTurn(@PathVariable UUID id, @Valid @RequestBody AddTurn request,
                                                JwtAuthenticationToken auth) {
        UUID userId = userId(auth);
        ownActiveSession(id, userId);
        String content = request.content().trim();
        if (content.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Transcript cannot be empty");
        db.update("""
            INSERT INTO interview_turns(id,session_id,client_turn_id,speaker,content)
            VALUES (?,?,?,'CANDIDATE',?)
            ON CONFLICT (session_id,client_turn_id) DO NOTHING
            """, UUID.randomUUID(), id, request.clientTurnId(), content);
        return session(id, userId);
    }

    @PostMapping("/{id}/complete")
    @Transactional
    public Map<String, Object> complete(@PathVariable UUID id, JwtAuthenticationToken auth) {
        UUID userId = userId(auth);
        db.update("""
            UPDATE interview_sessions SET status='COMPLETED',completed_at=coalesce(completed_at,now())
            WHERE id=? AND user_id=?
            """, id, userId);
        return session(id, userId);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable UUID id, JwtAuthenticationToken auth) {
        int deleted = db.update("DELETE FROM interview_sessions WHERE id=? AND user_id=?", id, userId(auth));
        if (deleted == 0) throw unavailable();
    }

    private Map<String, Object> session(UUID id, UUID userId) {
        Map<String, Object> row = db.queryForList("""
            SELECT id,status,duration_seconds,started_at,expires_at,completed_at
            FROM interview_sessions WHERE id=? AND user_id=?
            """, id, userId).stream().findFirst().orElseThrow(InterviewController::unavailable);
        Map<String, Object> result = new java.util.LinkedHashMap<>(row);
        result.put("turns", db.queryForList("""
            SELECT id,client_turn_id,speaker,content,created_at
            FROM interview_turns WHERE session_id=? ORDER BY created_at,id
            """, id));
        return result;
    }

    private void ownActiveSession(UUID id, UUID userId) {
        Boolean active = db.queryForObject(
            "SELECT EXISTS(SELECT 1 FROM interview_sessions WHERE id=? AND user_id=? AND status='ACTIVE')",
            Boolean.class, id, userId);
        if (!Boolean.TRUE.equals(active)) throw unavailable();
    }

    private static UUID userId(JwtAuthenticationToken auth) {
        return UUID.fromString(auth.getName());
    }

    private static ResponseStatusException unavailable() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Interview session unavailable");
    }
}
