package com.krikbuzz.live.model;

public record ModerationResult(
        boolean blocked,
        String reason
) {
    public static ModerationResult allow() {
        return new ModerationResult(false, null);
    }

    public static ModerationResult block(String reason) {
        return new ModerationResult(true, reason);
    }
}
