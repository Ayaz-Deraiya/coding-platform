package org.bhantar.contest.tenancy;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.bhantar.contest.contests.AttemptService;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/admin")
@PreAuthorize("hasRole('SUPER_ADMIN')")
public class UserAdministrationController {
    private final JdbcTemplate db;

    public UserAdministrationController(JdbcTemplate db) {
        this.db = db;
    }

    public record MakerPermission(@NotNull Boolean enabled) {}
    public record UserStatus(@NotNull Boolean enabled) {}

    @GetMapping(value="/users/export.csv", produces="text/csv")
    public ResponseEntity<byte[]> exportUsers(@RequestParam(defaultValue="") String q) {
        StringBuilder csv=new StringBuilder("id,handle,email,status,created_at,super_admin,contest_maker\r\n");
        for(Map<String,Object> row:userRows(q,null,null)) {
            csv.append(csvRow(row.get("id"),row.get("handle"),row.get("email"),row.get("status"),
                row.get("created_at"),row.get("super_admin"),row.get("contest_maker"))).append("\r\n");
        }
        return ResponseEntity.ok()
            .header(HttpHeaders.CONTENT_DISPOSITION,"attachment; filename=\"users.csv\"")
            .contentType(new MediaType("text","csv",StandardCharsets.UTF_8))
            .cacheControl(CacheControl.noStore())
            .body(csv.toString().getBytes(StandardCharsets.UTF_8));
    }

    @GetMapping("/settings/active-contestants")
    public Map<String,Object> activeContestants() {
        return db.queryForMap("SELECT ? AS \"limit\",(SELECT count(*) FROM active_seat_leases WHERE lease_until>now()) AS active",AttemptService.CONTEST_SEAT_LIMIT);
    }

    @GetMapping("/users")
    public List<Map<String, Object>> users(@RequestParam(defaultValue="0") int offset,
                                          @RequestParam(defaultValue="25") int limit,
                                          @RequestParam(defaultValue="") String q) {
        validatePage(offset, limit);
        return userRows(q,limit,offset);
    }

    @PutMapping("/users/{id}/contest-maker")
    @Transactional
    public Map<String, Object> permission(@PathVariable UUID id, @Valid @RequestBody MakerPermission request,
                                          JwtAuthenticationToken auth) {
        lockManagedUser(id);
        UUID actor = UUID.fromString(auth.getName());
        if (request.enabled()) {
            db.update("INSERT INTO contest_maker_workspaces(id,owner_id) VALUES (?,?) ON CONFLICT(owner_id) DO NOTHING",
                UUID.randomUUID(), id);
            db.update("INSERT INTO workspace_memberships(workspace_id,user_id,membership_role) SELECT id,owner_id,'OWNER' FROM contest_maker_workspaces WHERE owner_id=? ON CONFLICT DO NOTHING", id);
            int changed = db.update("INSERT INTO user_roles(user_id,role_key) VALUES (?,'PERSONAL_CONTEST_MAKER') ON CONFLICT DO NOTHING", id);
            if (changed == 1) audit(actor, id, "CONTEST_MAKER_GRANTED");
        } else {
            int changed = db.update("DELETE FROM user_roles WHERE user_id=? AND role_key='PERSONAL_CONTEST_MAKER'", id);
            if (changed == 1) audit(actor, id, "CONTEST_MAKER_REVOKED");
        }
        return Map.of("userId", id, "enabled", request.enabled());
    }

    @PutMapping("/users/{id}/status")
    @Transactional
    public Map<String, Object> status(@PathVariable UUID id, @Valid @RequestBody UserStatus request,
                                     JwtAuthenticationToken auth) {
        lockManagedUser(id);
        String status = request.enabled() ? "ACTIVE" : "DISABLED";
        int changed = db.update("UPDATE users SET status=? WHERE id=? AND status<>?", status, id, status);
        if (changed == 1) audit(UUID.fromString(auth.getName()), id, request.enabled() ? "USER_ENABLED" : "USER_SUSPENDED");
        return Map.of("userId", id, "status", status);
    }

    @GetMapping("/audit")
    public List<Map<String, Object>> audit(@RequestParam(defaultValue="0") int offset,
                                         @RequestParam(defaultValue="25") int limit) {
        validatePage(offset, limit);
        return db.queryForList("SELECT id,actor_id,action,target_type,target_id,occurred_at,metadata_json::text AS metadata_json FROM audit_events ORDER BY occurred_at DESC,id DESC LIMIT ? OFFSET ?", limit, offset);
    }

    private void lockManagedUser(UUID id) {
        if (db.queryForList("SELECT id FROM users WHERE id=? FOR UPDATE", UUID.class, id).isEmpty())
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "User unavailable");
        if (Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM user_roles WHERE user_id=? AND role_key='SUPER_ADMIN')", Boolean.class, id)))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "The Super Admin account cannot be managed here");
    }

    private void audit(UUID actor, UUID target, String action) {
        db.update("INSERT INTO audit_events(id,actor_id,action,target_type,target_id,metadata_json) VALUES (?,?,?,'user',?,'{}'::jsonb)",
            UUID.randomUUID(), actor, action, target);
    }

    private List<Map<String,Object>> userRows(String search,Integer limit,Integer offset) {
        String term=search==null?"":search.trim();
        if(term.length()>200)throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Search text must be 200 characters or fewer");
        StringBuilder sql=new StringBuilder("""
            SELECT u.id,u.handle,u.email,u.status,u.created_at,
                   EXISTS(SELECT 1 FROM user_roles r WHERE r.user_id=u.id AND r.role_key='SUPER_ADMIN') AS super_admin,
                   EXISTS(SELECT 1 FROM user_roles r WHERE r.user_id=u.id AND r.role_key='PERSONAL_CONTEST_MAKER') AS contest_maker
            FROM users u
            """);
        List<Object> args=new ArrayList<>();
        if(!term.isEmpty()) {
            sql.append(" WHERE strpos(lower(u.handle),lower(?))>0 OR strpos(lower(u.email),lower(?))>0");
            args.add(term);
            args.add(term);
        }
        sql.append(" ORDER BY u.created_at DESC,u.id");
        if(limit!=null&&offset!=null) {
            sql.append(" LIMIT ? OFFSET ?");
            args.add(limit);
            args.add(offset);
        }
        return db.queryForList(sql.toString(),args.toArray());
    }

    private static String csvRow(Object... values) {
        return java.util.Arrays.stream(values).map(UserAdministrationController::csvCell)
            .collect(java.util.stream.Collectors.joining(","));
    }

    private static String csvCell(Object value) {
        String text=value==null?"":value.toString();
        int first=0;
        while(first<text.length()&&Character.isWhitespace(text.charAt(first)))first++;
        if(first<text.length()&&"=+-@".indexOf(text.charAt(first))>=0)text="'"+text;
        return "\""+text.replace("\"","\"\"")+"\"";
    }

    private static void validatePage(int offset, int limit) {
        if (offset < 0 || limit < 1 || limit > 100) throw new IllegalArgumentException("Invalid pagination");
    }
}
