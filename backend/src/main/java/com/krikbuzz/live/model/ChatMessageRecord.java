package com.krikbuzz.live.model;

import java.time.OffsetDateTime;

public record ChatMessageRecord(
        long id,
        String userId,
        String userName,
        String text,
        OffsetDateTime createdAt
) {
}
