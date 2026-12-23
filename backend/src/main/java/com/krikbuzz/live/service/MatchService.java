package com.krikbuzz.live.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.krikbuzz.live.cricket.CricketEngine;
import com.krikbuzz.live.cricket.Teams.TeamSpec;
import com.krikbuzz.live.model.ApiException;
import com.krikbuzz.live.model.BallRecord;
import com.krikbuzz.live.model.DeliveryOutcome;
import com.krikbuzz.live.model.MatchRow;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BiConsumer;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Manages match persistence, replay queries, and concurrency-safe atomic ball deliveries.
 * Uses a per-match ReentrantLock combined with PostgreSQL SELECT ... FOR UPDATE inside
 * a TransactionTemplate so DB commit order strictly matches WebSocket broadcast order.
 */
@Service
public class MatchService {

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;
    private final ObjectMapper objectMapper;
    private final PredictionService predictionService;
    private final ApplicationEventPublisher eventPublisher;
    private final ConcurrentHashMap<String, ReentrantLock> matchLocks = new ConcurrentHashMap<>();

    public MatchService(
            JdbcTemplate jdbcTemplate,
            PlatformTransactionManager transactionManager,
            ObjectMapper objectMapper,
            PredictionService predictionService,
            ApplicationEventPublisher eventPublisher
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.objectMapper = objectMapper;
        this.predictionService = predictionService;
        this.eventPublisher = eventPublisher;
    }

    public List<Map<String, Object>> listMatches() {
        List<MatchRow> rows = jdbcTemplate.query(
                "SELECT * FROM matches ORDER BY CASE WHEN id = 'demo' THEN 0 ELSE 1 END, created_at ASC",
                (rs, rowNum) -> mapMatchRow(rs)
        );
        return rows.stream().map(CricketEngine::buildMatchSummary).toList();
    }

