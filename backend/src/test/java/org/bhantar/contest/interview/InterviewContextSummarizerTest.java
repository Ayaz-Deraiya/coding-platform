package org.bhantar.contest.interview;

import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class InterviewContextSummarizerTest {
    @Test
    void queuesLongContextSummaryWithoutBlockingTheCaller() throws Exception {
        JdbcTemplate db = mock(JdbcTemplate.class);
        DynamicInterviewAiService ai = mock(DynamicInterviewAiService.class);
        CountDownLatch providerStarted = new CountDownLatch(1);
        CountDownLatch releaseProvider = new CountDownLatch(1);
        CountDownLatch summaryPersisted = new CountDownLatch(1);
        UUID sessionId = UUID.randomUUID();
        UUID turnId = UUID.randomUUID();
        InterviewContextSummarizer summarizer = new InterviewContextSummarizer(db, ai);

        when(db.update(startsWith("UPDATE interview_sessions SET context_summary_status='PENDING'"),
                any(Object[].class))).thenReturn(1);
        when(db.update(startsWith("UPDATE interview_sessions SET context_summary_status='GENERATING'"),
                any(Object[].class))).thenReturn(1);
        when(db.update(startsWith("UPDATE interview_sessions SET context_summary=?"), any(Object[].class)))
            .thenAnswer(invocation -> {
                summaryPersisted.countDown();
                return 1;
            });
        doAnswer(invocation -> {
            providerStarted.countDown();
            assertTrue(releaseProvider.await(5, TimeUnit.SECONDS));
            return "Candidate described their project.";
        }).when(ai).summarizeContext(anyMap(), anyList());

        try {
            Map<String, Object> invitation = Map.of("context_tokens", 6000);
            List<Map<String, Object>> turns = List.of(Map.of(
                "id", turnId,
                "speaker", "CANDIDATE",
                "content", "a".repeat(30000),
                "turn_type", "CONVERSATION"));

            assertTimeoutPreemptively(Duration.ofSeconds(1),
                () -> summarizer.queueIfNeeded(sessionId, invitation, turns));
            assertTrue(providerStarted.await(1, TimeUnit.SECONDS));
            releaseProvider.countDown();
            assertTrue(summaryPersisted.await(1, TimeUnit.SECONDS));
        } finally {
            releaseProvider.countDown();
            summarizer.stop();
        }
    }
}
