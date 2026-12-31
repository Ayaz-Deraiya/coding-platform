package org.bhantar.contest.interview;

import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.bhantar.contest.ai.AiQueueService;
import org.bhantar.contest.tenancy.SubscriptionService;
import org.bhantar.contest.tenancy.WorkspaceAccess;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/interview-management")
@PreAuthorize("hasAnyRole('PERSONAL_CONTEST_MAKER','SUPER_ADMIN')")
public class InterviewManagementController {
    private static final SecureRandom RANDOM = new SecureRandom();
    private final JdbcTemplate db;
    private final WorkspaceAccess workspaces;
    private final SubscriptionService subscriptions;
    private final InterviewInvitationMailService invitations;
    private final DynamicInterviewAiService ai;
    private final InterviewResumePdfExtractor resumePdfExtractor;

    public InterviewManagementController(JdbcTemplate db, WorkspaceAccess workspaces,
            SubscriptionService subscriptions, InterviewInvitationMailService invitations,
            DynamicInterviewAiService ai, InterviewResumePdfExtractor resumePdfExtractor) {
        this.db = db;
        this.workspaces = workspaces;
        this.subscriptions = subscriptions;
        this.invitations = invitations;
        this.ai = ai;
        this.resumePdfExtractor = resumePdfExtractor;
    }

    public record CreateInterview(
            @NotBlank @Size(max = 160) String candidateName,
            @NotBlank @Email @Size(max = 320) String candidateEmail,
            @NotBlank @Size(max = 200) String roleTitle,
            @NotBlank @Size(max = 6000) String jobDescription,
            @NotBlank @Pattern(regexp = "FRESHER|JUNIOR|MID|SENIOR|LEAD") String experienceLevel,
            @Min(900) @Max(7200) int durationSeconds,
            @Min(1) @Max(30) int expiresInDays) {}

    @GetMapping
    public List<Map<String, Object>> list(JwtAuthenticationToken auth) {
        UUID actor = userId(auth);
        UUID workspace = workspace(auth, actor);
        String scope = isSuperAdmin(auth) ? "" : "WHERE i.workspace_id=?";
        Object[] args = workspace == null ? new Object[0] : new Object[] { workspace };
        return db.queryForList("""
            SELECT i.id,i.candidate_name,i.candidate_email,i.role_title,
                CASE WHEN i.status='PENDING' AND i.expires_at<=now() THEN 'EXPIRED' ELSE i.status END AS status,
                i.created_at,i.expires_at,
                s.id AS session_id,coalesce(s.assessment_status,'NOT_REQUESTED') AS assessment_status,
                (SELECT count(*)::int FROM interview_turns t
                    WHERE t.session_id=s.id AND t.speaker='CANDIDATE' AND t.turn_type<>'CLARIFICATION') AS answer_count,
                (SELECT o.payload_json->>'status' FROM outbox_events o
                    WHERE o.aggregate_id=i.id AND o.event_type='AI_INTERVIEW_EMAIL'
                    ORDER BY o.created_at DESC LIMIT 1) AS email_status
            FROM interview_invitations i
            LEFT JOIN interview_sessions s ON s.invitation_id=i.id
            """ + scope + " ORDER BY i.created_at DESC LIMIT 200", args);
    }

