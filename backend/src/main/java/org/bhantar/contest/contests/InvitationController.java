package org.bhantar.contest.contests;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.bhantar.contest.tenancy.SubscriptionService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1")
public class InvitationController {
    private static final SecureRandom RANDOM = new SecureRandom();
    private final JdbcTemplate db;
    private final PrivateContestAccess access;
    private final InvitationMailService mail;
    private final SubscriptionService subscriptions;

    public InvitationController(JdbcTemplate db,PrivateContestAccess access,InvitationMailService mail,SubscriptionService subscriptions) {
        this.db=db; this.access=access; this.mail=mail;this.subscriptions=subscriptions;
    }

    public record Recipient(String email,String userId,String name) {}
    public record ImportRequest(@Size(max=200000) String csv,@Size(max=500) List<Recipient> recipients) {}
    public record Redeem(@NotBlank @Size(max=128) String token) {}

    @GetMapping("/assessment-contests/{id}/invitations")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','PERSONAL_CONTEST_MAKER')")
    public List<Map<String,Object>> list(@PathVariable UUID id,JwtAuthenticationToken auth) {
        access.owned(id,access.scope(auth),false);
        return db.queryForList("SELECT i.id,i.email,i.user_id,i.display_name,i.expires_at,i.accepted_at,CASE WHEN o.id IS NULL THEN NULL WHEN o.published_at IS NULL THEN 'QUEUED' ELSE o.payload_json->>'status' END AS delivery_status FROM contest_invitations i LEFT JOIN outbox_events o ON o.aggregate_id=i.id AND o.event_type='INVITATION_EMAIL' WHERE i.contest_id=? ORDER BY i.created_at,i.id LIMIT 500",id);
    }

    @PostMapping("/assessment-contests/{id}/invitations/preview")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','PERSONAL_CONTEST_MAKER')")
    public Map<String,Object> preview(@PathVariable UUID id,@Valid @RequestBody ImportRequest request,JwtAuthenticationToken auth) {
        access.owned(id,access.scope(auth),false);
        return summarize(validate(id,request));
    }

    @PostMapping("/assessment-contests/{id}/invitations")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','PERSONAL_CONTEST_MAKER')")
    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> upload(@PathVariable UUID id,@Valid @RequestBody ImportRequest request,JwtAuthenticationToken auth) throws Exception {
        UUID scope=access.scope(auth);
        subscriptions.requireActive(scope);
        Map<String,Object> contest=access.lockDraft(id,scope);
        List<Map<String,Object>> rows=validate(id,request);
        for(Map<String,Object> row:rows) {
            if(!"VALID".equals(row.get("status"))) continue;
            byte[] secret=new byte[32]; RANDOM.nextBytes(secret);
            String token=Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
            UUID invitation=UUID.randomUUID();
            db.update("INSERT INTO contest_invitations(id,contest_id,email,user_id,display_name,token_hash,expires_at) VALUES (?,?,?,?,?,?,?)",
                invitation,id,row.get("email"),row.get("userId"),row.get("name"),hash(token),contest.get("ends_at"));
            row.put("invitationId",invitation);
            row.put("status","IMPORTED");
            if(row.get("userId")==null){row.put("invitationToken",token);mail.queue(invitation,token);}
        }
        return summarize(rows);
    }

    @GetMapping("/invitations")
    public List<Map<String,Object>> invited(JwtAuthenticationToken auth) {
        return db.queryForList("""
            SELECT c.id,c.slug,c.title,c.description,c.instructions,c.status,c.starts_at,c.ends_at,c.format,c.visibility,c.attempt_duration_seconds,
            c.proctoring_policy::text AS proctoring_policy,i.id AS invitation_id,(i.accepted_at IS NOT NULL) AS accepted,
            c.results_released
            FROM contest_invitations i JOIN contests c ON c.id=i.contest_id
            WHERE i.user_id=? AND c.status IN ('SCHEDULED','RUNNING','ENDED')
            AND (i.expires_at>now() OR i.accepted_at IS NOT NULL)
            ORDER BY c.starts_at DESC
            """,UUID.fromString(auth.getName()));
    }

    @PostMapping("/invitations/{id}/accept")
    @Transactional
    public Map<String,Object> accept(@PathVariable UUID id,JwtAuthenticationToken auth) {
        UUID user=UUID.fromString(auth.getName());
        Map<String,Object> invitation=db.queryForList("""
            SELECT i.contest_id,c.workspace_id FROM contest_invitations i JOIN contests c ON c.id=i.contest_id WHERE i.id=? AND i.user_id=?
            AND i.expires_at>now() AND c.status IN ('SCHEDULED','RUNNING') FOR UPDATE OF i
            """,id,user).stream().findFirst().orElseThrow(InvitationController::unavailable);
        UUID contest=(UUID)invitation.get("contest_id");
        subscriptions.requireActive((UUID)invitation.get("workspace_id"));
        register(id,contest,user);
        return Map.of("contestId",contest,"status","ACCEPTED");
    }

