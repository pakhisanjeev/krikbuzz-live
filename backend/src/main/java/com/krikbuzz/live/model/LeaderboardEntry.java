package com.krikbuzz.live.model;

public record LeaderboardEntry(
        String userId,
        String name,
        int points,
        int totalPredictions,
        int exactHits
) {
}
