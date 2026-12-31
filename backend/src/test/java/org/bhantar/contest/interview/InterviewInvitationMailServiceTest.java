package org.bhantar.contest.interview;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.transaction.support.TransactionTemplate;

class InterviewInvitationMailServiceTest {
    @Test
    void usesLocalFrontendOriginWhenInvitationUrlIsOmitted() throws Exception {
        ObjectProvider<JavaMailSender> mailProvider = mock();
        when(mailProvider.getIfAvailable()).thenReturn(mock(JavaMailSender.class));

        var service = new InterviewInvitationMailService(mock(JdbcTemplate.class),
            mock(TransactionTemplate.class), mailProvider, "", "sender@example.com",
            "http://localhost:3000", "test-secret");

        assertTrue(service.enabled());
    }

    @Test
    void rejectsInsecureNonLocalInvitationUrl() {
        ObjectProvider<JavaMailSender> mailProvider = mock();
        when(mailProvider.getIfAvailable()).thenReturn(mock(JavaMailSender.class));

        assertThrows(IllegalArgumentException.class, () -> new InterviewInvitationMailService(
            mock(JdbcTemplate.class), mock(TransactionTemplate.class), mailProvider,
            "http://example.com", "sender@example.com", "http://localhost:3000", "test-secret"));
    }

    @Test
    void keepsTheApiAvailableWhenOptionalInterviewEmailIsNotConfigured() throws Exception {
        ObjectProvider<JavaMailSender> mailProvider = mock();
        when(mailProvider.getIfAvailable()).thenReturn(null);

        var service = new InterviewInvitationMailService(mock(JdbcTemplate.class),
            mock(TransactionTemplate.class), mailProvider, "", "", "http://localhost:3000", "test-secret");

        assertFalse(service.enabled());
    }
}
