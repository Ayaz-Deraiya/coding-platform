package org.bhantar.contest.auth;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.transaction.annotation.Transactional;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {
    private final JdbcTemplate db;
    private final PasswordEncoder passwords;
    private final JwtEncoder tokens;
    public AuthController(JdbcTemplate db, PasswordEncoder passwords, JwtEncoder tokens) {
        this.db = db; this.passwords = passwords; this.tokens = tokens;
    }
    public record Register(@NotBlank @Size(min=3,max=64) String handle, @Email @NotBlank String email,
                           @NotBlank @Size(min=12,max=128) String password) {}
    public record Login(@NotBlank String email, @NotBlank String password) {}
    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional
    public Map<String,Object> register(@Valid @RequestBody Register request) {
        if (!request.handle().matches("[A-Za-z0-9_]+")) throw new IllegalArgumentException("Invalid handle");
        UUID id = UUID.randomUUID();
        db.update("INSERT INTO users(id,handle,email,password_hash) VALUES (?,?,?,?)", id,
            request.handle(), request.email().toLowerCase(java.util.Locale.ROOT), passwords.encode(request.password()));
        db.update("INSERT INTO user_roles(user_id,role_key) VALUES (?, 'PARTICIPANT')", id);
        return Map.of("id",id,"handle",request.handle());
    }
    @PostMapping("/login")
    public Map<String,Object> login(@Valid @RequestBody Login request) {
        List<Map<String,Object>> users = db.queryForList("SELECT id,handle,password_hash FROM users WHERE email=? AND status='ACTIVE'",
            request.email().toLowerCase(java.util.Locale.ROOT));
        if (users.size() != 1 || !passwords.matches(request.password(), (String)users.get(0).get("password_hash")))
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid credentials");
        Map<String,Object> user = users.get(0);
        UUID id = (UUID)user.get("id");
        return session(user,id);
    }
    @PostMapping("/refresh")
    public Map<String,Object> refresh(JwtAuthenticationToken auth) {
        UUID id=UUID.fromString(auth.getName());
        List<Map<String,Object>> users=db.queryForList("SELECT id,handle FROM users WHERE id=? AND status='ACTIVE'",id);
        if (users.size()!=1) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,"Account unavailable");
        return session(users.get(0),id);
    }
    private Map<String,Object> session(Map<String,Object> user, UUID id) {
        List<String> roles = db.queryForList("SELECT role_key FROM user_roles WHERE user_id=?", String.class, id);
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder().issuer("contest-platform").subject(id.toString())
            .issuedAt(now).expiresAt(now.plus(15, ChronoUnit.MINUTES)).claim("roles",roles).build();
        String token = tokens.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(),claims)).getTokenValue();
        return Map.of("accessToken",token,"tokenType","Bearer","expiresIn",900,"user",Map.of("id",id,"handle",user.get("handle"),"roles",roles));
    }
}
