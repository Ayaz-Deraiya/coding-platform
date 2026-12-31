package org.bhantar.contest.tenancy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

@ExtendWith(MockitoExtension.class)
class SubscriptionServiceTest {
    @Mock JdbcTemplate db;
    @Mock ObjectMapper json;
    @InjectMocks SubscriptionService subscriptions;

    @Test
    void createsWorkspaceAndOwnerMembershipForAccountWithoutWorkspace() {
        UUID ownerId=UUID.randomUUID();
        AtomicInteger workspaceLookups=new AtomicInteger();
        AtomicReference<UUID> createdWorkspace=new AtomicReference<>();
        when(db.queryForList(anyString(),eq(UUID.class),any(Object[].class))).thenAnswer(invocation->{
            if(workspaceLookups.getAndIncrement()==0)return List.of();
            return List.of(createdWorkspace.get());
        });
        doAnswer(invocation->{
            createdWorkspace.set(invocation.getArgument(1));
            return 1;
        }).when(db).update(
            eq("INSERT INTO contest_maker_workspaces(id,owner_id) VALUES (?,?) ON CONFLICT(owner_id) DO NOTHING"),
            any(UUID.class),eq(ownerId));

        UUID workspaceId=subscriptions.ensureAccountWorkspace(ownerId);

        assertEquals(createdWorkspace.get(),workspaceId);
        verify(db).update(
            org.mockito.ArgumentMatchers.contains("INSERT INTO workspace_memberships(workspace_id,user_id,membership_role)"),
            eq(workspaceId),eq(ownerId));
    }

    @Test
    void enablesWorkspaceRoleWhenAPlanIsGranted() {
        UUID workspaceId=UUID.randomUUID();
        UUID ownerId=UUID.randomUUID();
        when(db.queryForList(anyString(),eq(UUID.class),any(Object[].class))).thenReturn(List.of(ownerId));

        subscriptions.updateWorkspaceAccess(workspaceId,UUID.randomUUID(),"ACTIVE","Plan granted");

        verify(db).update(org.mockito.ArgumentMatchers.contains("INSERT INTO user_roles(user_id,role_key)"),eq(ownerId));
    }

    @Test
    void removesWorkspaceRoleWhenSubscriptionIsSuspended() {
        UUID workspaceId=UUID.randomUUID();
        UUID ownerId=UUID.randomUUID();
        when(db.queryForList(anyString(),eq(UUID.class),any(Object[].class))).thenReturn(List.of(ownerId));

        subscriptions.updateWorkspaceAccess(workspaceId,UUID.randomUUID(),"SUSPENDED","Subscription suspended");

        verify(db).update(org.mockito.ArgumentMatchers.contains("DELETE FROM user_roles"),eq(ownerId));
        verify(db,never()).update(org.mockito.ArgumentMatchers.contains("INSERT INTO user_roles"),any(UUID.class));
    }
}
