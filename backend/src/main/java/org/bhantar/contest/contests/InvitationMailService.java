package org.bhantar.contest.contests;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.bhantar.contest.shared.OnlineJudgeMail;

@Service
public class InvitationMailService {
    private static final Logger LOG=LoggerFactory.getLogger(InvitationMailService.class);
    private final JdbcTemplate db;
    private final TransactionTemplate transactions;
    private final JavaMailSender mail;
    private final String publicUrl,from;
    private final byte[] key;
    private final SecureRandom random=new SecureRandom();

    public InvitationMailService(JdbcTemplate db,TransactionTemplate transactions,ObjectProvider<JavaMailSender> mail,
            @Value("${INVITATION_PUBLIC_URL:}") String publicUrl,@Value("${INVITATION_FROM:}") String from,
            @Value("${app.cors-origin}") String corsOrigin,
            @Value("${app.jwt-secret}") String secret)throws Exception {
        this.db=db;this.transactions=transactions;this.mail=mail.getIfAvailable();this.from=OnlineJudgeMail.sender(from);
        this.publicUrl=OnlineJudgeMail.invitationBaseUrl(publicUrl,corsOrigin,!this.from.isBlank());
        key=MessageDigest.getInstance("SHA-256").digest(("invitation-mail-v1:"+secret).getBytes(StandardCharsets.UTF_8));
        if(!enabled())LOG.warn("Contest invitation email is disabled; configure SMTP, INVITATION_FROM, and a public frontend origin");
    }

    public boolean enabled(){return mail!=null&&!publicUrl.isBlank()&&!from.isBlank();}

    public void queue(UUID invitation,String token)throws Exception {
        if(!enabled())return;
        byte[] nonce=new byte[12];random.nextBytes(nonce);
        Cipher cipher=cipher(Cipher.ENCRYPT_MODE,invitation,nonce);
        String encrypted=Base64.getEncoder().encodeToString(cipher.doFinal(token.getBytes(StandardCharsets.UTF_8)));
        db.update("INSERT INTO outbox_events(id,aggregate_id,event_type,payload_json) VALUES (?,?,'INVITATION_EMAIL',jsonb_build_object('nonce',?,'encrypted',?,'attempts',0))",
            UUID.randomUUID(),invitation,Base64.getEncoder().encodeToString(nonce),encrypted);
    }

    @Scheduled(fixedDelay=1000)
    public void deliver(){
        if(!enabled())return;
        transactions.executeWithoutResult(status->{
            db.update("""
                UPDATE outbox_events o SET published_at=now(),payload_json=jsonb_build_object('status','EXPIRED')
                FROM contest_invitations i JOIN contests c ON c.id=i.contest_id
                WHERE o.aggregate_id=i.id AND o.event_type='INVITATION_EMAIL' AND o.published_at IS NULL
                AND (i.expires_at<=now() OR i.accepted_at IS NOT NULL OR c.status IN ('ENDED','CANCELLED'))
                """);
            var pending=db.queryForList("""
                SELECT o.id,o.aggregate_id,o.payload_json->>'nonce' AS nonce,o.payload_json->>'encrypted' AS encrypted,
                    (o.payload_json->>'attempts')::int AS attempts,i.email,c.title,i.expires_at
                FROM outbox_events o JOIN contest_invitations i ON i.id=o.aggregate_id JOIN contests c ON c.id=i.contest_id
                WHERE o.event_type='INVITATION_EMAIL' AND o.published_at IS NULL AND i.expires_at>now() AND i.accepted_at IS NULL
                    AND c.status IN ('SCHEDULED','RUNNING') AND coalesce((o.payload_json->>'nextAttempt')::timestamptz,now())<=now()
                ORDER BY o.created_at,o.id LIMIT 1 FOR UPDATE OF o SKIP LOCKED
                """);
            if(pending.isEmpty())return;
            var row=pending.getFirst();UUID event=(UUID)row.get("id"),invitation=(UUID)row.get("aggregate_id");
            try{
                Cipher cipher=cipher(Cipher.DECRYPT_MODE,invitation,Base64.getDecoder().decode((String)row.get("nonce")));
                String token=new String(cipher.doFinal(Base64.getDecoder().decode((String)row.get("encrypted"))),StandardCharsets.UTF_8);
                SimpleMailMessage message=new SimpleMailMessage();message.setFrom(from);message.setTo((String)row.get("email"));
                message.setSubject("Online Judge | Assessment invitation");
                message.setText("Hello,\n\nYou have been invited to "+row.get("title")+" on Online Judge. Register or sign in with this email address, then accept your personal invitation.\n\n"+
                    publicUrl+"/invite#"+token+"\n\nThis invitation expires at "+row.get("expires_at")+". Please keep your link private.\n\nRegards,\nThe Online Judge team");
                mail.send(message);
                finish(event,"SENT");
            }catch(Exception error){
                int attempts=((Number)row.get("attempts")).intValue()+1;
                if(attempts>=5)finish(event,"FAILED");
                else db.update("UPDATE outbox_events SET payload_json=payload_json||jsonb_build_object('attempts',?,'nextAttempt',now()+make_interval(secs=>?)) WHERE id=?",attempts,Math.min(900,30*(1<<attempts)),event);
            }
        });
    }

    private void finish(UUID event,String status){db.update("UPDATE outbox_events SET published_at=now(),payload_json=jsonb_build_object('status',?) WHERE id=?",status,event);}
    private Cipher cipher(int mode,UUID invitation,byte[] nonce)throws Exception{
        Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode,new SecretKeySpec(key,"AES"),new GCMParameterSpec(128,nonce));
        cipher.updateAAD(invitation.toString().getBytes(StandardCharsets.UTF_8));return cipher;
    }
}
