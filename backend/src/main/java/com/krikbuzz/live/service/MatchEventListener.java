package com.krikbuzz.live.service;

import com.krikbuzz.live.model.BallRecord;
import com.krikbuzz.live.model.LeaderboardEntry;
import com.krikbuzz.live.ws.MatchWebSocketHandler;
import java.util.List;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Handles post-commit side effects of ball delivery without introducing circular dependencies:
 * 1. Broadcast updated leaderboard immediately when over-end predictions were scored.
 * 2. Dispatch non-blocking async AI ball commentary on aiExecutor.
 * 3. Dispatch non-blocking async AI innings summary (G2) when an innings ends.
 */
@Component
public class MatchEventListener {

    private final MatchWebSocketHandler wsHub;
    private final PredictionService predictionService;
    private final AiCommentaryService aiCommentaryService;

    public MatchEventListener(
            MatchWebSocketHandler wsHub,
            PredictionService predictionService,
            AiCommentaryService aiCommentaryService
    ) {
        this.wsHub = wsHub;
        this.predictionService = predictionService;
        this.aiCommentaryService = aiCommentaryService;
    }

    @EventListener
    public void onBallCommitted(BallCommittedEvent event) {
        BallRecord ball = event.ball();
        if (event.leaderboardUpdated()) {
            List<LeaderboardEntry> leaderboard = predictionService.getLeaderboard(ball.matchId());
            wsHub.broadcastLeaderboard(ball.matchId(), leaderboard);
        }

        // Async on aiExecutor — never blocks HTTP response or WS ball broadcast
        aiCommentaryService.generateAndPublishCommentary(ball, event.fromAutoSimulator());

        if (event.inningsEnded()) {
            aiCommentaryService.generateAndPublishInningsSummary(ball.matchId(), ball.cycleId(), ball.innings());
        }
    }
}
