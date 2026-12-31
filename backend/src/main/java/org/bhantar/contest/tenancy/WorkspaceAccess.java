package org.bhantar.contest.tenancy;

import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class WorkspaceAccess {
    private final JdbcTemplate db;

    public WorkspaceAccess(JdbcTemplate db) {
        this.db = db;
    }

    public UUID ownedWorkspace(UUID userId) {
        return db.queryForList("""
            SELECT w.id FROM contest_maker_workspaces w
            JOIN workspace_memberships m ON m.workspace_id=w.id AND m.user_id=w.owner_id
            JOIN users u ON u.id=m.user_id AND u.status='ACTIVE'
            JOIN user_roles ur ON ur.user_id=u.id AND ur.role_key='PERSONAL_CONTEST_MAKER'
            WHERE w.owner_id=?
            """, UUID.class, userId).stream().findFirst()
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Workspace unavailable"));
    }
}
