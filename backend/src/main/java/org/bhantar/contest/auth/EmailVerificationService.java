package org.bhantar.contest.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Service;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.server.ResponseStatusException;
import org.bhantar.contest.shared.OnlineJudgeMail;

@Service
public class EmailVerificationService {
    private final JdbcTemplate db;
    private final JavaMailSender mail;
    private final boolean enabled;
    private final String sender;
    private final byte[] secret;
    private final SecureRandom random=new SecureRandom();

    public EmailVerificationService(JdbcTemplate db,ObjectProvider<JavaMailSender> mail,
            @Value("${EMAIL_VERIFICATION_ENABLED:false}") boolean enabled,
            @Value("${VERIFICATION_FROM:}") String sender,@Value("${app.jwt-secret}") String jwtSecret,
            @Value("${EMAIL_VERIFICATION_SECRET:}") String verificationSecret){
        this.db=db;this.mail=mail.getIfAvailable();this.enabled=enabled;this.sender=OnlineJudgeMail.sender(sender);this.secret=(verificationSecret.isBlank()?jwtSecret:verificationSecret).getBytes(StandardCharsets.UTF_8);
        if(enabled&&(this.mail==null||sender.isBlank()))throw new IllegalArgumentException("Email verification requires a configured SMTP sender");
    }
    public boolean enabled(){return enabled;}

    public record PendingRegistration(String email,String handle,String passwordHash) {}

    public void beginRegistration(String email,String handle,String passwordHash){
        if(!enabled)throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"Email verification is unavailable");
        UUID challenge=UUID.randomUUID();
        String code=newCode();
        int changed=db.update("""
            INSERT INTO registration_challenges(email,id,handle,password_hash,code_hash,expires_at)
            VALUES (?,?,?,?,?,now()+interval '10 minutes')
            ON CONFLICT(email) DO UPDATE SET id=excluded.id,handle=excluded.handle,password_hash=excluded.password_hash,
                code_hash=excluded.code_hash,expires_at=excluded.expires_at,sent_at=now(),failed_attempts=0
            WHERE registration_challenges.sent_at<=now()-interval '60 seconds'
            """,email,challenge,handle,passwordHash,hash(challenge,code));
        if(changed==0)throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,"Wait 60 seconds before requesting another verification code");
        sendCode(email,code);
    }

    public PendingRegistration confirmRegistration(String email,String code){
        var rows=db.queryForList("SELECT id,handle,password_hash,code_hash,failed_attempts,expires_at>now() AS valid FROM registration_challenges WHERE email=? FOR UPDATE",email);
        if(rows.isEmpty()||!Boolean.TRUE.equals(rows.getFirst().get("valid"))||((Number)rows.getFirst().get("failed_attempts")).intValue()>=5)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Code expired or attempts exhausted. Request a new code.");
        var pending=rows.getFirst();
        if(!matches((UUID)pending.get("id"),code,(String)pending.get("code_hash"))){
            db.update("UPDATE registration_challenges SET failed_attempts=failed_attempts+1 WHERE email=?",email);
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Incorrect verification code");
        }
        return new PendingRegistration(email,(String)pending.get("handle"),(String)pending.get("password_hash"));
    }

    public void completeRegistration(String email){db.update("DELETE FROM registration_challenges WHERE email=?",email);}

    @Scheduled(fixedDelay=60000)
    public void clearExpiredRegistrations(){db.update("DELETE FROM registration_challenges WHERE expires_at<=now()");}

    public void send(UUID user,String email){
        if(!enabled)throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"Email verification is unavailable");
        if(Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM email_verification_codes WHERE user_id=? AND sent_at>now()-interval '60 seconds')",Boolean.class,user)))
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,"Wait 60 seconds before requesting another verification code");
        String code=newCode();
        db.update("INSERT INTO email_verification_codes(user_id,code_hash,expires_at) VALUES (?,?,now()+interval '10 minutes') ON CONFLICT(user_id) DO UPDATE SET code_hash=excluded.code_hash,expires_at=excluded.expires_at,sent_at=now(),failed_attempts=0",user,hash(user,code));
        sendCode(email,code);
    }

    private String newCode(){return String.format(java.util.Locale.ROOT,"%06d",random.nextInt(1000000));}

    private void sendCode(String email,String code){
        SimpleMailMessage message=new SimpleMailMessage();
        message.setFrom(sender);message.setTo(email);message.setSubject("Online Judge | Verify your email address");
        message.setText("Hello,\n\nThis email is from us, the Online Judge platform.\n\nYour email verification code is: "+code+"\n\nEnter this six-digit code on the Online Judge verification screen. It expires in 10 minutes. If you did not create an account, you can ignore this email.\n\nRegards,\nThe Online Judge team");
        try{mail.send(message);}catch(org.springframework.mail.MailException ex){throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,"Verification email could not be sent. Please try again later.");}
    }

    public void verify(UUID user,String code){
        var pending=db.queryForList("SELECT code_hash,failed_attempts,expires_at>now() AS valid FROM email_verification_codes WHERE user_id=? FOR UPDATE",user);
        if(pending.isEmpty()||!Boolean.TRUE.equals(pending.getFirst().get("valid"))||(int)pending.getFirst().get("failed_attempts")>=5)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Code expired or attempts exhausted. Request a new code.");
        if(!matches(user,code,(String)pending.getFirst().get("code_hash"))){
            db.update("UPDATE email_verification_codes SET failed_attempts=failed_attempts+1 WHERE user_id=?",user);
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Incorrect verification code");
        }
        db.update("UPDATE users SET email_verified_at=now() WHERE id=?",user);
        db.update("DELETE FROM email_verification_codes WHERE user_id=?",user);
    }

    private boolean matches(UUID identifier,String code,String expected){
        return MessageDigest.isEqual(hash(identifier,code).getBytes(StandardCharsets.UTF_8),expected.getBytes(StandardCharsets.UTF_8));
    }

    private String hash(UUID user,String code){
        try{Mac mac=Mac.getInstance("HmacSHA256");mac.init(new SecretKeySpec(secret,"HmacSHA256"));return HexFormat.of().formatHex(mac.doFinal(("email-verification:"+user+":"+code).getBytes(StandardCharsets.UTF_8)));}
        catch(java.security.GeneralSecurityException ex){throw new IllegalStateException(ex);}
    }
}
