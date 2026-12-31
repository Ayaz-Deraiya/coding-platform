package org.bhantar.contest.contests;

import java.util.Map;
import java.util.UUID;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/attempts")
public class AttemptController {
    private final AttemptService attempts;
    public AttemptController(AttemptService attempts) { this.attempts=attempts; }
    public record Start(Boolean consent) {}
    @GetMapping("/{contest}")
    public Map<String,Object> view(@PathVariable UUID contest, JwtAuthenticationToken auth) {
        return attempts.view(contest,UUID.fromString(auth.getName()));
    }
    @PostMapping("/{contest}/start")
    public Map<String,Object> start(@PathVariable UUID contest, @RequestBody(required=false) Start request, JwtAuthenticationToken auth) {
        return attempts.start(contest,UUID.fromString(auth.getName()),request!=null&&Boolean.TRUE.equals(request.consent()));
    }
    @PostMapping("/{contest}/heartbeat")
    public Map<String,Object> heartbeat(@PathVariable UUID contest, JwtAuthenticationToken auth) {
        return attempts.heartbeat(contest,UUID.fromString(auth.getName()));
    }
    @PostMapping("/{contest}/finish")
    public Map<String,Object> finish(@PathVariable UUID contest, JwtAuthenticationToken auth) {
        return attempts.finish(contest,UUID.fromString(auth.getName()));
    }
}
