package com.krikbuzz.live.service;

import com.krikbuzz.live.model.ApiException;
import com.krikbuzz.live.model.ChatMessageRecord;
import com.krikbuzz.live.model.ModerationResult;
import com.krikbuzz.live.model.UserRecord;
import com.krikbuzz.live.ws.MatchWebSocketHandler;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * M5: Realtime Fan Chat with sliding-window rate limiting (5 msg / 10s -> 429)
 * and 2-tier abuse moderation (422, never persisted or broadcast).
 */
@Service
public class ChatService {

    public static final int MAX_TEXT_LENGTH = 500;
    public static final String RATE_LIMIT_ERROR = "Rate limit exceeded (max 5 messages per 10 seconds)";
    public static final String MODERATION_ERROR = "Message blocked by moderation";

    private final JdbcTemplate jdbcTemplate;
    private final MatchService matchService;
    private final ChatRateLimiter rateLimiter;
    private final ChatModerationService moderationService;
    private final MatchWebSocketHandler wsHub;

    public ChatService(
            JdbcTemplate jdbcTemplate,
            MatchService matchService,
            ChatRateLimiter rateLimiter,
            ChatModerationService moderationService,
            MatchWebSocketHandler wsHub
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.matchService = matchService;
        this.rateLimiter = rateLimiter;
        this.moderationService = moderationService;
        this.wsHub = wsHub;
    }

    public ChatMessageRecord postMessage(String matchId, UserRecord user, String rawText) {
        String text = rawText == null ? "" : rawText.trim();
        if (text.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Chat message text is required.");
        }
        if (text.length() > MAX_TEXT_LENGTH) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Chat message must be at most " + MAX_TEXT_LENGTH + " characters.");
        }
        if (matchService.getMatchRow(matchId).isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Match \"" + matchId + "\" not found.");
        }

        // Enforce rate limit BEFORE moderation so spam never burns Gemini quota
        if (!rateLimiter.tryAcquire(user.id(), matchId)) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, RATE_LIMIT_ERROR);
        }

        ModerationResult mod = moderationService.check(text);
        if (mod.blocked()) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, MODERATION_ERROR);
        }

        UUID userUuid = UUID.fromString(user.id());
        ChatMessageRecord saved = jdbcTemplate.queryForObject(
                """
                INSERT INTO chat_messages (match_id, user_id, user_name, text)
                VALUES (?, ?, ?, ?)
                RETURNING id, user_id::text AS user_id, user_name, text, created_at
                """,
                (rs, rowNum) -> mapRow(rs),
                matchId, userUuid, user.name(), text
        );

        if (saved != null) {
            wsHub.broadcastChat(matchId, saved);
        }
        return saved;
    }

    public List<ChatMessageRecord> getRecentMessages(String matchId, int requestedLimit) {
        if (matchService.getMatchRow(matchId).isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Match \"" + matchId + "\" not found.");
        }
        int limit = Math.max(1, Math.min(200, requestedLimit));
        List<ChatMessageRecord> rows = new ArrayList<>(jdbcTemplate.query(
                """
                SELECT id, user_id::text AS user_id, user_name, text, created_at
                FROM chat_messages
                WHERE match_id = ?
                ORDER BY id DESC
                LIMIT ?
                """,
                (rs, rowNum) -> mapRow(rs),
                matchId, limit
        ));
        Collections.reverse(rows);
        return rows;
    }

    private static ChatMessageRecord mapRow(ResultSet rs) throws SQLException {
        return new ChatMessageRecord(
                rs.getLong("id"),
                rs.getString("user_id"),
                rs.getString("user_name"),
                rs.getString("text"),
                toOffsetDateTime(rs.getTimestamp("created_at"))
        );
    }

    private static OffsetDateTime toOffsetDateTime(Timestamp ts) {
        return ts == null ? null : ts.toInstant().atOffset(ZoneOffset.UTC);
    }
}
