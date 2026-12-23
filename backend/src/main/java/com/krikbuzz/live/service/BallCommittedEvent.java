package com.krikbuzz.live.service;

import com.krikbuzz.live.model.BallRecord;
import java.util.Map;

/**
 * Published strictly AFTER a ball delivery DB transaction commits and the raw ball frame
 * has already been broadcast over WebSocket.
 */
public record BallCommittedEvent(
        BallRecord ball,
        Map<String, Object> matchSummary,
        boolean fromAutoSimulator,
        boolean leaderboardUpdated,
        boolean inningsEnded
) {
}
