package org.bhantar.contest.tenancy;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

@ExtendWith(MockitoExtension.class)
class UserAdministrationControllerTest {
    @Mock JdbcTemplate db;
    @InjectMocks UserAdministrationController controller;

    @Test
    void exportsFilteredUsersAsEscapedCsv() {
        Map<String,Object> row=Map.of(
            "id",UUID.randomUUID(),"handle","=SUM(1,1)","email","amy,\"admin\"@example.com",
            "status","ACTIVE","created_at",Timestamp.from(Instant.parse("2026-01-02T03:04:05Z")),
            "super_admin",false,"contest_maker",true);
        when(db.queryForList(anyString(),any(Object[].class))).thenReturn(List.of(row));

        var response=controller.exportUsers("amy");
        String csv=new String(response.getBody(),StandardCharsets.UTF_8);

        assertEquals("attachment; filename=\"users.csv\"",response.getHeaders().getFirst("Content-Disposition"));
        assertTrue(csv.startsWith("id,handle,email,status,created_at,super_admin,contest_maker\r\n"));
        assertTrue(csv.contains("\"'=SUM(1,1)\""));
        assertTrue(csv.contains("\"amy,\"\"admin\"\"@example.com\""));
        ArgumentCaptor<String> sql=ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Object[]> arguments=ArgumentCaptor.forClass(Object[].class);
        verify(db).queryForList(sql.capture(),arguments.capture());
        assertTrue(sql.getValue().contains("strpos(lower(u.handle),lower(?))"));
        assertArrayEquals(new Object[]{"amy","amy"},arguments.getValue());
    }

    @Test
    void searchBindsLiteralTextAndKeepsPagination() {
        when(db.queryForList(anyString(),any(Object[].class))).thenReturn(List.of());

        controller.users(25,25,"user_%");

        ArgumentCaptor<String> sql=ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Object[]> arguments=ArgumentCaptor.forClass(Object[].class);
        verify(db).queryForList(sql.capture(),arguments.capture());
        assertTrue(sql.getValue().contains("strpos(lower(u.email),lower(?))"));
        assertArrayEquals(new Object[]{"user_%","user_%",25,25},arguments.getValue());
    }
}
