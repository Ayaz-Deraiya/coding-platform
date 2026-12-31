package org.bhantar.contest.interview;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/interviews/invitations")
public class DynamicInterviewController {
    private final DynamicInterviewService interviews;

    public DynamicInterviewController(DynamicInterviewService interviews) {
        this.interviews = interviews;
    }

    public record Start(@NotNull Boolean consent, @NotNull Boolean monitoringConsent) {}
    public record Answer(@NotNull java.util.UUID clientTurnId, @Size(max = 65536) String content) {}
    public record CodeCompletion(@NotNull UUID turnId,@NotNull UUID clientTurnId,
            @NotBlank @Size(max = 65536) String sourceCode) {}
    public record Clarification(@NotNull UUID turnId,@NotNull UUID clientTurnId,
            @NotBlank @Size(max = 2000) String content) {}
    public record MonitoringEvent(
            @NotNull UUID id,
            @NotBlank @Size(max = 40) String type,
            @Min(0) long startedAt,
            @Min(0) long endedAt,
            @DecimalMin("0.0") @DecimalMax("1.0") Double confidence,
            @DecimalMin("0.0") @DecimalMax("1.0") Double imageQuality) {}
    public record MonitoringBatch(@NotEmpty @Size(max = 50) List<@Valid MonitoringEvent> events) {}

    @GetMapping
    public Map<String, Object> invitation(
            @RequestHeader("X-Interview-Token") @Pattern(regexp = "[A-Za-z0-9_-]{43}") String token) {
        return interviews.invitation(token);
    }

    @GetMapping("/progress")
    public Map<String, Object> progress(
            @RequestHeader("X-Interview-Token") @Pattern(regexp = "[A-Za-z0-9_-]{43}") String token) {
        return interviews.progress(token);
    }

    @PostMapping("/start")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> start(
            @RequestHeader("X-Interview-Token") @Pattern(regexp = "[A-Za-z0-9_-]{43}") String token,
            @Valid @RequestBody Start request) {
        return interviews.start(token, request.consent(), request.monitoringConsent());
    }

    @PostMapping("/turns")
    public Map<String, Object> answer(
            @RequestHeader("X-Interview-Token") @Pattern(regexp = "[A-Za-z0-9_-]{43}") String token,
            @Valid @RequestBody Answer request) {
        if (request.content() == null || request.content().isBlank()) {
            throw new org.springframework.web.server.ResponseStatusException(HttpStatus.BAD_REQUEST,
                "Response cannot be empty");
        }
        return interviews.answer(token,
            new InterviewController.AddTurn(request.clientTurnId(), request.content()));
    }

    @PostMapping("/code-complete")
    public Map<String, Object> completeCode(
            @RequestHeader("X-Interview-Token") @Pattern(regexp = "[A-Za-z0-9_-]{43}") String token,
            @Valid @RequestBody CodeCompletion request) {
        return interviews.completeCode(token, request.turnId(), request.clientTurnId(), request.sourceCode());
    }

    @PostMapping("/clarifications")
    public Map<String, Object> clarifyCode(
            @RequestHeader("X-Interview-Token") @Pattern(regexp = "[A-Za-z0-9_-]{43}") String token,
            @Valid @RequestBody Clarification request) {
        return interviews.clarifyCode(token, request.turnId(), request.clientTurnId(), request.content());
    }

    @PostMapping("/retry-question")
    public Map<String, Object> retryQuestion(
            @RequestHeader("X-Interview-Token") @Pattern(regexp = "[A-Za-z0-9_-]{43}") String token) {
        return interviews.retryQuestion(token);
    }

    @PostMapping("/complete")
    public Map<String, Object> complete(
            @RequestHeader("X-Interview-Token") @Pattern(regexp = "[A-Za-z0-9_-]{43}") String token) {
        return interviews.finish(token);
    }

    @PostMapping("/monitoring-events")
    public Map<String, Object> recordMonitoringEvents(
            @RequestHeader("X-Interview-Token") @Pattern(regexp = "[A-Za-z0-9_-]{43}") String token,
            @Valid @RequestBody MonitoringBatch request) {
        return interviews.recordMonitoringEvents(token, request.events());
    }
}
