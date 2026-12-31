package org.bhantar.contest.interview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.server.ResponseStatusException;

@ExtendWith(MockitoExtension.class)
class DynamicInterviewServiceMonitoringTest {
    private static final String TOKEN = "a".repeat(43);

    @Mock JdbcTemplate db;
    @Mock DynamicInterviewAiService ai;
    @Mock InterviewContextSummarizer contextSummarizer;
    @Mock PlatformTransactionManager transactionManager;
    private DynamicInterviewService interviews;

    @BeforeEach
    void setUp() {
        interviews = new DynamicInterviewService(db, ai, new ObjectMapper(), transactionManager, contextSummarizer);
    }

    @Test
    void pendingPollReadsOnlyGenerationState() {
        when(db.queryForList(contains("SELECT s.status,s.question_generation_status"), eq(InterviewInvitationToken.hash(TOKEN))))
            .thenReturn(List.of(Map.of("status","ACTIVE","question_generation_status","GENERATING")));
        assertEquals(Map.of("pending",true,"phase","INTERVIEWER"),interviews.progress(TOKEN));
        verify(db,never()).queryForList(contains("FROM interview_turns"),any(Object[].class));
    }

    @Test
    void runStatusIsScopedByInvitationAndRunWithoutReadingTranscript() {
        UUID runId=UUID.randomUUID();
        when(db.queryForList(contains("WHERE r.id=? AND i.token_hash=?"),eq(runId),eq(InterviewInvitationToken.hash(TOKEN))))
            .thenReturn(List.of(Map.of("id",runId,"state","FINISHED","verdict","ACCEPTED")));
        assertEquals("ACCEPTED",interviews.codeRun(TOKEN,runId).get("verdict"));
        verify(db,never()).queryForList(contains("FROM interview_turns"),any(Object[].class));
    }

    @Test
    void storesMetadataEventsOnlyAfterCandidateMonitoringConsent() {
        UUID invitationId = UUID.randomUUID();
        UUID sessionId = UUID.randomUUID();
        Timestamp startedAt = Timestamp.from(Instant.now().minusSeconds(60));
        stubActiveInterview(invitationId, sessionId, startedAt, true);
        when(db.queryForObject(contains("FROM interview_monitoring_events"), eq(Integer.class), any(Object[].class)))
            .thenReturn(0);
        when(db.update(contains("INSERT INTO interview_monitoring_events"), any(Object[].class))).thenReturn(1);
        DynamicInterviewController.MonitoringEvent event = new DynamicInterviewController.MonitoringEvent(
            UUID.randomUUID(), "TAB_HIDDEN", Instant.now().minusSeconds(10).toEpochMilli(),
            Instant.now().toEpochMilli(), null, null);

        Map<String, Object> result = interviews.recordMonitoringEvents(TOKEN, List.of(event));

        assertEquals(1, result.get("accepted"));
        verify(db).update(contains("INSERT INTO interview_monitoring_events"), any(Object[].class));
    }

    @Test
    void rejectsMonitoringEventsWithoutCandidateConsent() {
        UUID invitationId = UUID.randomUUID();
        UUID sessionId = UUID.randomUUID();
        stubActiveInterview(invitationId, sessionId, Timestamp.from(Instant.now().minusSeconds(60)), false);
        DynamicInterviewController.MonitoringEvent event = new DynamicInterviewController.MonitoringEvent(
            UUID.randomUUID(), "TAB_HIDDEN", Instant.now().minusSeconds(10).toEpochMilli(),
            Instant.now().toEpochMilli(), null, null);

        ResponseStatusException failure = assertThrows(ResponseStatusException.class,
            () -> interviews.recordMonitoringEvents(TOKEN, List.of(event)));

        assertEquals(HttpStatus.FORBIDDEN, failure.getStatusCode());
        verify(db, never()).update(contains("INSERT INTO interview_monitoring_events"), any(Object[].class));
    }

    private void stubActiveInterview(UUID invitationId, UUID sessionId, Timestamp startedAt, boolean consented) {
        Map<String, Object> invitation = new HashMap<>();
        invitation.put("id", invitationId);
        invitation.put("status", "ACTIVE");
        invitation.put("expired", false);
        invitation.put("monitoring_consented_at", consented ? Timestamp.from(Instant.now()) : null);
        Map<String, Object> session = new HashMap<>();
        session.put("id", sessionId);
        session.put("status", "ACTIVE");
        session.put("started_at", startedAt);
        session.put("expired", false);
        when(db.queryForList(anyString(), any(Object[].class))).thenAnswer(invocation -> {
            String query = invocation.getArgument(0);
            if (query.contains("FROM interview_invitations WHERE token_hash")) return List.of(invitation);
            if (query.contains("FROM interview_sessions WHERE invitation_id")) return List.of(session);
            return List.of();
        });
    }
}