    @PostMapping(consumes = "multipart/form-data")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public Map<String, Object> create(@Valid @RequestPart("details") CreateInterview request,
            @RequestPart("resume") MultipartFile resume, JwtAuthenticationToken auth) {
        UUID actor = userId(auth);
        UUID workspace = workspace(auth, actor);
        if (workspace != null) subscriptions.requireActive(workspace);
        if (!invitations.enabled()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                "Email delivery is not configured, so interview invitations cannot be sent");
        }
        if (!ai.available()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                "The AI provider must be configured before sending interview invitations");
        }
        String resumeText = resumePdfExtractor.extract(resume);

        UUID invitationId = UUID.randomUUID();
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        Instant now = Instant.now();
        Instant expiresAt = now.plusSeconds(request.expiresInDays() * 86400L);
        db.update("""
            INSERT INTO interview_invitations(id,workspace_id,created_by,candidate_name,candidate_email,
                role_title,job_description,resume_text,experience_level,token_hash,duration_seconds,expires_at)
            VALUES (?,?,?,?,?,?,?,?,?,?,?,?)
            """, invitationId, workspace, actor, request.candidateName().trim(),
            request.candidateEmail().trim().toLowerCase(java.util.Locale.ROOT), request.roleTitle().trim(),
            request.jobDescription().trim(), resumeText, request.experienceLevel().trim().toUpperCase(),
            InterviewInvitationToken.hash(token), request.durationSeconds(), Timestamp.from(expiresAt));
        invitations.queue(invitationId, token);
        return Map.of("id", invitationId, "status", "PENDING",
            "expires_at", expiresAt, "email_status", "QUEUED");
    }

    @GetMapping("/{id}")
    public Map<String, Object> get(@PathVariable UUID id, JwtAuthenticationToken auth) {
        requireOwned(id, auth);
        Map<String, Object> invitation = db.queryForList("""
            SELECT i.id,i.candidate_name,i.candidate_email,i.role_title,i.status,i.created_at,i.expires_at,
                s.id AS session_id,s.status AS session_status,s.duration_seconds,s.estimated_minutes,s.started_at,s.completed_at,
                s.assessment_status,s.assessment_json::text AS assessment_json,s.assessment_error,
                (SELECT o.payload_json->>'status' FROM outbox_events o
                    WHERE o.aggregate_id=i.id AND o.event_type='AI_INTERVIEW_EMAIL'
                    ORDER BY o.created_at DESC LIMIT 1) AS email_status
            FROM interview_invitations i LEFT JOIN interview_sessions s ON s.invitation_id=i.id
            WHERE i.id=?
            """, id).stream().findFirst().orElseThrow(InterviewManagementController::unavailable);
        Object sessionId = invitation.get("session_id");
        if (sessionId != null) {
            var transcript = db.queryForList("""
                SELECT id,speaker,content,created_at,turn_type,(metadata_json - 'private_outline')::text AS metadata_json FROM interview_turns
                WHERE session_id=? ORDER BY created_at,id
                """, sessionId);
            invitation.put("turns", transcript);
            if ("FAILED".equals(invitation.get("assessment_status")) && !transcript.isEmpty()) {
                var answers = transcript.stream().filter(turn -> !"CLARIFICATION".equals(turn.get("turn_type"))).toList();
                invitation.put("assessment_json", ai.transcriptNotes(answers).toString());
            }
            invitation.put("monitoring_events", db.queryForList("""
                SELECT event_type,started_at,ended_at,confidence,image_quality
                FROM interview_monitoring_events
                WHERE session_id=? ORDER BY started_at DESC LIMIT 1000
                """, sessionId));
        } else {
            invitation.put("turns", List.of());
            invitation.put("monitoring_events", List.of());
        }
        return invitation;
    }

    @PostMapping("/{id}/evaluate")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Map<String, Object> evaluate(@PathVariable UUID id, JwtAuthenticationToken auth) {
        requireOwned(id, auth);
        UUID session = db.queryForList("""
            SELECT s.id FROM interview_sessions s
            JOIN interview_invitations i ON i.id=s.invitation_id
            WHERE i.id=? AND s.status='COMPLETED'
            """, UUID.class, id).stream().findFirst()
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT,
                "Complete the interview before preparing its review"));
        return Map.of("status", ai.queueAssessment(session));
    }

    @PostMapping("/{id}/resend")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Transactional
    public Map<String, Object> resend(@PathVariable UUID id, JwtAuthenticationToken auth) {
        requireOwned(id, auth);
        UUID workspace = workspace(auth, userId(auth));
        if (workspace != null) subscriptions.requireActive(workspace);
        Boolean pending = db.queryForList("""
            SELECT status='PENDING' AND expires_at>now() AS sendable
            FROM interview_invitations WHERE id=?
            """, Boolean.class, id).stream().findFirst()
            .orElseThrow(InterviewManagementController::unavailable);
        if (!Boolean.TRUE.equals(pending)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                "Only an unexpired, not-yet-started interview invitation can be resent");
        }
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        db.update("UPDATE interview_invitations SET token_hash=? WHERE id=?", InterviewInvitationToken.hash(token), id);
        db.update("""
            UPDATE outbox_events SET published_at=now(),payload_json=jsonb_build_object('status','REPLACED')
            WHERE aggregate_id=? AND event_type='AI_INTERVIEW_EMAIL' AND published_at IS NULL
            """, id);
        invitations.queue(id, token);
        return Map.of("status", "QUEUED");
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable UUID id, JwtAuthenticationToken auth) {
        requireOwned(id, auth);
        db.update("DELETE FROM outbox_events WHERE aggregate_id=? AND event_type='AI_INTERVIEW_EMAIL'", id);
        int deleted = db.update("DELETE FROM interview_invitations WHERE id=?", id);
        if (deleted == 0) throw unavailable();
    }

    private void requireOwned(UUID id, JwtAuthenticationToken auth) {
        UUID workspace = workspace(auth, userId(auth));
        String query = isSuperAdmin(auth)
            ? "SELECT EXISTS(SELECT 1 FROM interview_invitations WHERE id=?)"
            : "SELECT EXISTS(SELECT 1 FROM interview_invitations WHERE id=? AND workspace_id=?)";
        Boolean exists = workspace == null
            ? db.queryForObject(query, Boolean.class, id)
            : db.queryForObject(query, Boolean.class, id, workspace);
        if (!Boolean.TRUE.equals(exists)) throw unavailable();
    }

    private UUID workspace(JwtAuthenticationToken auth, UUID actor) {
        if (isSuperAdmin(auth)) return null;
        return workspaces.ownedWorkspace(actor);
    }

    private static UUID userId(JwtAuthenticationToken auth) {
        return UUID.fromString(auth.getName());
    }

    private static boolean isSuperAdmin(JwtAuthenticationToken auth) {
        return auth.getAuthorities().stream().anyMatch(authority -> "ROLE_SUPER_ADMIN".equals(authority.getAuthority()));
    }

    private static ResponseStatusException unavailable() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Interview invitation unavailable");
    }
}
