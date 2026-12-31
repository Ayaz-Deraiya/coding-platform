package org.bhantar.contest.contests;

import java.util.Map;
import java.util.UUID;
import org.bhantar.contest.tenancy.WorkspaceAccess;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class PrivateContestAccess {
    private final JdbcTemplate db;
    private final WorkspaceAccess workspaces;

    public PrivateContestAccess(JdbcTemplate db, WorkspaceAccess workspaces) {
        this.db=db; this.workspaces=workspaces;
    }

    public UUID scope(JwtAuthenticationToken auth) {
        return auth.getAuthorities().stream().anyMatch(role->role.getAuthority().equals("ROLE_SUPER_ADMIN"))
            ?null:workspaces.ownedWorkspace(UUID.fromString(auth.getName()));
    }

    public Map<String,Object> owned(UUID id,UUID scope,boolean lock) {
        return db.queryForList("SELECT id,status,starts_at,ends_at FROM contests WHERE id=? AND visibility='PRIVATE' AND workspace_id IS NOT DISTINCT FROM ?::uuid"+(lock?" FOR UPDATE":""),id,scope)
            .stream().findFirst().orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"Private contest unavailable"));
    }

    public Map<String,Object> lockDraft(UUID id,UUID scope) {
        Map<String,Object> row=owned(id,scope,true);
        if(!"DRAFT".equals(row.get("status"))) throw new ResponseStatusException(HttpStatus.CONFLICT,"Published contest configuration is immutable");
        return row;
    }
}
