package org.bhantar.contest.analytics;

import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/admin/overview")
@PreAuthorize("hasRole('SUPER_ADMIN')")
public class PlatformOverviewController {
    private final JdbcTemplate db;
    public PlatformOverviewController(JdbcTemplate db){this.db=db;}
    @GetMapping
    public Map<String,Object> overview(){
        Map<String,Object> result=db.queryForMap("""
            SELECT (SELECT count(*) FROM users) AS registered_users,
                (SELECT count(*) FROM users WHERE status='DISABLED') AS suspended_users,
                (SELECT count(*) FROM user_roles ur JOIN users u ON u.id=ur.user_id WHERE role_key='PERSONAL_CONTEST_MAKER' AND u.status='ACTIVE') AS contest_makers,
                (SELECT count(*) FROM contests WHERE visibility='PRIVATE') AS private_contests,
                (SELECT count(*) FROM contests WHERE status='RUNNING') AS running_contests,
                (SELECT count(*) FROM active_seat_leases WHERE lease_until>now()) AS active_seats,
                (SELECT active_contestant_limit FROM platform_settings WHERE singleton) AS seat_limit,
                (SELECT count(*) FROM submissions) AS submissions,
                (SELECT max(completed_at) FROM judge_attempts) AS last_judge_completion,
                (SELECT count(*) FROM proctoring_photos WHERE expires_at>now()) AS retained_photos,
                (SELECT count(*) FROM ai_dispatches) AS ai_dispatches,
                (SELECT count(*) FROM ai_dispatches WHERE error_code IS NOT NULL) AS ai_failures
            """);
        result.put("database","UP");result.put("judge_jobs",db.queryForList("SELECT status,count(*) AS count FROM judge_jobs GROUP BY status ORDER BY status"));
        return result;
    }
}
