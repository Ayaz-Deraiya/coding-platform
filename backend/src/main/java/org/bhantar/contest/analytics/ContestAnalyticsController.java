package org.bhantar.contest.analytics;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.bhantar.contest.contests.PrivateContestAccess;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/analytics/contests")
@PreAuthorize("hasAnyRole('SUPER_ADMIN','PERSONAL_CONTEST_MAKER')")
public class ContestAnalyticsController {
    private final JdbcTemplate db;private final ContestAnalyticsService analytics;private final PrivateContestAccess access;private final Path root;
    public ContestAnalyticsController(JdbcTemplate db,ContestAnalyticsService analytics,PrivateContestAccess access,@Value("${app.artifact-root}") String root){this.db=db;this.analytics=analytics;this.access=access;this.root=Path.of(root).toAbsolutePath().normalize();}
    public record Review(@NotBlank String decision,@Size(max=1000) String note){}

    @GetMapping("/{id}")
    public Map<String,Object> overview(@PathVariable UUID id,@RequestParam(required=false) String purpose,JwtAuthenticationToken auth){authorize(id,purpose,auth);return analytics.overview(id);}

    @GetMapping("/{id}/participants")
    public List<Map<String,Object>> participants(@PathVariable UUID id,@RequestParam(defaultValue="0") int offset,@RequestParam(defaultValue="25") int limit,@RequestParam(required=false) String purpose,JwtAuthenticationToken auth){authorize(id,purpose,auth);page(offset,limit);return analytics.participants(id,offset,limit);}

    @GetMapping("/{id}/participants/{attempt}")
    public Map<String,Object> participant(@PathVariable UUID id,@PathVariable UUID attempt,@RequestParam(defaultValue="0") int offset,@RequestParam(defaultValue="100") int limit,@RequestParam(required=false) String purpose,JwtAuthenticationToken auth){authorize(id,purpose,auth);requireAttempt(id,attempt);page(offset,limit);return analytics.detail(id,attempt,offset,limit);}

    @GetMapping("/{id}/participants/{attempt}/submissions/{submission}")
    public Map<String,Object> submission(@PathVariable UUID id,@PathVariable UUID attempt,@PathVariable UUID submission,@RequestParam(required=false) String purpose,JwtAuthenticationToken auth)throws Exception{
        authorize(id,purpose,auth);requireAttempt(id,attempt);
        Map<String,Object> result=db.queryForList("SELECT s.id,s.source_key,s.language_profile,s.state,s.verdict,s.submitted_at,p.slug FROM submissions s JOIN problem_revisions r ON r.id=s.problem_revision_id JOIN problems p ON p.id=r.problem_id WHERE s.id=? AND s.contest_attempt_id=? AND s.contest_id=?",submission,attempt,id).stream().findFirst().orElseThrow(ContestAnalyticsController::unavailable);
        Path file=root.resolve((String)result.remove("source_key")).normalize();if(!file.startsWith(root)||!Files.isRegularFile(file))throw unavailable();
        result.put("source_code",Files.readString(file,StandardCharsets.UTF_8));
        audit(UUID.fromString(auth.getName()),"ASSESSMENT_SUBMISSION_VIEWED","submission",submission,purpose);return result;
    }

    @PutMapping("/{id}/events/{event}/review")
    @Transactional
    public Map<String,Object> review(@PathVariable UUID id,@PathVariable UUID event,@Valid @RequestBody Review review,@RequestParam(required=false) String purpose,JwtAuthenticationToken auth){
        authorize(id,purpose,auth);if(!List.of("PENDING","BENIGN","CLARIFICATION","VIOLATION").contains(review.decision()))throw new IllegalArgumentException("Invalid review decision");
        int changed=db.update("UPDATE proctoring_events e SET review_status=? FROM proctoring_sessions ps JOIN contest_attempts a ON a.id=ps.attempt_id WHERE e.id=? AND e.session_id=ps.id AND a.contest_id=?",review.decision(),event,id);
        if(changed==0)throw unavailable();
        UUID actor=UUID.fromString(auth.getName());db.update("INSERT INTO proctoring_reviews(id,event_id,reviewer_id,decision,note) VALUES (?,?,?,?,?)",UUID.randomUUID(),event,actor,review.decision(),review.note()==null?"":review.note());
        audit(actor,"PROCTORING_EVENT_REVIEWED","proctoring_event",event,purpose);return Map.of("id",event,"reviewStatus",review.decision());
    }

