package com.example.debugging;

import static org.junit.jupiter.api.Assertions.assertEquals;
import java.util.List;
import org.junit.jupiter.api.Test;

class ScoreServiceTest {
    private final ScoreService service = new ScoreService();

    @Test
    void subtractsReversedPoints() {
        assertEquals(14, service.summarize(new ScoreSummaryRequest(List.of(
            new ScoreEvent("e-1", 10, "EARNED"),
            new ScoreEvent("e-2", 7, "EARNED"),
            new ScoreEvent("e-3", 3, "REVERSED")
        ))).totalPoints());
    }

    @Test
    void ignoresReplayedEventIds() {
        assertEquals(14, service.summarize(new ScoreSummaryRequest(List.of(
            new ScoreEvent("e-1", 10, "EARNED"),
            new ScoreEvent("e-1", 10, "EARNED"),
            new ScoreEvent("e-2", 4, "EARNED")
        ))).totalPoints());
    }

    @Test
    void clampsOverReversedScoreToZero() {
        assertEquals(0, service.summarize(new ScoreSummaryRequest(List.of(
            new ScoreEvent("e-1", 20, "REVERSED"),
            new ScoreEvent("e-2", 5, "EARNED")
        ))).totalPoints());
    }
}
