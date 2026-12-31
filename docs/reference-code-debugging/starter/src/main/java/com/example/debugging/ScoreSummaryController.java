package com.example.debugging;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/scores")
public class ScoreSummaryController {
    private final ScoreService scoreService;

    public ScoreSummaryController(ScoreService scoreService) {
        this.scoreService = scoreService;
    }

    @PostMapping("/summary")
    public ScoreSummary summarize(@RequestBody ScoreSummaryRequest request) {
        return scoreService.summarize(request);
    }
}
