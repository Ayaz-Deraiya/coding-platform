package org.bhantar.contest.proctoring;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.bhantar.contest.contests.AttemptService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/proctoring")
public class ProctoringController {
    private static final Set<String> EVENTS=Set.of("TAB_HIDDEN","FULLSCREEN_EXIT","WINDOW_BLUR","PAGE_RELOAD","NETWORK_DOWN","CAMERA_INTERRUPTION","CAMERA_PERMISSION","RECONNECTED","FACE_ABSENCE","MULTIPLE_FACES","FACE_MISMATCH","BASELINE_UNAVAILABLE","INITIAL_PHOTO","SCHEDULED_PHOTO","PHOTO_FAILED","MONITORING_UNAVAILABLE");
    private final JdbcTemplate db;private final ObjectMapper json;private final AttemptService attempts;private final ProctorSessionAccess access;
    public ProctoringController(JdbcTemplate db,ObjectMapper json,AttemptService attempts,ProctorSessionAccess access){this.db=db;this.json=json;this.attempts=attempts;this.access=access;}
    public record Open(@NotNull UUID contestId){}
    public record Signed(@NotBlank @Size(max=65536) String payload,@NotBlank @Size(max=128) String signature){}
    public record Event(UUID id,long sequence,String type,long startedAt,long endedAt,Double confidence,Double imageQuality,String reason){}
    public record Metrics(long availableMs,long singleFaceMs,long usableMs,long monitoredMs,long unmonitoredMs,long faceAbsenceMs,int faceAbsenceCount,int mismatchCount,int multipleFaceCount){}
    public record Batch(UUID batchId,List<Event> events,Metrics metrics,long timestamp){}

