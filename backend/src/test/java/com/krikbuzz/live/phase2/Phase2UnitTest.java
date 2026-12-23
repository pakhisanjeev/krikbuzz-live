package com.krikbuzz.live.phase2;

import static org.junit.jupiter.api.Assertions.*;

import com.krikbuzz.live.ai.AiClient;
import com.krikbuzz.live.ai.MatchFactSheetService;
import com.krikbuzz.live.model.ModerationResult;
import com.krikbuzz.live.service.ChatModerationService;
import com.krikbuzz.live.service.ChatRateLimiter;
import com.krikbuzz.live.service.PredictionService;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class Phase2UnitTest {

    @Test
    void scoresPredictionBucketsAccurately() {
        // Exact matches -> 10 pts
        assertEquals(10, PredictionService.calculatePoints("0-5", 0));
        assertEquals(10, PredictionService.calculatePoints("0-5", 5));
        assertEquals(10, PredictionService.calculatePoints("6-10", 6));
        assertEquals(10, PredictionService.calculatePoints("6-10", 10));
        assertEquals(10, PredictionService.calculatePoints("11+", 11));
        assertEquals(10, PredictionService.calculatePoints("11+", 24));

        // Adjacent buckets -> 3 pts
        assertEquals(3, PredictionService.calculatePoints("0-5", 6));
        assertEquals(3, PredictionService.calculatePoints("0-5", 10));
        assertEquals(3, PredictionService.calculatePoints("6-10", 5));
        assertEquals(3, PredictionService.calculatePoints("6-10", 11));
        assertEquals(3, PredictionService.calculatePoints("11+", 6));
        assertEquals(3, PredictionService.calculatePoints("11+", 10));

        // Opposite buckets -> 0 pts
        assertEquals(0, PredictionService.calculatePoints("0-5", 11));
        assertEquals(0, PredictionService.calculatePoints("0-5", 20));
        assertEquals(0, PredictionService.calculatePoints("11+", 0));
        assertEquals(0, PredictionService.calculatePoints("11+", 5));
    }

    @Test
    void enforcesSlidingWindowChatRateLimit5Per10Seconds() {
        AtomicLong clock = new AtomicLong(1_000_000L);
        ChatRateLimiter limiter = new ChatRateLimiter();
        limiter.setClockMs(clock::get);

        // First 5 messages in same second succeed
        for (int i = 0; i < 5; i++) {
            assertTrue(limiter.tryAcquire("user-1", "demo"), "Message " + (i + 1) + " should be allowed");
        }
        // 6th message within 10s blocked
        assertFalse(limiter.tryAcquire("user-1", "demo"));

        // Different user or match has its own independent window
        assertTrue(limiter.tryAcquire("user-2", "demo"));
        assertTrue(limiter.tryAcquire("user-1", "other-match"));

        // After 9.9s still blocked
        clock.addAndGet(9_900L);
        assertFalse(limiter.tryAcquire("user-1", "demo"));

        // After 10.0s window slides and message is allowed again
        clock.addAndGet(100L);
        assertTrue(limiter.tryAcquire("user-1", "demo"));
    }

    @Test
    void moderatesEnglishAndHinglishAbuseInTier1WhileAllowingBanter() {
        AiClient allowAllAi = new AiClient() {
            @Override
            public String generateCommentary(Map<String, Object> ballContext) { return ""; }
            @Override
            public List<String> generateInningsSummary(Map<String, Object> factSheet, int innings) { return List.of(); }
            @Override
            public ModerationResult moderateMessage(String text) { return ModerationResult.allow(); }
            @Override
            public String askMatch(Map<String, Object> factSheet, String question) { return ""; }
        };

        ChatModerationService moderation = new ChatModerationService(allowAllAi);

        assertTrue(moderation.check("You fucking idiot").blocked());
        assertTrue(moderation.check("what a bsdk umpiring decision").blocked());
        assertTrue(moderation.check("kill yourself loser").blocked());
        assertTrue(moderation.check("f@ck off").blocked());

        assertFalse(moderation.check("What a massive six by R. Sharma!").blocked());
        assertFalse(moderation.check("Great bowling attack from Mumbai today").blocked());
        assertFalse(moderation.check("I predict 11+ runs this over!").blocked());
    }

    @Test
    void buildsGroundedFallbackAnswerAndExplicitlyRefusesOffMatchQuestions() {
        Map<String, Object> factSheet = Map.of(
                "battingTeam", Map.of("name", "Mumbai Strikers"),
                "score", Map.of("runs", 42, "wickets", 1, "overs", "3.0", "runRate", 14.0),
                "topScorer", Map.of("name", "R. Sharma", "runs", 28, "balls", 12),
                "topWicketTaker", Map.of("name", "D. Chahar", "wickets", 1, "runs", 15, "economy", 7.5),
                "extras", Map.of("total", 2, "wides", 2, "noBalls", 0, "byes", 0, "legByes", 0)
        );

        String topScorerAns = MatchFactSheetService.buildFallbackAnswer(factSheet, "Who is the top scorer?");
        assertTrue(topScorerAns.contains("R. Sharma"));
        assertTrue(topScorerAns.contains("28"));

        String scoreAns = MatchFactSheetService.buildFallbackAnswer(factSheet, "What is the current score?");
        assertTrue(scoreAns.contains("42/1"));

        String weatherRefusal = MatchFactSheetService.buildFallbackAnswer(factSheet, "What is the weather in Mumbai?");
        assertEquals(MatchFactSheetService.REFUSAL_MESSAGE, weatherRefusal);

        String historyRefusal = MatchFactSheetService.buildFallbackAnswer(factSheet, "Who won the 2011 World Cup?");
        assertEquals(MatchFactSheetService.REFUSAL_MESSAGE, historyRefusal);

        List<String> summary = MatchFactSheetService.buildFallbackSummary(factSheet, 1);
        assertEquals(3, summary.size());
        assertTrue(summary.get(0).contains("42/1"));
        assertTrue(summary.get(1).contains("R. Sharma"));
        assertTrue(summary.get(2).contains("D. Chahar"));
    }
}