    public Optional<MatchRow> getMatchRow(String matchId) {
        List<MatchRow> rows = jdbcTemplate.query(
                "SELECT * FROM matches WHERE id = ?",
                (rs, rowNum) -> mapMatchRow(rs),
                matchId
        );
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    public Integer getMatchLastSeq(String matchId) {
        List<Integer> rows = jdbcTemplate.query(
                "SELECT last_seq FROM matches WHERE id = ?",
                (rs, rowNum) -> rs.getInt("last_seq"),
                matchId
        );
        return rows.isEmpty() ? null : rows.get(0);
    }

    public List<BallRecord> getBallsSince(String matchId, int sinceSeq) {
        return jdbcTemplate.query(
                "SELECT * FROM balls WHERE match_id = ? AND seq > ? ORDER BY seq ASC",
                (rs, rowNum) -> mapBallRow(rs),
                matchId, sinceSeq
        );
    }

    public void seedMatchIfAbsent(
            String id,
            String title,
            String shortTitle,
            String format,
            String venue,
            String status,
            TeamSpec teamA,
            TeamSpec teamB,
            int oversLimit
    ) {
        Map<String, Object> initialState = CricketEngine.createInitialMatchState(teamA, teamB, oversLimit, 1);
        jdbcTemplate.update(
                """
                INSERT INTO matches (
                  id, title, short_title, format, venue, status,
                  team_a_code, team_a_name, team_b_code, team_b_name,
                  overs_limit, cycle_id, last_seq, state
                ) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?::jsonb)
                ON CONFLICT (id) DO NOTHING
                """,
                id,
                title,
                shortTitle,
                format,
                venue,
                status,
                teamA.code(),
                teamA.name(),
                teamB.code(),
                teamB.name(),
                oversLimit,
                1,
                0,
                toJson(initialState)
        );
    }

    /**
     * Atomically generates, persists, commits, and then broadcasts the next delivery for a match.
     * Holds the per-match ReentrantLock across commit + broadcast so seq order is preserved end-to-end.
     */
    public Map<String, Object> deliverNextBall(
            String matchId,
            DeliveryOutcome outcome,
            BiConsumer<BallRecord, Map<String, Object>> onCommitted
    ) {
        return deliverNextBall(matchId, outcome, false, onCommitted);
    }

    /**
     * Atomically generates, persists, scores completed-over predictions, commits, and then broadcasts
     * the next delivery for a match. Holds the per-match ReentrantLock across commit + broadcast
     * so seq order is preserved end-to-end.
     */
    @SuppressWarnings("unchecked")
    public Map<String, Object> deliverNextBall(
            String matchId,
            DeliveryOutcome outcome,
            boolean fromAutoSimulator,
            BiConsumer<BallRecord, Map<String, Object>> onCommitted
    ) {
        ReentrantLock lock = matchLocks.computeIfAbsent(matchId, k -> new ReentrantLock());
        lock.lock();
        try {
            record CommittedDelivery(
                    BallRecord ball,
                    Map<String, Object> matchSummary,
                    int scoredCount,
                    boolean inningsEnded
            ) {}

            CommittedDelivery committed = transactionTemplate.execute(txStatus -> {
                List<MatchRow> locked = jdbcTemplate.query(
                        "SELECT * FROM matches WHERE id = ? FOR UPDATE",
                        (rs, rowNum) -> mapMatchRow(rs),
                        matchId
                );
                if (locked.isEmpty()) {
                    throw new ApiException(HttpStatus.NOT_FOUND, "Match \"" + matchId + "\" not found.");
                }

                MatchRow matchRow = locked.get(0);
                int nextSeq = matchRow.lastSeq() + 1;
                DeliveryOutcome chosen = outcome != null ? outcome : CricketEngine.pickSimulatedOutcome();

                CricketEngine.DeliveryResult result = CricketEngine.applyDelivery(matchRow.state(), chosen);
                Map<String, Object> nextState = result.nextState();
                Map<String, Object> ball = result.ball();

                String nextStatus = "live";
                nextState.put("status", nextStatus);
                Map<String, Object> scoreboard = (Map<String, Object>) ball.get("scoreboard");
                scoreboard.put("status", nextStatus);

                String scoreboardJson = toJson(scoreboard);
                BallRecord persistedBall = jdbcTemplate.queryForObject(
                        """
                        INSERT INTO balls (
                          match_id, seq, cycle_id, innings, over_number, ball_in_over, over_display,
                          is_legal, runs_bat, runs_extra, runs_total, extra_type,
                          is_wicket, wicket_type, batter_out,
                          batter, non_striker, bowler,
                          event_tag, commentary, scoreboard
                        ) VALUES (
                          ?,?,?,?,?,?,?,
                          ?,?,?,?,?,
                          ?,?,?,
                          ?,?,?,
                          ?,?,?::jsonb
                        )
                        RETURNING *
                        """,
                        (rs, rowNum) -> mapBallRow(rs),
                        matchId,
                        nextSeq,
                        asInt(ball.get("cycleId")),
                        asInt(ball.get("innings")),
                        asInt(ball.get("overNumber")),
                        asInt(ball.get("ballInOver")),
                        ball.get("overDisplay"),
                        Boolean.TRUE.equals(ball.get("isLegal")),
                        asInt(ball.get("runsBat")),
                        asInt(ball.get("runsExtra")),
                        asInt(ball.get("runsTotal")),
                        ball.get("extraType"),
                        Boolean.TRUE.equals(ball.get("isWicket")),
                        ball.get("wicketType"),
                        ball.get("batterOut"),
                        ball.get("batter"),
                        ball.get("nonStriker"),
                        ball.get("bowler"),
                        ball.get("eventTag"),
                        ball.get("commentary"),
                        scoreboardJson
                );

                int nextCycleId = asInt(nextState.get("cycleId"));
                MatchRow updatedMatch = jdbcTemplate.queryForObject(
                        """
                        UPDATE matches
                        SET cycle_id = ?,
                            last_seq = ?,
                            status = ?,
                            state = ?::jsonb,
                            updated_at = NOW()
                        WHERE id = ?
                        RETURNING *
                        """,
                        (rs, rowNum) -> mapMatchRow(rs),
                        nextCycleId,
                        nextSeq,
                        nextStatus,
                        toJson(nextState),
                        matchId
                );

                // Determine if an over finished (6th legal ball) or an innings just concluded mid-over
                String nextPhase = String.valueOf(nextState.getOrDefault("phase", "LIVE"));
                boolean inningsEnded = "INNINGS_BREAK".equals(nextPhase) || "COMPLETED".equals(nextPhase);
                Map<String, Object> scoreMap = (Map<String, Object>) scoreboard.getOrDefault("score", Map.of());
                int legalBallsAfter = asInt(scoreMap.get("legalBalls"));
                boolean overCompleted = (persistedBall.isLegal() && legalBallsAfter > 0 && legalBallsAfter % 6 == 0)
                        || inningsEnded;

                int scoredCount = 0;
                if (overCompleted) {
                    scoredCount = predictionService.scoreCompletedOver(
                            matchId,
                            persistedBall.cycleId(),
                            persistedBall.innings(),
                            persistedBall.overNumber()
                    );
                }

                return new CommittedDelivery(
                        persistedBall,
                        CricketEngine.buildMatchSummary(updatedMatch),
                        scoredCount,
                        inningsEnded
                );
            });

            if (committed == null) {
                throw new IllegalStateException("Ball delivery transaction returned null.");
            }

            // Transaction is now COMMITTED — broadcast raw ball frame FIRST (strictly non-blocking).
            if (onCommitted != null) {
                onCommitted.accept(committed.ball(), committed.matchSummary());
            }

            // Post-commit events: leaderboard broadcast + async AI commentary + async innings summary
            eventPublisher.publishEvent(new BallCommittedEvent(
                    committed.ball(),
                    committed.matchSummary(),
                    fromAutoSimulator,
                    committed.scoredCount() > 0,
                    committed.inningsEnded()
            ));

            Map<String, Object> response = new LinkedHashMap<>();
            response.put("ball", committed.ball());
            response.put("scoreboard", committed.ball().scoreboard());
            response.put("match", committed.matchSummary());
            return response;
        } finally {
            lock.unlock();
        }
    }

    private MatchRow mapMatchRow(ResultSet rs) throws SQLException {
        return new MatchRow(
                rs.getString("id"),
                rs.getString("title"),
                rs.getString("short_title"),
                rs.getString("format"),
                rs.getString("venue"),
                rs.getString("status"),
                rs.getString("team_a_code"),
                rs.getString("team_a_name"),
                rs.getString("team_b_code"),
                rs.getString("team_b_name"),
                rs.getInt("overs_limit"),
                rs.getInt("cycle_id"),
                rs.getInt("last_seq"),
                fromJson(rs.getString("state")),
                toOffsetDateTime(rs.getTimestamp("created_at")),
                toOffsetDateTime(rs.getTimestamp("updated_at"))
        );
    }

    private BallRecord mapBallRow(ResultSet rs) throws SQLException {
        return new BallRecord(
                rs.getInt("seq"),
                rs.getString("match_id"),
                rs.getInt("cycle_id"),
                rs.getInt("innings"),
                rs.getInt("over_number"),
                rs.getInt("ball_in_over"),
                rs.getString("over_display"),
                rs.getBoolean("is_legal"),
                rs.getInt("runs_bat"),
                rs.getInt("runs_extra"),
                rs.getInt("runs_total"),
                rs.getString("extra_type"),
                rs.getBoolean("is_wicket"),
                rs.getString("wicket_type"),
                rs.getString("batter_out"),
                rs.getString("batter"),
                rs.getString("non_striker"),
                rs.getString("bowler"),
                rs.getString("event_tag"),
                rs.getString("commentary"),
                fromJson(rs.getString("scoreboard")),
                toOffsetDateTime(rs.getTimestamp("created_at"))
        );
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize JSONB payload.", ex);
        }
    }

    private Map<String, Object> fromJson(String json) {
        try {
            return objectMapper.readValue(json, MAP_TYPE);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to deserialize JSONB payload.", ex);
        }
    }

    private static OffsetDateTime toOffsetDateTime(Timestamp ts) {
        return ts == null ? null : ts.toInstant().atOffset(ZoneOffset.UTC);
    }

    private static int asInt(Object value) {
        return value instanceof Number n ? n.intValue() : 0;
    }
}
