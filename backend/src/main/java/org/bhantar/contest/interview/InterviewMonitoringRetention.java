package org.bhantar.contest.interview;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class InterviewMonitoringRetention {
    private final JdbcTemplate db;

    public InterviewMonitoringRetention(JdbcTemplate db) {
        this.db = db;
    }

    @Scheduled(fixedDelay = 3600000)
    public void deleteExpiredEvents() {
        db.update("DELETE FROM interview_monitoring_events WHERE expires_at<=now()");
    }
}
