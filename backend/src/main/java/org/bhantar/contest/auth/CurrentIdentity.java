package org.bhantar.contest.auth;

import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.stereotype.Service;

@Service
public class CurrentIdentity {
    private final JdbcTemplate db;

    public CurrentIdentity(JdbcTemplate db) {
        this.db = db;
    }

    public List<String> roles(UUID userId) {
        List<String> roles = db.queryForList("""
            SELECT ur.role_key FROM users u
            LEFT JOIN user_roles ur ON ur.user_id = u.id
            WHERE u.id = ? AND u.status = 'ACTIVE' AND u.email_verified_at IS NOT NULL
            ORDER BY ur.role_key
            """, String.class, userId);
        if (roles.isEmpty()) throw unavailable();
        // Legacy authorities remain available only for the incumbent Super Admin.
        if (!roles.contains("SUPER_ADMIN")) {
            return roles.stream().filter(role -> "PARTICIPANT".equals(role)
                || "CONTESTANT".equals(role) || "PERSONAL_CONTEST_MAKER".equals(role)).toList();
        }
        return roles.stream().filter(java.util.Objects::nonNull).toList();
    }

    public static OAuth2AuthenticationException unavailable() {
        return new OAuth2AuthenticationException(new OAuth2Error("invalid_token"), "Account unavailable");
    }
}
