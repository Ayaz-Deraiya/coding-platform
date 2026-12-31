package org.bhantar.contest.tenancy;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1")
public class SubscriptionController {
    private final SubscriptionService subscriptions;
    private final WorkspaceAccess workspaces;
    private final JdbcTemplate db;

    public SubscriptionController(SubscriptionService subscriptions,WorkspaceAccess workspaces,JdbcTemplate db) {
        this.subscriptions=subscriptions;
        this.workspaces=workspaces;
        this.db=db;
    }

    @GetMapping("/subscriptions/plans")
    public java.util.List<Map<String,Object>> plans() {
        return subscriptions.publicPlans();
    }

    @GetMapping("/subscriptions/me")
    @PreAuthorize("hasRole('PERSONAL_CONTEST_MAKER')")
    public Map<String,Object> mine(JwtAuthenticationToken auth) {
        return subscriptions.mine(workspaces.ownedWorkspace(UUID.fromString(auth.getName())));
    }

    @GetMapping("/admin/subscriptions/workspaces")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public java.util.List<Map<String,Object>> workspaces() {
        return subscriptions.workspaces();
    }

    @GetMapping("/admin/subscriptions/accounts")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public java.util.List<Map<String,Object>> accounts() {
        return subscriptions.accounts();
    }

    @GetMapping("/admin/subscriptions/accounts/{ownerId}")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public Map<String,Object> accountDetails(@PathVariable UUID ownerId) {
        return subscriptions.accountDetails(ownerId);
    }

    @PutMapping("/admin/subscriptions/accounts/{ownerId}/subscription")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public Map<String,Object> assignToAccount(@PathVariable UUID ownerId,@Valid @RequestBody AssignmentRequest request,
                                              JwtAuthenticationToken auth) throws Exception {
        return subscriptions.assignToAccount(ownerId,UUID.fromString(auth.getName()),request.toAssignment());
    }

    @GetMapping("/admin/subscriptions/plans")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public java.util.List<Map<String,Object>> allPlans() {
        return subscriptions.allPlans();
    }

    @GetMapping("/admin/subscriptions/plans/{planKey}/history")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public java.util.List<Map<String,Object>> planHistory(@PathVariable @Pattern(regexp="TRIAL|STARTER|GROWTH|BUSINESS|ENTERPRISE") String planKey) {
        return subscriptions.planHistory(planKey);
    }

    @GetMapping("/admin/subscriptions/workspaces/{id}")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public Map<String,Object> detail(@PathVariable UUID id) {
        Map<String,Object> workspace=db.queryForList("SELECT id,owner_id FROM contest_maker_workspaces WHERE id=?",id)
            .stream().findFirst().orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"Workspace unavailable"));
        return Map.of("workspace",workspace,"subscription",subscriptions.mine(id),"history",subscriptions.history(id));
    }

    @PutMapping("/admin/subscriptions/workspaces/{id}/subscription")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public Map<String,Object> assign(@PathVariable UUID id,@Valid @RequestBody AssignmentRequest request,
                                     JwtAuthenticationToken auth) throws Exception {
        return subscriptions.assign(id,UUID.fromString(auth.getName()),request.toAssignment());
    }

    @PutMapping("/admin/subscriptions/plans/{planKey}")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public Map<String,Object> updatePlan(@PathVariable @Pattern(regexp="TRIAL|STARTER|GROWTH|BUSINESS|ENTERPRISE") String planKey,
                                         @Valid @RequestBody PlanRequest request,JwtAuthenticationToken auth) throws Exception {
        return subscriptions.updatePlan(UUID.fromString(auth.getName()),planKey,request.toPlanUpdate());
    }

    @PostMapping("/admin/subscriptions/workspaces/{id}/payments")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String,Object> payment(@PathVariable UUID id,@Valid @RequestBody PaymentRequest request,
                                      JwtAuthenticationToken auth) {
        return subscriptions.recordPayment(id,UUID.fromString(auth.getName()),request.toPayment());
    }

    public record AssignmentRequest(
        @NotBlank @Pattern(regexp="TRIAL|STARTER|GROWTH|BUSINESS|ENTERPRISE") String planKey,
        @NotBlank @Pattern(regexp="TRIAL|ACTIVE|EXPIRED|SUSPENDED|REVOKED") String status,
        Instant startsAt,Instant expiresAt,@DecimalMin("0.00") BigDecimal customPriceInr,
        @Min(1) @Max(1000000) Integer contestantLimit,
        @Min(1) @Max(10000000) Integer candidateAttemptLimit,
        @Min(0) @Max(1000000000) Long aiRequestLimit,@Min(0) Long storageLimitBytes,
        @Min(0) @Max(10000000) Integer additionalCandidateAttempts,
        @Min(0) @Max(1000000000) Long additionalAiRequests,
        @NotBlank @Size(min=3,max=1000) String reason) {
        SubscriptionService.Assignment toAssignment() {
            return new SubscriptionService.Assignment(planKey,status,startsAt,expiresAt,customPriceInr,
            contestantLimit,candidateAttemptLimit,aiRequestLimit,storageLimitBytes,
            additionalCandidateAttempts,additionalAiRequests,reason);
        }
    }

    public record PlanRequest(@DecimalMin("0.00") BigDecimal monthlyPriceInr,
        @Min(1) @Max(1000000) Integer contestantLimit,@Min(1) @Max(10000000) Integer candidateAttemptLimit,
        @Min(0) @Max(1000000000) Long aiRequestLimit,@Min(0) Long storageLimitBytes,@Min(1) @Max(3650) Integer validityDays,
        @Min(1) @Max(1000000) Integer contestLimit,@NotNull Boolean enabled,
        @NotBlank @Size(min=3,max=1000) String reason) {
        SubscriptionService.PlanUpdate toPlanUpdate() {
            return new SubscriptionService.PlanUpdate(monthlyPriceInr,contestantLimit,candidateAttemptLimit,
                aiRequestLimit,storageLimitBytes,validityDays,contestLimit,enabled,reason);
        }
    }

    public record PaymentRequest(@NotNull @DecimalMin("0.00") BigDecimal amountInr,
        @NotBlank @Size(max=240) String transactionReference,@NotNull Instant receivedAt,
        @Size(max=2000) String notes) {
        SubscriptionService.Payment toPayment() {
            return new SubscriptionService.Payment(amountInr,transactionReference,receivedAt,notes);
        }
    }
}
