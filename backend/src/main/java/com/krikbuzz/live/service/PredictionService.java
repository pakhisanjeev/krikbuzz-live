package com.krikbuzz.live.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.krikbuzz.live.model.ApiException;
import com.krikbuzz.live.model.LeaderboardEntry;
import com.krikbuzz.live.model.PredictionRecord;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * M4: Over Predictions & Live Leaderboard.
 * Over numbers are 0-indexed to match CricketEngine and balls.over_number (e.g., over 0 = balls 0.1..0.6).
 */
@Service
public class PredictionService {

    public static final Set<String> VALID_BUCKETS = Set.of("0-5", "6-10", "11+");
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;
    private final ObjectMapper objectMapper;

    public PredictionService(
            JdbcTemplate jdbcTemplate,
            PlatformTransactionManager transactionManager,
            ObjectMapper objectMapper
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.objectMapper = objectMapper;
    }

    public static String bucketForRuns(int runs) {
        if (runs <= 5) return "0-5";
        if (runs <= 10) return "6-10";
        return "11+";
    }

    public static int bucketIndex(String bucket) {
        return switch (bucket) {
            case "0-5" -> 0;
            case "6-10" -> 1;
            case "11+" -> 2;
            default -> throw new IllegalArgumentException("Invalid bucket: " + bucket);
        };
    }

    public static int calculatePoints(String predictedBucket, int actualRuns) {
        int predictedIdx = bucketIndex(predictedBucket);
        int actualIdx = bucketIndex(bucketForRuns(actualRuns));
        int diff = Math.abs(predictedIdx - actualIdx);
        if (diff == 0) return 10;
        if (diff == 1) return 3;
        return 0;
    }

