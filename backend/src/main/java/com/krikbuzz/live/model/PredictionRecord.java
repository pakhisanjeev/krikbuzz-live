package com.krikbuzz.live.model;

import java.time.OffsetDateTime;

public record PredictionRecord(
        long id,
        String matchId,
        int cycleId,
        String userId,
        int innings,
        int overNumber,
        String bucket,
        String status,
        Integer actualRuns,
        int points,
        OffsetDateTime createdAt,
        OffsetDateTime scoredAt
) {
}
