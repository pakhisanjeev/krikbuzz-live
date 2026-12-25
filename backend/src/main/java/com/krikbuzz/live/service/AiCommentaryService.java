package com.krikbuzz.live.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.krikbuzz.live.ai.AiClient;
import com.krikbuzz.live.ai.GeminiAiClient;
import com.krikbuzz.live.ai.MatchFactSheetService;
import com.krikbuzz.live.model.BallRecord;
import com.krikbuzz.live.model.InningsSummaryRecord;
import com.krikbuzz.live.ws.MatchWebSocketHandler;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

/**
 * M6(a) Non-Blocking AI Ball Commentary & G2 AI Innings Summary.
 * Always executed asynchronously on aiExecutor AFTER the ball DB transaction commits
 * and AFTER the raw ball frame has already been broadcast over /ws.
 *
 * Quota isolation for Gemini Free Tier:
 * - Calls Gemini for ball commentary ONLY on high-impact balls (wicket, runs >= 4, or end of over)
 *   AND only when at least 12_000ms have elapsed since the previous Gemini commentary call.
 * - Routine balls (0, 1, 2, 3 mid-over) and calls during the 12s cooldown use deterministic
 *   cricket commentary immediately without hitting Gemini or tripping the circuit breaker.
 * - askMatch, moderateMessage, and generateInningsSummary remain completely unthrottled by this cooldown.
 */
@Service
public class AiCommentaryService {

    public static final long COMMENTARY_AI_COOLDOWN_MS = 12_000L;

    private static final Logger log = LoggerFactory.getLogger(AiCommentaryService.class);
    private static final TypeReference<List<String>> LIST_STRING_TYPE = new TypeReference<>() {};

    private final AiClient aiClient;
    private final MatchFactSheetService factSheetService;
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final MatchWebSocketHandler wsHub;
    private final AtomicLong lastCommentaryAiCallMs = new AtomicLong(0L);
    private volatile LongSupplier clockMs = System::currentTimeMillis;

    public AiCommentaryService(
            AiClient aiClient,
            MatchFactSheetService factSheetService,
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper,
            MatchWebSocketHandler wsHub
    ) {
        this.aiClient = aiClient;
        this.factSheetService = factSheetService;
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.wsHub = wsHub;
    }

    public void setClockMs(LongSupplier clockMs) {
        this.clockMs = clockMs != null ? clockMs : System::currentTimeMillis;
    }

    public void resetCommentaryCooldown() {
        lastCommentaryAiCallMs.set(0L);
    }

    public static boolean isHighImpactBall(BallRecord ball) {
        if (ball == null) {
            return false;
        }
        boolean isEndOfOver = ball.isLegal() && ball.ballInOver() == 6;
        return ball.isWicket() || ball.runsTotal() >= 4 || isEndOfOver;
    }

    boolean tryAcquireCommentaryAiSlot() {
        long now = clockMs.getAsLong();
        while (true) {
            long last = lastCommentaryAiCallMs.get();
            if (last > 0L && (now - last) < COMMENTARY_AI_COOLDOWN_MS) {
                return false;
            }
            if (lastCommentaryAiCallMs.compareAndSet(last, now)) {
                return true;
            }
        }
    }

    @Async("aiExecutor")
    public void generateAndPublishCommentary(BallRecord ball, boolean fromAutoSimulator) {
        try {
            Map<String, Object> ctx = new LinkedHashMap<>();
            ctx.put("matchId", ball.matchId());
            ctx.put("seq", ball.seq());
            ctx.put("innings", ball.innings());
            ctx.put("overDisplay", ball.overDisplay());
            ctx.put("eventTag", ball.eventTag());
            ctx.put("batter", ball.batter());
            ctx.put("nonStriker", ball.nonStriker());
            ctx.put("bowler", ball.bowler());
            ctx.put("runsBat", ball.runsBat());
            ctx.put("runsExtra", ball.runsExtra());
            ctx.put("runsTotal", ball.runsTotal());
            ctx.put("extraType", ball.extraType());
            ctx.put("isWicket", ball.isWicket());
            ctx.put("wicketType", ball.wicketType());
            ctx.put("batterOut", ball.batterOut());

            boolean idleAutoDemo = fromAutoSimulator && wsHub.getClientCount(ball.matchId()) == 0;
            boolean useAi = !idleAutoDemo && isHighImpactBall(ball) && tryAcquireCommentaryAiSlot();

            String commentary;
            if (!useAi) {
                commentary = GeminiAiClient.buildFallbackCommentary(ctx);
            } else {
                commentary = aiClient.generateCommentary(ctx);
                if (commentary == null || commentary.isBlank()) {
                    commentary = GeminiAiClient.buildFallbackCommentary(ctx);
                }
            }

            jdbcTemplate.update(
                    "UPDATE balls SET commentary = ? WHERE match_id = ? AND seq = ?",
                    commentary, ball.matchId(), ball.seq()
            );

            wsHub.broadcastCommentary(ball.matchId(), ball.seq(), commentary);
        } catch (Exception ex) {
            log.warn("[ai] Async commentary failed for {} seq={}: {}", ball.matchId(), ball.seq(), ex.getMessage());
        }
    }

    @Async("aiExecutor")
    public void generateAndPublishInningsSummary(String matchId, int cycleId, int innings) {
        try {
            Map<String, Object> factSheet = factSheetService.buildFactSheet(matchId);
            List<String> highlights = aiClient.generateInningsSummary(factSheet, innings);
            if (highlights == null || highlights.size() != 3) {
                highlights = MatchFactSheetService.buildFallbackSummary(factSheet, innings);
            }

            String summaryJson = objectMapper.writeValueAsString(highlights);
            jdbcTemplate.update(
                    """
                    INSERT INTO innings_summaries (match_id, cycle_id, innings, summary_json)
                    VALUES (?, ?, ?, ?::jsonb)
                    ON CONFLICT (match_id, cycle_id, innings)
                    DO UPDATE SET summary_json = EXCLUDED.summary_json
                    """,
                    matchId, cycleId, innings, summaryJson
            );

            wsHub.broadcastInningsSummary(matchId, cycleId, innings, highlights);
        } catch (Exception ex) {
            log.warn("[ai] Async innings summary failed for {} c{} i{}: {}", matchId, cycleId, innings, ex.getMessage());
        }
    }

    public List<InningsSummaryRecord> getSummaries(String matchId) {
        return jdbcTemplate.query(
                """
                SELECT id, match_id, cycle_id, innings, summary_json, created_at
                FROM innings_summaries
                WHERE match_id = ?
                ORDER BY cycle_id DESC, innings ASC
                """,
                (rs, rowNum) -> mapSummaryRow(rs),
                matchId
        );
    }

    private InningsSummaryRecord mapSummaryRow(ResultSet rs) throws SQLException {
        List<String> highlights;
        try {
            highlights = objectMapper.readValue(rs.getString("summary_json"), LIST_STRING_TYPE);
        } catch (Exception ex) {
            highlights = List.of();
        }
        return new InningsSummaryRecord(
                rs.getLong("id"),
                rs.getString("match_id"),
                rs.getInt("cycle_id"),
                rs.getInt("innings"),
                highlights,
                toOffsetDateTime(rs.getTimestamp("created_at"))
        );
    }

    private static OffsetDateTime toOffsetDateTime(Timestamp ts) {
        return ts == null ? null : ts.toInstant().atOffset(ZoneOffset.UTC);
    }
}
