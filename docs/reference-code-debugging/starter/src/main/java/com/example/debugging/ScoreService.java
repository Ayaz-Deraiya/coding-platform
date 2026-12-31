package com.example.debugging;

import org.springframework.stereotype.Service;

@Service
public class ScoreService {
    public ScoreSummary summarize(ScoreSummaryRequest request) {
        int total = request.events().stream().mapToInt(ScoreEvent::points).sum();
        return new ScoreSummary(total);
    }
}
