package com.krikbuzz.live.model;

import java.time.OffsetDateTime;
import java.util.List;

public record InningsSummaryRecord(
        long id,
        String matchId,
        int cycleId,
        int innings,
        List<String> highlights,
        OffsetDateTime createdAt
) {
}
