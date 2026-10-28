package org.bhantar.contest.auth;

import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;

@Configuration
public class AdminBootstrap {
    @Bean ApplicationRunner bootstrapAdmin(JdbcTemplate db, PasswordEncoder encoder,
            @Value("${app.admin-email}") String email, @Value("${app.admin-password}") String password) {
        return args -> {
            if (email.endsWith("@replace-before-deploy.example")) return;
            if (password.length() < 12) throw new IllegalArgumentException("ADMIN_PASSWORD must be at least 12 characters");
            Integer exists = db.queryForObject("SELECT count(*) FROM users WHERE email=?", Integer.class, email);
            if (exists != null && exists == 0) {
                UUID id = UUID.randomUUID();
                db.update("INSERT INTO users(id,handle,email,password_hash) VALUES (?,?,?,?)", id, "Admin", email, encoder.encode(password));
                db.update("INSERT INTO user_roles(user_id,role_key) VALUES (?,'PLATFORM_ADMIN')",id);
                db.update("INSERT INTO user_roles(user_id,role_key) VALUES (?,'AUTHOR')",id);
                db.update("INSERT INTO user_roles(user_id,role_key) VALUES (?,'CONTEST_ADMIN')",id);
            }
        };
    }
}
