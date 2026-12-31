package org.bhantar.contest.interview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.server.ResponseStatusException;

@ExtendWith(MockitoExtension.class)
class InterviewControllerTest {
    @Mock JdbcTemplate db;
    @InjectMocks InterviewController controller;

    @Test
    void createsPrivateSessionWithTransparentVoicePreviewPrompt() {
        UUID userId = UUID.randomUUID();
        when(db.queryForList(anyString(), any(Object[].class))).thenAnswer(invocation -> {
            String query = invocation.getArgument(0);
            if (query.contains("FROM interview_sessions")) {
                return List.of(Map.of("id", UUID.randomUUID(), "status", "ACTIVE", "duration_seconds", 3600));
            }
            return List.of();
        });

        Map<String, Object> result = controller.create(auth(userId));

        assertEquals("ACTIVE", result.get("status"));
        assertEquals(3600, result.get("duration_seconds"));
        verify(db).update(contains("VALUES (?,?,?,'INTERVIEWER',?)"), any(Object[].class));
    }

    @Test
    void doesNotExposeAnotherUsersSession() {
        UUID sessionId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        when(db.queryForList(anyString(), any(Object[].class))).thenReturn(List.of());

        assertThrows(ResponseStatusException.class, () -> controller.get(sessionId, auth(userId)));

        verify(db, never()).queryForList(contains("FROM interview_turns"), any(Object[].class));
    }

    private static JwtAuthenticationToken auth(UUID userId) {
        Jwt jwt = Jwt.withTokenValue("test")
            .header("alg", "none")
            .subject(userId.toString())
            .build();
        return new JwtAuthenticationToken(jwt);
    }
}
