package org.bhantar.contest.interview;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.bhantar.contest.shared.OnlineJudgeMail;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

@Service
public class InterviewInvitationMailService {
    private static final Logger LOG = LoggerFactory.getLogger(InterviewInvitationMailService.class);
    private final JdbcTemplate db;
    private final TransactionTemplate transactions;
    private final JavaMailSender mail;
    private final String publicUrl;
    private final String from;
    private final byte[] key;
    private final SecureRandom random = new SecureRandom();

    public InterviewInvitationMailService(
            JdbcTemplate db,
            TransactionTemplate transactions,
            ObjectProvider<JavaMailSender> mail,
            @Value("${INVITATION_PUBLIC_URL:}") String publicUrl,
            @Value("${INVITATION_FROM:}") String from,
            @Value("${app.cors-origin}") String corsOrigin,
            @Value("${app.jwt-secret}") String secret) throws Exception {
        this.db = db;
        this.transactions = transactions;
        this.mail = mail.getIfAvailable();
        this.from = OnlineJudgeMail.sender(from);
        this.publicUrl = OnlineJudgeMail.invitationBaseUrl(publicUrl, corsOrigin, !this.from.isBlank());
        this.key = MessageDigest.getInstance("SHA-256")
            .digest(("ai-interview-mail-v1:" + secret).getBytes(StandardCharsets.UTF_8));
        if (!enabled()) {
            LOG.warn("AI interview invitations are disabled; configure SMTP, INVITATION_FROM, and a public frontend origin");
        }
    }

    public void queue(UUID invitationId, String token) {
        if (!enabled()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                "Interview invitations cannot be sent because email is not configured");
        }
        try {
            byte[] nonce = new byte[12];
            random.nextBytes(nonce);
            Cipher cipher = cipher(Cipher.ENCRYPT_MODE, invitationId, nonce);
            String encrypted = Base64.getEncoder()
                .encodeToString(cipher.doFinal(token.getBytes(StandardCharsets.UTF_8)));
            db.update("""
                INSERT INTO outbox_events(id,aggregate_id,event_type,payload_json)
                VALUES (?,?,'AI_INTERVIEW_EMAIL',jsonb_build_object('nonce',?,'encrypted',?,'attempts',0))
                """, UUID.randomUUID(), invitationId, Base64.getEncoder().encodeToString(nonce), encrypted);
        } catch (Exception ex) {
            throw new IllegalStateException("Could not securely queue the interview invitation", ex);
        }
    }

    public boolean enabled() {
        return mail != null && !publicUrl.isBlank() && !from.isBlank();
    }

    @Scheduled(fixedDelay = 1000)
    public void deliver() {
        if (!enabled()) return;
        transactions.executeWithoutResult(status -> {
            db.update("""
                UPDATE interview_invitations SET status='EXPIRED'
                WHERE status='PENDING' AND expires_at<=now()
                """);
            db.update("""
                UPDATE outbox_events o SET published_at=now(),
                    payload_json=jsonb_build_object('status','EXPIRED')
                FROM interview_invitations i
                WHERE o.aggregate_id=i.id AND o.event_type='AI_INTERVIEW_EMAIL'
                  AND o.published_at IS NULL AND i.status<>'PENDING'
                """);
            var pending = db.queryForList("""
                SELECT o.id,o.aggregate_id,o.payload_json->>'nonce' AS nonce,
                    o.payload_json->>'encrypted' AS encrypted,
                    (o.payload_json->>'attempts')::int AS attempts,
                    i.candidate_name,i.candidate_email,i.role_title,i.expires_at
                FROM outbox_events o JOIN interview_invitations i ON i.id=o.aggregate_id
                WHERE o.event_type='AI_INTERVIEW_EMAIL' AND o.published_at IS NULL
                  AND i.status='PENDING' AND i.expires_at>now()
                  AND coalesce((o.payload_json->>'nextAttempt')::timestamptz,now())<=now()
                ORDER BY o.created_at,o.id
                LIMIT 1 FOR UPDATE OF o SKIP LOCKED
                """);
            if (pending.isEmpty()) return;
            var row = pending.getFirst();
            UUID event = (UUID) row.get("id");
            UUID invitation = (UUID) row.get("aggregate_id");
            try {
                Cipher cipher = cipher(Cipher.DECRYPT_MODE, invitation,
                    Base64.getDecoder().decode((String) row.get("nonce")));
                String token = new String(cipher.doFinal(
                    Base64.getDecoder().decode((String) row.get("encrypted"))), StandardCharsets.UTF_8);
                SimpleMailMessage message = new SimpleMailMessage();
                message.setFrom(from);
                message.setTo((String) row.get("candidate_email"));
                message.setSubject("Online Judge | AI interview invitation");
                message.setText("Hello " + row.get("candidate_name") + ",\n\n"
                    + "You have been invited to an AI-led interview for "
                    + row.get("role_title") + ". Use the private link below to begin:\n\n"
                    + publicUrl + "/interview#" + token + "\n\n"
                    + "The interview will use the resume supplied by the recruiter and your answers "
                    + "to generate role-related questions and a preliminary review for a human recruiter. "
                    + "Your answers are processed by the interview's configured AI provider. "
                    + "Browser speech recognition may also process audio through your browser's speech service; "
                    + "you can type instead. Please review the privacy notice and consent screen before starting.\n\n"
                    + "This invitation expires at " + row.get("expires_at")
                    + ". Keep this private link secure.\n\nRegards,\nThe Online Judge team");
                mail.send(message);
                finish(event, "SENT");
            } catch (Exception error) {
                int attempts = ((Number) row.get("attempts")).intValue() + 1;
                LOG.warn("Interview invitation email delivery failed for outbox event {} (attempt {})",
                    event, attempts, error);
                if (attempts >= 5) {
                    finish(event, "FAILED");
                } else {
                    db.update("""
                        UPDATE outbox_events
                        SET payload_json=payload_json||jsonb_build_object('attempts',?,'nextAttempt',now()+make_interval(secs=>?))
                        WHERE id=?
                        """, attempts, Math.min(900, 30 * (1 << attempts)), event);
                }
            }
        });
    }

    private void finish(UUID event, String deliveryStatus) {
        db.update("""
            UPDATE outbox_events SET published_at=now(),payload_json=jsonb_build_object('status',?)
            WHERE id=?
            """, deliveryStatus, event);
    }

    private Cipher cipher(int mode, UUID invitationId, byte[] nonce) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
        cipher.updateAAD(invitationId.toString().getBytes(StandardCharsets.UTF_8));
        return cipher;
    }
}
