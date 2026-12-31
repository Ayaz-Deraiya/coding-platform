package org.bhantar.contest.tenancy;

import java.util.Map;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/contest-makers")
@PreAuthorize("hasRole('PERSONAL_CONTEST_MAKER')")
public class ContestMakerController {
    private final WorkspaceAccess workspaces;

    public ContestMakerController(WorkspaceAccess workspaces) {
        this.workspaces = workspaces;
    }

    @GetMapping("/me")
    public Map<String, Object> me(JwtAuthenticationToken auth) {
        UUID userId = UUID.fromString(auth.getName());
        return Map.of("workspaceId", workspaces.ownedWorkspace(userId), "ownerId", userId);
    }
}
