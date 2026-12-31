package org.bhantar.contest.proctoring;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import org.bhantar.contest.tenancy.SubscriptionService;

@RestController
@RequestMapping("/api/v1/proctoring")
public class PhotoController {
    private final JdbcTemplate db;private final ProctorSessionAccess access;private final EvidenceStore store;private final SubscriptionService subscriptions;
    public PhotoController(JdbcTemplate db,ProctorSessionAccess access,EvidenceStore store,SubscriptionService subscriptions){this.db=db;this.access=access;this.store=store;this.subscriptions=subscriptions;}

    @PostMapping(path="/sessions/{session}/photos",consumes=MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> upload(@PathVariable UUID session,@RequestPart("eventId") String eventId,@RequestPart("file") MultipartFile file,JwtAuthenticationToken auth)throws Exception{
        UUID event=UUID.fromString(eventId);Map<String,Object> current=access.active(session,UUID.fromString(auth.getName()),true);UUID attempt=(UUID)current.get("attempt_id");
        ProctoringPolicy policy=access.policy((String)current.get("policy"));
        String kind=db.queryForList("SELECT event_type FROM proctoring_events WHERE id=? AND session_id=?",String.class,event,session).stream().findFirst().orElseThrow(PhotoController::unavailable);
        if(!policy.camera()||!(kind.equals("INITIAL_PHOTO")&&policy.baseline()||kind.equals("SCHEDULED_PHOTO")&&policy.periodicPhotos()||kind.equals("FACE_MISMATCH")&&policy.baseline()))throw unavailable();
        var duplicate=db.queryForList("SELECT id FROM proctoring_photos WHERE event_id=?",UUID.class,event);if(!duplicate.isEmpty())return Map.of("id",duplicate.get(0));
        int cooldown=kind.equals("SCHEDULED_PHOTO")?policy.photoInterval()-2:policy.incidentCooldownSeconds();
        if(kind.equals("INITIAL_PHOTO")&&Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM proctoring_photos WHERE attempt_id=? AND kind='INITIAL_PHOTO')",Boolean.class,attempt)))throw new ResponseStatusException(HttpStatus.CONFLICT,"Initial evidence already captured");
        if(!kind.equals("INITIAL_PHOTO")&&Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM proctoring_photos WHERE attempt_id=? AND kind=? AND created_at>now()-make_interval(secs=>?))",Boolean.class,attempt,kind,cooldown)))throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,"Photograph interval has not elapsed");
        byte[] image=store.validateJpeg(file);subscriptions.reserveAssessmentStorage((UUID)current.get("workspace_id"),image.length);UUID id=UUID.randomUUID();String key=store.write(id,image);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){@Override public void afterCompletion(int status){if(status!=STATUS_COMMITTED)try{store.delete(key);}catch(Exception ignored){}}});
        db.update("INSERT INTO proctoring_photos(id,attempt_id,event_id,kind,storage_key,byte_size,expires_at) VALUES (?,?,?,?,?,?,now()+make_interval(days=>?))",id,attempt,event,kind,key,image.length,policy.retentionDays());
        return Map.of("id",id);
    }

    @PostMapping("/photos/{id}/view-link")
    @Transactional
    public Map<String,Object> link(@PathVariable UUID id,@RequestBody(required=false) Map<String,String> body,JwtAuthenticationToken auth)throws Exception{
        UUID viewer=UUID.fromString(auth.getName());Map<String,Object> photo=authorized(id,viewer);
        String reason=body==null||body.get("purpose")==null?"":body.get("purpose").trim();
        if(Boolean.TRUE.equals(photo.get("super_admin"))&&photo.get("workspace_id")!=null&&(reason.length()<5||reason.length()>500))throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Administrative support purpose is required");
        Instant expires=Instant.now().plusSeconds(90);String token=access.viewingToken(id,viewer,expires);
        db.update("INSERT INTO audit_events(id,actor_id,action,target_type,target_id,metadata_json) VALUES (?,?,'PHOTO_VIEW_LINK','photo',?,jsonb_build_object('purpose',?))",UUID.randomUUID(),viewer,id,reason);
        return Map.of("path","/proctoring/photos/"+id+"/view?viewer="+viewer+"&expires="+expires.getEpochSecond()+"&token="+token,"expiresAt",expires.toString());
    }

    @GetMapping("/photos/{id}/view")
    public ResponseEntity<byte[]> view(@PathVariable UUID id,@RequestParam UUID viewer,@RequestParam long expires,@RequestParam String token)throws Exception{
        Instant expiration=Instant.ofEpochSecond(expires);if(expiration.isBefore(Instant.now())||expiration.isAfter(Instant.now().plusSeconds(100))||!MessageDigest.isEqual(access.viewingToken(id,viewer,expiration).getBytes(StandardCharsets.UTF_8),token.getBytes(StandardCharsets.UTF_8)))throw unavailable();
        Map<String,Object> photo=authorized(id,viewer);byte[] content=store.read(id,(String)photo.get("storage_key"));
        db.update("INSERT INTO audit_events(id,actor_id,action,target_type,target_id,metadata_json) VALUES (?,?,'PHOTO_VIEWED','photo',?,'{}')",UUID.randomUUID(),viewer,id);
        return ResponseEntity.ok().contentType(MediaType.IMAGE_JPEG).header("Cache-Control","private, no-store").header("Content-Disposition","inline; filename=\"evidence.jpg\"").body(content);
    }

    private Map<String,Object> authorized(UUID photo,UUID viewer){
        return db.queryForList("""
            SELECT p.storage_key,c.workspace_id,EXISTS(SELECT 1 FROM user_roles ur WHERE ur.user_id=u.id AND ur.role_key='SUPER_ADMIN') AS super_admin
            FROM proctoring_photos p JOIN contest_attempts a ON a.id=p.attempt_id JOIN contests c ON c.id=a.contest_id JOIN users u ON u.id=? AND u.status='ACTIVE'
            WHERE p.id=? AND p.expires_at>now() AND (EXISTS(SELECT 1 FROM user_roles ur WHERE ur.user_id=u.id AND ur.role_key='SUPER_ADMIN') OR
              EXISTS(SELECT 1 FROM contest_maker_workspaces w JOIN user_roles ur ON ur.user_id=w.owner_id AND ur.role_key='PERSONAL_CONTEST_MAKER' WHERE w.id=c.workspace_id AND w.owner_id=u.id))
            """,viewer,photo).stream().findFirst().orElseThrow(PhotoController::unavailable);
    }
    private static ResponseStatusException unavailable(){return new ResponseStatusException(HttpStatus.NOT_FOUND,"Photographic evidence unavailable");}
}
