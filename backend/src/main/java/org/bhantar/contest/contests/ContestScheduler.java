package org.bhantar.contest.contests;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class ContestScheduler {
    private final JdbcTemplate db;
    private final AttemptService attempts;
    public ContestScheduler(JdbcTemplate db, AttemptService attempts) { this.db = db; this.attempts=attempts; }
    @Scheduled(fixedDelay = 5000)
    public void advance() {
        db.update("UPDATE contests SET status='RUNNING',version=version+1 WHERE status='SCHEDULED' AND now()>=starts_at AND now()<ends_at");
        db.update("UPDATE contests SET status='ENDED',version=version+1 WHERE status IN ('SCHEDULED','RUNNING') AND now()>=ends_at");
        attempts.expire();
    }
}
