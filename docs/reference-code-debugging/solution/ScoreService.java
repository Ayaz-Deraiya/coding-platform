package com.example.debugging;

import java.util.HashSet;
import java.util.Set;
import org.springframework.stereotype.Service;

@Service
public class ScoreService {
    public ScoreSummary summarize(ScoreSummaryRequest request) {
        if (request == null || request.events() == null) {
            throw new IllegalArgumentException("Events are required");
        }
        Set<String> seen = new HashSet<>();
        int total = 0;
        for (ScoreEvent event : request.events()) {
            if (event == null || event.eventId() == null || event.eventId().isBlank()
                    || event.points() <= 0) {
                throw new IllegalArgumentException("Each event requires an ID and positive points");
            }
            if (!seen.add(event.eventId())) {
                continue;
            }
            int change = switch (event.type() == null ? "" : event.type()) {
                case "EARNED" -> event.points();
                case "REVERSED" -> -event.points();
                default -> throw new IllegalArgumentException("Unsupported event type");
            };
            total = Math.addExact(total, change);
        }
        return new ScoreSummary(Math.max(total, 0));
    }
}