    @PostMapping("/sessions")
    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> open(@Valid @RequestBody Open request,JwtAuthenticationToken auth)throws Exception{
        UUID user=UUID.fromString(auth.getName()),attempt=attempts.requireActive(request.contestId(),user);
        Map<String,Object> row=db.queryForMap("SELECT a.proctoring_consented_at,c.proctoring_policy::text AS policy FROM contest_attempts a JOIN contests c ON c.id=a.contest_id WHERE a.id=?",attempt);
        ProctoringPolicy policy=access.policy((String)row.get("policy"));
        if(!policy.enabled()||row.get("proctoring_consented_at")==null)throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Monitoring consent required");
        db.update("UPDATE proctoring_sessions SET closed_at=now() WHERE attempt_id=? AND closed_at IS NULL",attempt);
        UUID session=UUID.randomUUID();
        db.update("INSERT INTO proctoring_sessions(id,attempt_id,expires_at) SELECT ?,id,least(expires_at,now()+interval '10 minutes') FROM contest_attempts WHERE id=?",session,attempt);
        boolean initial=Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM proctoring_photos WHERE attempt_id=? AND kind='INITIAL_PHOTO')",Boolean.class,attempt));
        return Map.of("sessionId",session,"key",access.sessionKeyEncoded(session,attempt),"expiresAt",db.queryForObject("SELECT expires_at FROM proctoring_sessions WHERE id=?",Timestamp.class,session),"policy",policy,"initialPhotoTaken",initial);
    }

    @PostMapping("/sessions/{id}/events")
    @Transactional(rollbackFor=Exception.class)
    public ResponseEntity<Map<String,Object>> events(@PathVariable UUID id,@Valid @RequestBody Signed signed,JwtAuthenticationToken auth)throws Exception{
        Map<String,Object> session=access.active(id,UUID.fromString(auth.getName()),true);
        UUID attempt=(UUID)session.get("attempt_id");
        byte[] provided;
        try{provided=Base64.getUrlDecoder().decode(signed.signature());}catch(IllegalArgumentException ex){provided=new byte[0];}
        if(!MessageDigest.isEqual(provided,ProctorSessionAccess.mac(access.sessionKey(id,attempt),signed.payload()))){
            db.update("UPDATE proctoring_sessions SET invalid_signatures=invalid_signatures+1 WHERE id=?",id);
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("message","Invalid monitoring signature"));
        }
        Batch batch;try{batch=json.readValue(signed.payload(),Batch.class);}catch(Exception ex){throw new IllegalArgumentException("Invalid telemetry payload");}
        if(batch.batchId()==null||batch.events()==null||batch.events().size()>50||batch.timestamp()<Instant.now().minusSeconds(180).toEpochMilli()||batch.timestamp()>Instant.now().plusSeconds(30).toEpochMilli())throw new IllegalArgumentException("Invalid telemetry batch");
        String payloadHash=hash(signed.payload());
        List<Map<String,Object>> prior=db.queryForList("SELECT session_id,payload_hash,acknowledged_sequence,score FROM proctoring_batches WHERE id=?",batch.batchId());
        if(!prior.isEmpty()){
            Map<String,Object> old=prior.get(0);if(!id.equals(old.get("session_id"))||!payloadHash.equals(old.get("payload_hash")))throw new ResponseStatusException(HttpStatus.CONFLICT,"Telemetry batch replay mismatch");
            return ResponseEntity.ok(ack(((Number)old.get("acknowledged_sequence")).longValue(),(Integer)old.get("score")));
        }
        long last=((Number)session.get("last_sequence")).longValue();int gaps=0;
        long attemptStart=((Timestamp)session.get("started_at")).getTime();long now=System.currentTimeMillis();
        ProctoringPolicy policy=access.policy((String)session.get("policy"));
        for(Event event:batch.events()){
            validate(event,policy,attemptStart,now);
            String hash=hash(json.writeValueAsString(event));
            if(event.sequence()<=last){
                if(!Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM proctoring_events WHERE id=? AND session_id=? AND sequence=? AND event_hash=?)",Boolean.class,event.id(),id,event.sequence(),hash)))throw new ResponseStatusException(HttpStatus.CONFLICT,"Telemetry replay or sequence conflict");
                continue;
            }
            if(event.sequence()>last+1)gaps++;
            db.update("INSERT INTO proctoring_events(id,session_id,sequence,event_type,started_at,ended_at,duration_ms,confidence,image_quality,reason,event_hash) VALUES (?,?,?,?,?,?,?,?,?,?,?)",event.id(),id,event.sequence(),event.type(),new Timestamp(event.startedAt()),new Timestamp(event.endedAt()),event.endedAt()-event.startedAt(),event.confidence(),event.imageQuality(),event.reason(),hash);
            last=event.sequence();
        }
        Integer score=null;
        if(batch.metrics()!=null){
            Metrics m=batch.metrics();score=validateMetrics(id,m,policy,now-attemptStart+30000);
            db.update("INSERT INTO proctoring_metrics(id,session_id,available_ms,single_face_ms,usable_ms,monitored_ms,unmonitored_ms,face_absence_ms,face_absence_count,mismatch_count,multiple_face_count,score) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",UUID.randomUUID(),id,m.availableMs(),m.singleFaceMs(),m.usableMs(),m.monitoredMs(),m.unmonitoredMs(),m.faceAbsenceMs(),m.faceAbsenceCount(),m.mismatchCount(),m.multipleFaceCount(),score);
        }
        db.update("UPDATE proctoring_sessions SET last_sequence=?,sequence_gaps=sequence_gaps+?,last_heartbeat=now() WHERE id=?",last,gaps,id);
        db.update("INSERT INTO proctoring_batches(id,session_id,payload_hash,acknowledged_sequence,score) VALUES (?,?,?,?,?)",batch.batchId(),id,payloadHash,last,score);
        return ResponseEntity.ok(ack(last,score));
    }

    private static Map<String,Object> ack(long last,Integer score){Map<String,Object> result=new LinkedHashMap<>();result.put("acknowledgedSequence",last);result.put("score",score);return result;}
    private static void validate(Event event,ProctoringPolicy policy,long earliest,long now){
        if(event==null||event.id()==null||event.sequence()<1||event.sequence()>1000000||!EVENTS.contains(event.type())||event.startedAt()<earliest-5000||event.endedAt()<event.startedAt()||event.endedAt()>now+30000||!unit(event.confidence())||!unit(event.imageQuality())||(event.reason()!=null&&event.reason().length()>160))throw new IllegalArgumentException("Invalid monitoring event");
        if((event.type().equals("INITIAL_PHOTO")&&!policy.baseline())||(event.type().equals("SCHEDULED_PHOTO")&&!policy.periodicPhotos())||(event.type().equals("FACE_MISMATCH")&&!policy.baseline())||(event.type().equals("TAB_HIDDEN")&&!policy.tabSwitch())||(event.type().equals("FULLSCREEN_EXIT")&&!policy.fullscreen()))throw new IllegalArgumentException("Event is disabled by the assessment policy");
    }
    private Integer validateMetrics(UUID session,Metrics m,ProctoringPolicy policy,long max){
        long total=m.monitoredMs()+m.unmonitoredMs();
        if(m.availableMs()<0||m.singleFaceMs()<0||m.usableMs()<0||m.monitoredMs()<0||m.unmonitoredMs()<0||m.faceAbsenceMs()<0||m.faceAbsenceCount()<0||m.mismatchCount()<0||m.multipleFaceCount()<0||total<0||total>max||m.availableMs()>total||m.singleFaceMs()>m.monitoredMs()||m.usableMs()>m.monitoredMs()||m.faceAbsenceMs()>m.monitoredMs())throw new IllegalArgumentException("Invalid camera metrics");
        List<Map<String,Object>> previous=db.queryForList("SELECT available_ms,single_face_ms,usable_ms,monitored_ms,unmonitored_ms,face_absence_ms,face_absence_count,mismatch_count,multiple_face_count FROM proctoring_metrics WHERE session_id=? ORDER BY reported_at DESC LIMIT 1",session);
        if(!previous.isEmpty()){
            Map<String,Object> p=previous.get(0);
            if(m.availableMs()<number(p,"available_ms")||m.singleFaceMs()<number(p,"single_face_ms")||m.usableMs()<number(p,"usable_ms")||m.monitoredMs()<number(p,"monitored_ms")||m.unmonitoredMs()<number(p,"unmonitored_ms")||m.faceAbsenceMs()<number(p,"face_absence_ms")||m.faceAbsenceCount()<number(p,"face_absence_count")||m.mismatchCount()<number(p,"mismatch_count")||m.multipleFaceCount()<number(p,"multiple_face_count"))throw new ResponseStatusException(HttpStatus.CONFLICT,"Monitoring metrics cannot decrease within a session");
        }
        if(!policy.camera()||!policy.facePresence()||m.monitoredMs()<10000||total==0)return null;
        return (int)Math.round((policy.availabilityWeight()*m.availableMs()+policy.singleFaceWeight()*m.singleFaceMs()+policy.usableWeight()*m.usableMs())/(double)total);
    }
    private static long number(Map<String,Object> p,String key){return ((Number)p.get(key)).longValue();}
    private static boolean unit(Double value){return value==null||Double.isFinite(value)&&value>=0&&value<=1;}
    private static String hash(String text)throws Exception{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));}
}