    @PostMapping("/invitations/redeem")
    @Transactional
    public Map<String,Object> redeem(@Valid @RequestBody Redeem request,JwtAuthenticationToken auth) throws Exception {
        UUID user=UUID.fromString(auth.getName());
        Map<String,Object> invitation=db.queryForList("""
            SELECT i.id,i.contest_id,c.workspace_id FROM contest_invitations i JOIN users u ON u.id=? AND lower(u.email)=i.email AND u.status='ACTIVE'
            JOIN contests c ON c.id=i.contest_id WHERE i.token_hash=? AND (i.user_id IS NULL OR i.user_id=u.id)
            AND i.expires_at>now() AND c.status IN ('SCHEDULED','RUNNING') FOR UPDATE OF i
            """,user,hash(request.token())).stream().findFirst().orElseThrow(InvitationController::unavailable);
        UUID id=(UUID)invitation.get("id"), contest=(UUID)invitation.get("contest_id");
        subscriptions.requireActive((UUID)invitation.get("workspace_id"));
        register(id,contest,user);
        return Map.of("contestId",contest,"status","ACCEPTED");
    }

    @GetMapping("/invitations/results/{contest}")
    public Map<String,Object> results(@PathVariable UUID contest,JwtAuthenticationToken auth) {
        UUID user=UUID.fromString(auth.getName());
        Map<String,Object> result=db.queryForList("""
            SELECT a.status,a.completed_at,coalesce(s.points,0) AS points,coalesce(s.solved,0) AS solved
            FROM contest_attempts a JOIN contests c ON c.id=a.contest_id LEFT JOIN standings s ON s.contest_id=a.contest_id AND s.user_id=a.user_id
            WHERE a.contest_id=? AND a.user_id=? AND c.visibility='PRIVATE' AND c.results_released
            """,contest,user).stream().findFirst().orElseThrow(InvitationController::unavailable);
        result.put("mcq_results",db.queryForList("SELECT p.slug,r.explanation,m.is_correct,r.mcq_correct_options::text AS correct_options,r.mcq_options::text AS options,CASE WHEN m.is_correct THEN cp.points ELSE -cp.negative_points END AS marks FROM mcq_contest_answers m JOIN contest_problems cp ON cp.contest_id=m.contest_id AND cp.problem_revision_id=m.problem_revision_id JOIN problem_revisions r ON r.id=m.problem_revision_id JOIN problems p ON p.id=r.problem_id WHERE m.contest_id=? AND m.user_id=? ORDER BY cp.position",contest,user));
        return result;
    }

    private void register(UUID invitation,UUID contest,UUID user) {
        db.update("UPDATE contest_invitations SET user_id=?,accepted_at=coalesce(accepted_at,now()) WHERE id=?",user,invitation);
        db.update("INSERT INTO registrations(contest_id,user_id) VALUES (?,?) ON CONFLICT(contest_id,user_id) DO UPDATE SET status='ACTIVE'",contest,user);
    }

