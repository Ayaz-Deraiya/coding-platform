package org.bhantar.contest.analytics;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/admin/contests")
@PreAuthorize("hasRole('SUPER_ADMIN')")
public class AdminContestResultsController {
    private final JdbcTemplate db;
    private final ContestAnalyticsService analytics;

    public AdminContestResultsController(JdbcTemplate db,ContestAnalyticsService analytics) {
        this.db=db;
        this.analytics=analytics;
    }

    @GetMapping("/{id}/results")
    public List<Map<String,Object>> results(@PathVariable UUID id) {
        requirePublicContest(id);
        return db.queryForList("""
            SELECT u.handle,r.status AS registration_status,
                   CASE WHEN a.id IS NULL THEN 'NOT_STARTED'
                        WHEN a.status='ACTIVE' AND (a.expires_at<=now() OR c.ends_at<=now()) THEN 'EXPIRED'
                        ELSE a.status END AS attempt_status,
                   a.id AS attempt_id,a.completed_at,coalesce(s.solved,0) AS solved,
                   coalesce(s.points,0) AS points,coalesce(s.penalty,0) AS penalty,
                   (SELECT m.score FROM proctoring_sessions ps JOIN proctoring_metrics m ON m.session_id=ps.id
                    WHERE ps.attempt_id=a.id ORDER BY m.reported_at DESC,m.id DESC LIMIT 1) AS camera_confidence_score
            FROM registrations r JOIN users u ON u.id=r.user_id JOIN contests c ON c.id=r.contest_id
            LEFT JOIN contest_attempts a ON a.contest_id=r.contest_id AND a.user_id=r.user_id
            LEFT JOIN standings s ON s.contest_id=r.contest_id AND s.user_id=r.user_id
            WHERE c.id=? AND c.workspace_id IS NULL AND c.visibility='PUBLIC'
            ORDER BY coalesce(s.solved,0) DESC,coalesce(s.points,0) DESC,coalesce(s.penalty,0),u.handle
            """,id);
    }

    @GetMapping("/{id}/results/{attempt}/monitoring")
    public Map<String,Object> monitoring(@PathVariable UUID id,@PathVariable UUID attempt,
                                         @RequestParam(defaultValue="0") int offset,
                                         @RequestParam(defaultValue="100") int limit) {
        requirePublicContest(id);
        if(offset<0||limit<1||limit>100)throw new IllegalArgumentException("Invalid pagination");
        Boolean belongs=db.queryForObject("SELECT EXISTS(SELECT 1 FROM contest_attempts WHERE id=? AND contest_id=?)",Boolean.class,attempt,id);
        if(!Boolean.TRUE.equals(belongs))throw unavailable();
        return analytics.detail(id,attempt,offset,limit);
    }

    private void requirePublicContest(UUID id) {
        Boolean exists=db.queryForObject("SELECT EXISTS(SELECT 1 FROM contests WHERE id=? AND workspace_id IS NULL AND visibility='PUBLIC')",Boolean.class,id);
        if(!Boolean.TRUE.equals(exists))throw unavailable();
    }

    private static ResponseStatusException unavailable() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND,"Public contest results unavailable");
    }
}
