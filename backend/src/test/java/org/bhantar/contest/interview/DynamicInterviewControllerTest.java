package org.bhantar.contest.interview;

import static org.junit.jupiter.api.Assertions.assertEquals;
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

@ExtendWith(MockitoExtension.class)
class DynamicInterviewControllerTest {
    private static final String TOKEN = "a".repeat(43);

    @Mock DynamicInterviewService interviews;
    @InjectMocks DynamicInterviewController controller;

    @Test
    void startForwardsRequiredConsents() {
        Map<String, Object> result = Map.of("status", "ACTIVE");
        when(interviews.start(TOKEN, true, true)).thenReturn(result);

        assertEquals(result, controller.start(TOKEN, new DynamicInterviewController.Start(true, true)));

        verify(interviews).start(TOKEN, true, true);
    }

    @Test
    void monitoringEventsAreScopedByThePrivateInvitationToken() {
        UUID eventId = UUID.randomUUID();
        DynamicInterviewController.MonitoringEvent event =
            new DynamicInterviewController.MonitoringEvent(eventId, "TAB_HIDDEN", 1000, 2000, null, null);
        List<DynamicInterviewController.MonitoringEvent> events = List.of(event);
        Map<String, Object> result = Map.of("accepted", 1);
        when(interviews.recordMonitoringEvents(TOKEN, events)).thenReturn(result);

        assertEquals(result, controller.recordMonitoringEvents(
            TOKEN, new DynamicInterviewController.MonitoringBatch(events)));

        verify(interviews).recordMonitoringEvents(TOKEN, events);
    }
}
