package com.krikbuzz.live.model;

import java.time.OffsetDateTime;
import java.util.Map;

public record BallRecord(
        int seq,
        String matchId,
        int cycleId,
        int innings,
        int overNumber,
        int ballInOver,
        String overDisplay,
        boolean isLegal,
        int runsBat,
        int runsExtra,
        int runsTotal,
        String extraType,
        boolean isWicket,
        String wicketType,
        String batterOut,
        String batter,
        String nonStriker,
        String bowler,
        String eventTag,
        String commentary,
        Map<String, Object> scoreboard,
        OffsetDateTime createdAt
) {
}