    private List<Map<String,Object>> validate(UUID contest,ImportRequest request) {
        if((request.csv()==null)==(request.recipients()==null)) throw new IllegalArgumentException("Provide either CSV or recipients");
        List<Recipient> recipients=request.csv()==null?request.recipients():parseCsv(request.csv());
        if(recipients.isEmpty()||recipients.size()>500) throw new IllegalArgumentException("Provide 1–500 recipients");
        List<Map<String,Object>> existing=db.queryForList("SELECT email,user_id FROM contest_invitations WHERE contest_id=?",contest);
        Set<String> seen=new HashSet<>();
        for(Map<String,Object> row:existing) seen.add((String)row.get("email"));
        List<Map<String,Object>> result=new ArrayList<>();
        int rowNumber=0;
        for(Recipient recipient:recipients) {
            Map<String,Object> row=new LinkedHashMap<>(); row.put("row",++rowNumber);
            String email=recipient==null?"":normalize(recipient.email());
            String inputId=recipient==null?"":normalize(recipient.userId());
            String name=recipient==null||recipient.name()==null?"":recipient.name().trim();
            row.put("email",email); row.put("name",name);
            if((email.isEmpty()&&inputId.isEmpty())||(!email.isEmpty()&&(email.length()>320||!email.matches("[^\\s@]+@[^\\s@]+\\.[^\\s@]+")))||name.length()>160) {
                invalid(row,"Invalid recipient"); result.add(row); continue;
            }
            UUID supplied=null;
            if(!inputId.isEmpty()) {
                try { supplied=UUID.fromString(inputId); } catch(IllegalArgumentException ex) { invalid(row,"Invalid user ID"); result.add(row); continue; }
            }
            List<Map<String,Object>> accounts=supplied==null
                ?db.queryForList("SELECT id,email,status FROM users WHERE lower(email)=?",email)
                :db.queryForList("SELECT id,email,status FROM users WHERE id=?",supplied);
            if(supplied!=null&&accounts.size()!=1) { invalid(row,"Unknown user ID"); result.add(row); continue; }
            if(accounts.size()>1) { invalid(row,"Ambiguous account"); result.add(row); continue; }
            if(!accounts.isEmpty()) {
                Map<String,Object> account=accounts.get(0); String registered=normalize((String)account.get("email"));
                if((!email.isEmpty()&&!email.equals(registered))||!"ACTIVE".equals(account.get("status"))) { invalid(row,"Email mismatch or inactive account"); result.add(row); continue; }
                email=registered; row.put("email",email); row.put("userId",account.get("id"));
            }
            if(!seen.add(email)) { row.put("status","DUPLICATE"); row.put("message","Recipient already included"); }
            else { row.put("status","VALID"); row.put("registered",!accounts.isEmpty()); }
            result.add(row);
        }
        return result;
    }

    static List<Recipient> parseCsv(String csv) {
        List<List<String>> records=new ArrayList<>(); List<String> row=new ArrayList<>(); StringBuilder field=new StringBuilder();
        boolean quoted=false, closed=false;
        for(int i=0;i<csv.length();i++) {
            char value=csv.charAt(i);
            if(quoted) {
                if(value=='"') {
                    if(i+1<csv.length()&&csv.charAt(i+1)=='"') { field.append('"'); i++; }
                    else { quoted=false; closed=true; }
                } else field.append(value);
            } else if(value==','||value=='\n'||value=='\r') {
                row.add(field.toString()); field.setLength(0); closed=false;
                if(value!=',') { if(value=='\r'&&i+1<csv.length()&&csv.charAt(i+1)=='\n') i++; records.add(row); row=new ArrayList<>(); }
            } else if(value=='"'&&field.isEmpty()&&!closed) quoted=true;
            else if(closed||value=='"') throw new IllegalArgumentException("Malformed CSV quoting");
            else field.append(value);
        }
        if(quoted) throw new IllegalArgumentException("Unclosed CSV field");
        if(!row.isEmpty()||!field.isEmpty()||closed) { row.add(field.toString()); records.add(row); }
        if(records.isEmpty()) throw new IllegalArgumentException("CSV must contain a header");
        List<String> header=records.remove(0).stream().map(value->normalize(value.replace("\uFEFF",""))).toList();
        Set<String> columns=new HashSet<>(header);
        if(columns.size()!=header.size()||!Set.of("email","user_id","name").containsAll(columns)||(!columns.contains("email")&&!columns.contains("user_id"))) throw new IllegalArgumentException("CSV requires email or user_id columns; name is optional");
        List<Recipient> parsed=new ArrayList<>();
        for(List<String> record:records) {
            if(record.stream().allMatch(String::isBlank)) continue;
            if(record.size()!=header.size()) { parsed.add(new Recipient(null,null,null)); continue; }
            parsed.add(new Recipient(column(header,record,"email"),column(header,record,"user_id"),column(header,record,"name")));
        }
        return parsed;
    }

    private static String column(List<String> header,List<String> record,String name) { int index=header.indexOf(name); return index<0?null:record.get(index); }
    private static String normalize(String value) { return value==null?"":value.trim().toLowerCase(Locale.ROOT); }
    private static void invalid(Map<String,Object> row,String reason) { row.put("status","INVALID"); row.put("message",reason); }
    private static Map<String,Object> summarize(List<Map<String,Object>> rows) {
        long successful=rows.stream().filter(row->List.of("VALID","IMPORTED").contains(row.get("status"))).count();
        return Map.of("rows",rows,"successful",successful,"failed",rows.size()-successful);
    }
    private static String hash(String token) throws Exception { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8))); }
    private static ResponseStatusException unavailable() { return new ResponseStatusException(HttpStatus.NOT_FOUND,"Invitation unavailable"); }
}
