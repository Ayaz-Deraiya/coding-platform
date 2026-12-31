package org.bhantar.contest.auth;

import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.support.TransactionTemplate;

@Configuration
public class AdminBootstrap {
    @Bean ApplicationRunner bootstrapAdmin(JdbcTemplate db, PasswordEncoder encoder, TransactionTemplate transactions,
            @Value("${app.admin-email}") String email, @Value("${app.admin-password}") String password) {
        return args -> {
            String normalized = email.trim().toLowerCase(java.util.Locale.ROOT);
            if (normalized.endsWith("@replace-before-deploy.example")) return;
            if (password.isBlank()) throw new IllegalArgumentException("ADMIN_PASSWORD must not be blank");
            transactions.executeWithoutResult(status -> {
                db.queryForObject("SELECT singleton FROM platform_settings WHERE singleton FOR UPDATE", Boolean.class);
                var admins = db.queryForList("SELECT u.email FROM users u JOIN user_roles ur ON ur.user_id=u.id WHERE ur.role_key='SUPER_ADMIN'", String.class);
                if (!admins.isEmpty()) {
                    if (!normalized.equals(admins.get(0))) throw new IllegalStateException("Configured admin email does not match the incumbent Super Admin");
                    return;
                }
                if (Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM users WHERE email=?)", Boolean.class, normalized)))
                    throw new IllegalStateException("Configured admin email is already registered; resolve the account before bootstrapping");
                UUID id = UUID.randomUUID();
                db.update("INSERT INTO users(id,handle,email,password_hash) VALUES (?,?,?,?)", id, "Admin", normalized, encoder.encode(password));
                db.update("INSERT INTO user_roles(user_id,role_key) VALUES (?,'SUPER_ADMIN')",id);
                db.update("INSERT INTO user_roles(user_id,role_key) VALUES (?,'PLATFORM_ADMIN')",id);
                db.update("INSERT INTO user_roles(user_id,role_key) VALUES (?,'AUTHOR')",id);
                db.update("INSERT INTO user_roles(user_id,role_key) VALUES (?,'CONTEST_ADMIN')",id);
            });
        };
    }
}
