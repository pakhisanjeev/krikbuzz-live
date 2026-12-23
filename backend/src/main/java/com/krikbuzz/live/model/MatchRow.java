package com.krikbuzz.live.model;

import java.time.OffsetDateTime;
import java.util.Map;

public record MatchRow(
        String id,
        String title,
        String shortTitle,
        String format,
        String venue,
        String status,
        String teamACode,
        String teamAName,
        String teamBCode,
        String teamBName,
        int oversLimit,
        int cycleId,
        int lastSeq,
        Map<String, Object> state,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt
) {
}