    @SuppressWarnings("unchecked")
    public PredictionRecord createPrediction(
            String matchId,
            String userId,
            Integer innings,
            Integer overNumber,
            String rawBucket
    ) {
        if (innings == null || (innings != 1 && innings != 2)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Field \"innings\" must be 1 or 2.");
        }
        if (overNumber == null || overNumber < 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Field \"over\" must be a non-negative 0-indexed integer.");
        }
        String bucket = rawBucket == null ? "" : rawBucket.trim();
        if (!VALID_BUCKETS.contains(bucket)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Field \"bucket\" must be one of: \"0-5\", \"6-10\", \"11+\".");
        }

        UUID userUuid = UUID.fromString(userId);

        return transactionTemplate.execute(txStatus -> {
            List<Map<String, Object>> lockedRows = jdbcTemplate.queryForList(
                    "SELECT overs_limit, cycle_id, state FROM matches WHERE id = ? FOR UPDATE",
                    matchId
            );
            if (lockedRows.isEmpty()) {
                throw new ApiException(HttpStatus.NOT_FOUND, "Match \"" + matchId + "\" not found.");
            }

            Map<String, Object> matchRow = lockedRows.get(0);
            int oversLimit = asInt(matchRow.get("overs_limit"));
            int cycleId = asInt(matchRow.get("cycle_id"));
            if (overNumber >= oversLimit) {
                throw new ApiException(
                        HttpStatus.BAD_REQUEST,
                        "Field \"over\" must be between 0 and " + (oversLimit - 1) + "."
                );
            }

            Map<String, Object> state = parseJson(String.valueOf(matchRow.get("state")));
            String phase = String.valueOf(state.getOrDefault("phase", "LIVE"));
            int currentInnings = asInt(state.get("innings"));
            Map<String, Object> currentInn = (Map<String, Object>) state.getOrDefault("current", Map.of());
            int legalBalls = asInt(currentInn.get("legalBalls"));
            int currentOverIdx = legalBalls / 6;

            // Locking rules: cannot predict a started or completed over in the current cycle
            if ("COMPLETED".equals(phase)) {
                throw new ApiException(HttpStatus.CONFLICT, "Match cycle has already completed; over is locked.");
            }
            if (innings < currentInnings) {
                throw new ApiException(HttpStatus.CONFLICT, "Innings " + innings + " has already finished; over is locked.");
            }
            if (innings == currentInnings) {
                if ("INNINGS_BREAK".equals(phase)) {
                    throw new ApiException(HttpStatus.CONFLICT, "Innings " + innings + " has already finished; over is locked.");
                }
                if (overNumber < currentOverIdx) {
                    throw new ApiException(HttpStatus.CONFLICT, "Over " + overNumber + " has already finished; over is locked.");
                }
                if (overNumber == currentOverIdx && legalBalls % 6 > 0) {
                    throw new ApiException(HttpStatus.CONFLICT, "Over " + overNumber + " has already started; over is locked.");
                }
            }

            // Extra DB guard catches illegal balls (wide/no-ball) bowled as ball 0.0 of an over
            Boolean overHasBalls = jdbcTemplate.queryForObject(
                    """
                    SELECT EXISTS(
                      SELECT 1 FROM balls
                      WHERE match_id = ? AND cycle_id = ? AND innings = ? AND over_number = ?
                    )
                    """,
                    Boolean.class,
                    matchId, cycleId, innings, overNumber
            );
            if (Boolean.TRUE.equals(overHasBalls)) {
                throw new ApiException(HttpStatus.CONFLICT, "Over " + overNumber + " has already started; over is locked.");
            }

            try {
                return jdbcTemplate.queryForObject(
                        """
                        INSERT INTO predictions (match_id, cycle_id, user_id, innings, over_number, bucket, status, points)
                        VALUES (?, ?, ?, ?, ?, ?, 'PENDING', 0)
                        RETURNING *
                        """,
                        (rs, rowNum) -> mapPredictionRow(rs),
                        matchId, cycleId, userUuid, innings, overNumber, bucket
                );
            } catch (DuplicateKeyException ex) {
                throw new ApiException(
                        HttpStatus.CONFLICT,
                        "You already submitted a prediction for innings " + innings + ", over " + overNumber + "."
                );
            }
        });
    }

    /**
     * Atomically scores all PENDING predictions for a completed over inside the caller's transaction.
     * Returns the number of predictions scored (so caller knows to broadcast leaderboard after commit).
     */
    public int scoreCompletedOver(String matchId, int cycleId, int innings, int overNumber) {
        List<Map<String, Object>> pending = jdbcTemplate.queryForList(
                """
                SELECT id, bucket
                FROM predictions
                WHERE match_id = ? AND cycle_id = ? AND innings = ? AND over_number = ? AND status = 'PENDING'
                FOR UPDATE
                """,
                matchId, cycleId, innings, overNumber
        );
        if (pending.isEmpty()) {
            return 0;
        }

        Integer actualRunsObj = jdbcTemplate.queryForObject(
                """
                SELECT COALESCE(SUM(runs_total), 0)::int
                FROM balls
                WHERE match_id = ? AND cycle_id = ? AND innings = ? AND over_number = ?
                """,
                Integer.class,
                matchId, cycleId, innings, overNumber
        );
        int actualRuns = actualRunsObj != null ? actualRunsObj : 0;

        for (Map<String, Object> row : pending) {
            long id = ((Number) row.get("id")).longValue();
            String bucket = String.valueOf(row.get("bucket"));
            int points = calculatePoints(bucket, actualRuns);
            jdbcTemplate.update(
                    """
                    UPDATE predictions
                    SET status = 'SCORED',
                        actual_runs = ?,
                        points = ?,
                        scored_at = NOW()
                    WHERE id = ?
                    """,
                    actualRuns, points, id
            );
        }
        return pending.size();
    }

    public List<LeaderboardEntry> getLeaderboard(String matchId) {
        return jdbcTemplate.query(
                """
                SELECT p.user_id::text AS user_id,
                       u.name AS name,
                       COALESCE(SUM(p.points), 0)::int AS points,
                       COUNT(p.id)::int AS total_predictions,
                       COALESCE(SUM(CASE WHEN p.status = 'SCORED' AND p.points = 10 THEN 1 ELSE 0 END), 0)::int AS exact_hits
                FROM predictions p
                JOIN users u ON u.id = p.user_id
                WHERE p.match_id = ?
                GROUP BY p.user_id, u.name
                ORDER BY points DESC, exact_hits DESC, p.user_id ASC
                """,
                (rs, rowNum) -> new LeaderboardEntry(
                        rs.getString("user_id"),
                        rs.getString("name"),
                        rs.getInt("points"),
                        rs.getInt("total_predictions"),
                        rs.getInt("exact_hits")
                ),
                matchId
        );
    }

    public List<PredictionRecord> getUserPredictions(String matchId, String userId) {
        UUID userUuid = UUID.fromString(userId);
        return jdbcTemplate.query(
                """
                SELECT * FROM predictions
                WHERE match_id = ? AND user_id = ?
                ORDER BY created_at DESC, id DESC
                """,
                (rs, rowNum) -> mapPredictionRow(rs),
                matchId, userUuid
        );
    }

    private PredictionRecord mapPredictionRow(ResultSet rs) throws SQLException {
        Integer actualRuns = rs.getObject("actual_runs") != null ? rs.getInt("actual_runs") : null;
        return new PredictionRecord(
                rs.getLong("id"),
                rs.getString("match_id"),
                rs.getInt("cycle_id"),
                rs.getString("user_id"),
                rs.getInt("innings"),
                rs.getInt("over_number"),
                rs.getString("bucket"),
                rs.getString("status"),
                actualRuns,
                rs.getInt("points"),
                toOffsetDateTime(rs.getTimestamp("created_at")),
                toOffsetDateTime(rs.getTimestamp("scored_at"))
        );
    }

    private Map<String, Object> parseJson(String json) {
        try {
            return objectMapper.readValue(json, MAP_TYPE);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to parse match state JSON.", ex);
        }
    }

    private static OffsetDateTime toOffsetDateTime(Timestamp ts) {
        return ts == null ? null : ts.toInstant().atOffset(ZoneOffset.UTC);
    }

    private static int asInt(Object val) {
        return val instanceof Number n ? n.intValue() : 0;
    }
}
