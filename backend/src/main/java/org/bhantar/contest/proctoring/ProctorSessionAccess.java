package org.bhantar.contest.proctoring;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.bhantar.contest.contests.AttemptService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class ProctorSessionAccess {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final AttemptService attempts;
    private final byte[] secret,storageSecret;

    public ProctorSessionAccess(JdbcTemplate db,ObjectMapper json,AttemptService attempts,@Value("${app.jwt-secret}") String secret,@Value("${app.proctoring-storage-secret}") String storageSecret){this.db=db;this.json=json;this.attempts=attempts;this.secret=secret.getBytes(StandardCharsets.UTF_8);this.storageSecret=storageSecret.getBytes(StandardCharsets.UTF_8);}
    public Map<String,Object> active(UUID session,UUID user,boolean lock){
        Map<String,Object> row=db.queryForList("SELECT s.id,s.attempt_id,s.last_sequence,s.expires_at,a.contest_id,a.started_at,a.expires_at AS attempt_expires_at,c.workspace_id,c.proctoring_policy::text AS policy FROM proctoring_sessions s JOIN contest_attempts a ON a.id=s.attempt_id JOIN contests c ON c.id=a.contest_id WHERE s.id=? AND a.user_id=? AND s.closed_at IS NULL AND s.expires_at>now()",session,user).stream().findFirst().orElseThrow(ProctorSessionAccess::unavailable);
        UUID attempt=attempts.requireActive((UUID)row.get("contest_id"),user);
        if(!attempt.equals(row.get("attempt_id")))throw unavailable();
        if(lock){Map<String,Object> current=db.queryForList("SELECT last_sequence FROM proctoring_sessions WHERE id=? AND closed_at IS NULL AND expires_at>now() FOR UPDATE",session).stream().findFirst().orElseThrow(ProctorSessionAccess::unavailable);row.put("last_sequence",current.get("last_sequence"));}
        return row;
    }
    public ProctoringPolicy policy(String value)throws Exception{return value==null||value.equals("{}")?ProctoringPolicy.defaults():json.readValue(value,ProctoringPolicy.class);}
    public byte[] sessionKey(UUID session,UUID attempt)throws Exception{return mac(secret,"proctoring-session:"+session+":"+attempt);}
    public String sessionKeyEncoded(UUID session,UUID attempt)throws Exception{return Base64.getUrlEncoder().withoutPadding().encodeToString(sessionKey(session,attempt));}
    public String viewingToken(UUID photo,UUID viewer,Instant expiry)throws Exception{return Base64.getUrlEncoder().withoutPadding().encodeToString(mac(secret,"photo-view:"+photo+":"+viewer+":"+expiry.getEpochSecond()));}
    public byte[] encryptionKey()throws Exception{return mac(storageSecret,"proctoring-evidence-encryption-v1");}
    static byte[] mac(byte[] key,String text)throws Exception{Mac mac=Mac.getInstance("HmacSHA256");mac.init(new SecretKeySpec(key,"HmacSHA256"));return mac.doFinal(text.getBytes(StandardCharsets.UTF_8));}
    private static ResponseStatusException unavailable(){return new ResponseStatusException(HttpStatus.NOT_FOUND,"Proctoring session unavailable");}
}
