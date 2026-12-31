package org.bhantar.contest.interview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.sql.Timestamp;
import java.util.List;
import java.util.UUID;
import org.bhantar.contest.tenancy.SubscriptionService;
import org.bhantar.contest.tenancy.WorkspaceAccess;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.mock.web.MockMultipartFile;

@ExtendWith(MockitoExtension.class)
class InterviewManagementControllerTest {
    @Mock JdbcTemplate db;
    @Mock WorkspaceAccess workspaces;
    @Mock SubscriptionService subscriptions;
    @Mock InterviewInvitationMailService invitations;
    @Mock DynamicInterviewAiService ai;
    @Mock InterviewResumePdfExtractor resumePdfExtractor;
    @InjectMocks InterviewManagementController controller;

    @Test
    void bindsInvitationExpiryAsSqlTimestamp() {
        when(invitations.enabled()).thenReturn(true);
        when(ai.available()).thenReturn(true);
        when(resumePdfExtractor.extract(any())).thenReturn("Extracted resume text");
        ArgumentCaptor<Object[]> arguments = ArgumentCaptor.forClass(Object[].class);
        var request = new InterviewManagementController.CreateInterview(
            "Candidate", "candidate@example.invalid", "Engineer", "Role description", "MID", 1800, 7);
        var resume = new MockMultipartFile("resume", "resume.pdf", "application/pdf",
            "%PDF-test".getBytes(java.nio.charset.StandardCharsets.US_ASCII));

        controller.create(request, resume, superAdminAuth());

        verify(db).update(contains("INSERT INTO interview_invitations"), arguments.capture());
        assertEquals(12, arguments.getValue().length);
        assertEquals("Extracted resume text", arguments.getValue()[7]);
        assertEquals("MID", arguments.getValue()[8]);
        assertNotNull(arguments.getValue()[11]);
        assertEquals(Timestamp.class, arguments.getValue()[11].getClass());
        verify(invitations).queue(any(UUID.class), anyString());
        verify(resumePdfExtractor).extract(resume);
    }

    private static JwtAuthenticationToken superAdminAuth() {
        Jwt jwt = Jwt.withTokenValue("test")
            .header("alg", "none")
            .subject(UUID.randomUUID().toString())
            .build();
        return new JwtAuthenticationToken(jwt, List.of(new SimpleGrantedAuthority("ROLE_SUPER_ADMIN")));
    }
}