    @GetMapping("/{id}/export")
    public ResponseEntity<StreamingResponseBody> export(@PathVariable UUID id,@RequestParam(required=false) String purpose,JwtAuthenticationToken auth){
        authorize(id,purpose,auth);audit(UUID.fromString(auth.getName()),"ASSESSMENT_RESULTS_EXPORTED","contest",id,purpose);
        List<String> columns=List.of("name","user_id","email","assessment_status","total_marks","submission_time","mcq_marks","dsa_marks","repository_marks","tab_switch_count","tab_absence_ms","face_absence_count","face_absence_ms","mismatch_count","multiple_face_count","camera_confidence_score","ai_requests_used","review_status","heartbeat_missing","sequence_gaps","invalid_signatures");
        StreamingResponseBody body=output->{
            output.write((String.join(",",columns)+"\r\n").getBytes(StandardCharsets.UTF_8));
            for(int offset=0;;offset+=100){List<Map<String,Object>> rows=analytics.participants(id,offset,100);for(var row:rows){String line=columns.stream().map(column->csv(row.get(column))).collect(java.util.stream.Collectors.joining(","));output.write((line+"\r\n").getBytes(StandardCharsets.UTF_8));}if(rows.size()<100)break;}
        };
        return ResponseEntity.ok().contentType(MediaType.parseMediaType("text/csv;charset=UTF-8")).header("Content-Disposition","attachment; filename=\"assessment-results.csv\"").header("Cache-Control","no-store").body(body);
    }

    private void authorize(UUID id,String purpose,JwtAuthenticationToken auth){
        Map<String,Object> contest=db.queryForList("SELECT workspace_id FROM contests WHERE id=? AND visibility='PRIVATE'",id).stream().findFirst().orElseThrow(ContestAnalyticsController::unavailable);
        UUID scope=access.scope(auth);boolean admin=auth.getAuthorities().stream().anyMatch(role->role.getAuthority().equals("ROLE_SUPER_ADMIN"));
        if(admin&&contest.get("workspace_id")!=null){if(purpose==null||purpose.trim().length()<5||purpose.length()>500)throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Administrative support purpose is required");audit(UUID.fromString(auth.getName()),"PRIVATE_ASSESSMENT_SUPPORT_VIEW","contest",id,purpose.trim());}
        else if(!Objects.equals(scope,contest.get("workspace_id")))throw unavailable();
    }
    private void requireAttempt(UUID contest,UUID attempt){if(!Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM contest_attempts WHERE id=? AND contest_id=?)",Boolean.class,attempt,contest)))throw unavailable();}
    private void audit(UUID actor,String action,String type,UUID id,String purpose){db.update("INSERT INTO audit_events(id,actor_id,action,target_type,target_id,metadata_json) VALUES (?,?,?,?,?,jsonb_build_object('purpose',?))",UUID.randomUUID(),actor,action,type,id,purpose==null?"":purpose);}
    private static void page(int offset,int limit){if(offset<0||limit<1||limit>100)throw new IllegalArgumentException("Invalid pagination");}
    private static String csv(Object value){String text=value==null?"":value.toString();if(!text.isEmpty()&&"=+-@\t\r\n".indexOf(text.charAt(0))>=0)text="'"+text;return "\""+text.replace("\"","\"\"")+"\"";}
    private static ResponseStatusException unavailable(){return new ResponseStatusException(HttpStatus.NOT_FOUND,"Assessment resource unavailable");}
}
