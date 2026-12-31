package org.bhantar.contest.ai;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/admin/ai")
@PreAuthorize("hasRole('SUPER_ADMIN')")
public class AiAdministrationController {
    private final JdbcTemplate db;
    private final AiQueueService queue;
    private final String baseUrl;
    public AiAdministrationController(JdbcTemplate db,AiQueueService queue,@Value("${app.ai.base-url}") String baseUrl){this.db=db;this.queue=queue;this.baseUrl=baseUrl;}
    public record Settings(@NotBlank String provider,@NotBlank @Size(max=200) String model,@NotNull @DecimalMin("0.0") @DecimalMax("2.0") BigDecimal temperature,
                           @Min(1) @Max(32768) int maxOutputTokens,@Min(0) @Max(32768) int reasoningBudget,@Min(5) @Max(180) int timeoutSeconds,
                           @Min(1) @Max(1000) int requestsPerMinute,@Min(1024) @Max(32000) int contextTokens,@Min(1) @Max(1000) int contestantAllowance) {}
    @GetMapping
    public Map<String,Object> settings(){
        Map<String,Object> result=db.queryForMap("SELECT provider,model,temperature,max_output_tokens,reasoning_budget,timeout_seconds,requests_per_minute,context_tokens,contestant_allowance FROM ai_settings WHERE singleton");
        result.put("base_url",baseUrl);result.put("configured",queue.configured((String)result.get("provider")));
        result.put("usage",db.queryForMap("SELECT count(*) AS upstream_requests,count(*) FILTER(WHERE error_code IS NOT NULL) AS failures,coalesce(sum(prompt_tokens),0) AS prompt_tokens,coalesce(sum(output_tokens),0) AS output_tokens FROM ai_dispatches"));
        result.put("queue",db.queryForList("SELECT status,count(*) AS count FROM ai_requests GROUP BY status ORDER BY status"));
        return result;
    }
    @PutMapping
    @Transactional
    public Map<String,Object> update(@Valid @RequestBody Settings settings,JwtAuthenticationToken auth){
        if(!List.of("nvidia","openai-compatible").contains(settings.provider())||settings.reasoningBudget()>settings.maxOutputTokens()
            ||("nvidia".equals(settings.provider())&&(settings.temperature().signum()<=0||settings.temperature().compareTo(BigDecimal.ONE)>0)))throw new IllegalArgumentException("Invalid provider configuration");
        db.update("UPDATE ai_settings SET provider=?,model=?,temperature=?,max_output_tokens=?,reasoning_budget=?,timeout_seconds=?,requests_per_minute=?,context_tokens=?,contestant_allowance=? WHERE singleton",settings.provider(),settings.model(),settings.temperature(),settings.maxOutputTokens(),settings.reasoningBudget(),settings.timeoutSeconds(),settings.requestsPerMinute(),settings.contextTokens(),settings.contestantAllowance());
        db.update("INSERT INTO audit_events(id,actor_id,action,target_type,target_id,metadata_json) VALUES (?,?,'AI_SETTINGS_UPDATED','platform',?,jsonb_build_object('provider',?,'rate',?))",UUID.randomUUID(),UUID.fromString(auth.getName()),new UUID(0,0),settings.provider(),settings.requestsPerMinute());
        return settings();
    }
}
