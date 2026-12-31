package org.bhantar.contest.auth;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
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
    private final CurrentIdentity identities;
    private final EmailVerificationService verification;
    public AuthController(JdbcTemplate db, PasswordEncoder passwords, JwtEncoder tokens, CurrentIdentity identities,EmailVerificationService verification) {
        this.db = db; this.passwords = passwords; this.tokens = tokens; this.identities = identities;
        this.verification=verification;
    }
    public record Register(@NotBlank @Size(min=3,max=64) String handle, @Email @NotBlank @Size(max=320) String email,
                           @NotBlank @Size(max=128) String password) {}
    public record Login(@NotBlank String email, @NotBlank String password) {}
    public record Verify(@Email @NotBlank String email,@jakarta.validation.constraints.Pattern(regexp="[0-9]{6}") @NotBlank String code) {}
    @PostMapping("/register")
    @Transactional
    public ResponseEntity<Map<String,Object>> register(@Valid @RequestBody Register request) {
        if (!request.handle().matches("[A-Za-z0-9_]+")) throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Use letters, numbers, or underscores in your handle");
        if(request.password().getBytes(java.nio.charset.StandardCharsets.UTF_8).length>72)throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Password must not exceed 72 UTF-8 bytes");
        String email=request.email().trim().toLowerCase(java.util.Locale.ROOT);
        UUID legacy=availableAccount(email,request.handle(),verification.enabled());
        String passwordHash=passwords.encode(request.password());
        if(verification.enabled()){
            verification.beginRegistration(email,request.handle(),passwordHash);
            return ResponseEntity.accepted().body(Map.of("verificationRequired",true));
        }
        UUID id=createAccount(email,request.handle(),passwordHash,legacy);
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of("id",id,"handle",request.handle(),"verificationRequired",false));
    }

    @PostMapping("/register/verify")
    @ResponseStatus(HttpStatus.CREATED)
    @Transactional(noRollbackFor=ResponseStatusException.class)
    public Map<String,Object> completeRegistration(@Valid @RequestBody Verify request){
        String email=request.email().trim().toLowerCase(java.util.Locale.ROOT);
        var pending=verification.confirmRegistration(email,request.code());
        UUID legacy=availableAccount(email,pending.handle(),true);
        UUID id=createAccount(email,pending.handle(),pending.passwordHash(),legacy);
        verification.completeRegistration(email);
        return Map.of("id",id,"handle",pending.handle(),"verified",true);
    }

    private UUID availableAccount(String email,String handle,boolean allowUnverified){
        var existing=db.queryForList("SELECT id,email_verified_at,status FROM users WHERE email=?",email);
        UUID legacy=null;
        if(!existing.isEmpty()){
            var account=existing.getFirst();
            if(!allowUnverified||account.get("email_verified_at")!=null||!"ACTIVE".equals(account.get("status")))
                throw new ResponseStatusException(HttpStatus.CONFLICT,"Email is already registered. Sign in instead.");
            legacy=(UUID)account.get("id");
        }
        var handleOwners=db.queryForList("SELECT id FROM users WHERE handle=?",UUID.class,handle);
        if(!handleOwners.isEmpty()&&!handleOwners.getFirst().equals(legacy))
            throw new ResponseStatusException(HttpStatus.CONFLICT,"Handle is already taken. Choose another handle.");
        return legacy;
    }

    private UUID createAccount(String email,String handle,String passwordHash,UUID legacy){
        UUID id=legacy==null?UUID.randomUUID():legacy;
        if(legacy==null){
            if(db.update("INSERT INTO users(id,handle,email,password_hash,email_verified_at) VALUES (?,?,?,?,now()) ON CONFLICT DO NOTHING",id,handle,email,passwordHash)==0){
                availableAccount(email,handle,false);
                throw new ResponseStatusException(HttpStatus.CONFLICT,"Email or handle is already registered");
            }
        }else{
            if(db.update("UPDATE users SET handle=?,password_hash=?,email_verified_at=now() WHERE id=? AND email=? AND email_verified_at IS NULL AND status='ACTIVE'",handle,passwordHash,id,email)==0)
                throw new ResponseStatusException(HttpStatus.CONFLICT,"Email is already registered. Sign in instead.");
            db.update("DELETE FROM email_verification_codes WHERE user_id=?",id);
        }
        db.update("INSERT INTO user_roles(user_id,role_key) VALUES (?, 'PARTICIPANT'), (?, 'CONTESTANT') ON CONFLICT DO NOTHING",id,id);
        return id;
    }
    @PostMapping("/login")
    public Map<String,Object> login(@Valid @RequestBody Login request) {
        List<Map<String,Object>> users = db.queryForList("SELECT id,handle,password_hash,email_verified_at FROM users WHERE email=? AND status='ACTIVE'",
            request.email().toLowerCase(java.util.Locale.ROOT));
        if (users.size() != 1 || !passwords.matches(request.password(), (String)users.get(0).get("password_hash")))
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid credentials");
        Map<String,Object> user = users.get(0);
        if(user.get("email_verified_at")==null)throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Verify your email before signing in");
        UUID id = (UUID)user.get("id");
        return session(user,id);
    }
    @PostMapping("/verify-email")
    @Transactional(noRollbackFor=ResponseStatusException.class)
    public Map<String,Object> verifyEmail(@Valid @RequestBody Verify request){
        var users=db.queryForList("SELECT id,email_verified_at FROM users WHERE email=? AND status='ACTIVE' FOR UPDATE",request.email().toLowerCase(java.util.Locale.ROOT));
        if(users.isEmpty()||users.getFirst().get("email_verified_at")!=null)throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Verification code unavailable");
        verification.verify((UUID)users.getFirst().get("id"),request.code());return Map.of("verified",true);
    }
    @PostMapping("/resend-verification")
    @Transactional
    public Map<String,Object> resend(@Valid @RequestBody Login request){
        String email=request.email().toLowerCase(java.util.Locale.ROOT);
        var users=db.queryForList("SELECT id,password_hash,email_verified_at FROM users WHERE email=? AND status='ACTIVE' FOR UPDATE",email);
        if(users.isEmpty()||!passwords.matches(request.password(),(String)users.getFirst().get("password_hash"))||users.getFirst().get("email_verified_at")!=null)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Verification request unavailable");
        verification.send((UUID)users.getFirst().get("id"),email);return Map.of("sent",true);
    }
    @PostMapping("/refresh")
    public Map<String,Object> refresh(JwtAuthenticationToken auth) {
        UUID id=UUID.fromString(auth.getName());
        List<Map<String,Object>> users=db.queryForList("SELECT id,handle FROM users WHERE id=? AND status='ACTIVE'",id);
        if (users.size()!=1) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED,"Account unavailable");
        return session(users.get(0),id);
    }
    private Map<String,Object> session(Map<String,Object> user, UUID id) {
        List<String> roles = identities.roles(id);
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder().issuer("contest-platform").subject(id.toString())
            .issuedAt(now).expiresAt(now.plus(15, ChronoUnit.MINUTES)).claim("roles",roles).build();
        String token = tokens.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(),claims)).getTokenValue();
        return Map.of("accessToken",token,"tokenType","Bearer","expiresIn",900,"user",Map.of("id",id,"handle",user.get("handle"),"roles",roles));
    }
}
