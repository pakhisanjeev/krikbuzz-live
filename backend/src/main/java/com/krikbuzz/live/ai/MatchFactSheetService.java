package com.krikbuzz.live.ai;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.krikbuzz.live.cricket.CricketEngine;
import com.krikbuzz.live.model.ApiException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Deterministically builds a grounded Match Fact Sheet JSON from PostgreSQL for the active cycle.
 * Zero LLM involvement during fact computation; used by Ask the Match and G2 Innings Summary.
 */
@Service
public class MatchFactSheetService {

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};
    public static final String REFUSAL_MESSAGE = "That information is not available in the stored match data.";

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;

    public MatchFactSheetService(JdbcTemplate jdbcTemplate, ObjectMapper objectMapper) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> buildFactSheet(String matchId) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT id, title, short_title, format, venue, status, overs_limit, cycle_id, last_seq, state "
                        + "FROM matches WHERE id = ?",
                matchId
        );
        if (rows.isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "Match \"" + matchId + "\" not found.");
        }

        Map<String, Object> match = rows.get(0);
        int cycleId = asInt(match.get("cycle_id"));
        Map<String, Object> state = parseJson(String.valueOf(match.get("state")));
        Map<String, Object> scoreboard = CricketEngine.buildScoreboardSnapshot(state);

        // Build batting table sorted by runs DESC, balls ASC
        List<Map<String, Object>> battingTable = new ArrayList<>();
        Object rawBat = scoreboard.get("battingCard");
        if (rawBat instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> m) {
                    battingTable.add(new LinkedHashMap<>((Map<String, Object>) m));
                }
            }
        }
        battingTable.sort(Comparator
                .comparingInt((Map<String, Object> b) -> asInt(b.get("runs"))).reversed()
                .thenComparingInt(b -> asInt(b.get("balls"))));

        Map<String, Object> topScorer = battingTable.isEmpty() ? null : battingTable.get(0);

        // Build bowling table sorted by wickets DESC, economy ASC, runs ASC
        List<Map<String, Object>> bowlingTable = new ArrayList<>();
        Object rawBowl = scoreboard.get("bowlingCard");
        if (rawBowl instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> m) {
                    bowlingTable.add(new LinkedHashMap<>((Map<String, Object>) m));
                }
            }
        }
        bowlingTable.sort(Comparator
                .comparingInt((Map<String, Object> bw) -> asInt(bw.get("wickets"))).reversed()
                .thenComparingDouble(bw -> asDouble(bw.get("economy")))
                .thenComparingInt(bw -> asInt(bw.get("runs"))));

        Map<String, Object> topWicketTaker = null;
        if (!bowlingTable.isEmpty() && asInt(bowlingTable.get(0).get("wickets")) > 0) {
            topWicketTaker = bowlingTable.get(0);
        }

        // Over-by-over breakdown for the current cycle
        List<Map<String, Object>> overByOver = jdbcTemplate.queryForList(
                """
                SELECT innings,
                       over_number,
                       COALESCE(SUM(runs_total), 0)::int AS runs,
                       SUM(CASE WHEN is_wicket THEN 1 ELSE 0 END)::int AS wickets,
                       SUM(CASE WHEN is_legal THEN 1 ELSE 0 END)::int AS legal_balls
                FROM balls
                WHERE match_id = ? AND cycle_id = ?
                GROUP BY innings, over_number
                ORDER BY innings ASC, over_number ASC
                """,
                matchId, cycleId
        );

        // Last 12 balls for the current cycle in chronological order
        List<Map<String, Object>> last12 = new ArrayList<>(jdbcTemplate.queryForList(
                """
                SELECT seq, innings, over_number, ball_in_over, over_display, is_legal,
                       runs_bat, runs_extra, runs_total, extra_type, is_wicket, wicket_type,
                       batter, bowler, event_tag, commentary
                FROM balls
                WHERE match_id = ? AND cycle_id = ?
                ORDER BY seq DESC
                LIMIT 12
                """,
                matchId, cycleId
        ));
        Collections.reverse(last12);

        Map<String, Object> score = (Map<String, Object>) scoreboard.get("score");

        Map<String, Object> sheet = new LinkedHashMap<>();
        sheet.put("matchId", match.get("id"));
        sheet.put("title", match.get("title"));
        sheet.put("shortTitle", match.get("short_title"));
        sheet.put("format", match.get("format"));
        sheet.put("venue", match.get("venue"));
        sheet.put("status", match.get("status"));
        sheet.put("phase", scoreboard.get("phase"));
        sheet.put("cycleId", cycleId);
        sheet.put("oversLimit", match.get("overs_limit"));
        sheet.put("innings", scoreboard.get("innings"));
        sheet.put("target", scoreboard.get("target"));
        sheet.put("requiredRuns", scoreboard.get("requiredRuns"));
        sheet.put("result", scoreboard.get("result"));
        sheet.put("teams", scoreboard.get("teams"));
        sheet.put("battingTeam", scoreboard.get("battingTeam"));
        sheet.put("bowlingTeam", scoreboard.get("bowlingTeam"));
        sheet.put("score", score);
        sheet.put("extras", score != null ? score.get("extras") : Map.of());
        sheet.put("inningsSummary", scoreboard.get("inningsSummary"));
        sheet.put("battingTable", battingTable);
        sheet.put("topScorer", topScorer);
        sheet.put("bowlingTable", bowlingTable);
        sheet.put("topWicketTaker", topWicketTaker);
        sheet.put("fallOfWickets", scoreboard.get("fallOfWickets"));
        sheet.put("overByOver", overByOver);
        sheet.put("last12Balls", last12);
        return sheet;
    }

    @SuppressWarnings("unchecked")
    public static List<String> buildFallbackSummary(Map<String, Object> factSheet, int innings) {
        Map<String, Object> battingTeam = mapVal(factSheet, "battingTeam");
        String teamName = strVal(battingTeam, "name", "Batting team");
        Map<String, Object> score = mapVal(factSheet, "score");
        int runs = asInt(score.get("runs"));
        int wickets = asInt(score.get("wickets"));
        String overs = strVal(score, "overs", "0.0");
        double runRate = asDouble(score.get("runRate"));

        String bullet1 = "Innings " + innings + ": " + teamName + " posted " + runs + "/" + wickets
                + " in " + overs + " overs (RR " + runRate + ").";

        Map<String, Object> topScorer = mapVal(factSheet, "topScorer");
        String bullet2 = !topScorer.isEmpty()
                ? "Top scorer: " + strVal(topScorer, "name", "N/A") + " with "
                + asInt(topScorer.get("runs")) + " runs off " + asInt(topScorer.get("balls")) + " balls."
                : "No individual batter score recorded in this innings.";

        Map<String, Object> topBowler = mapVal(factSheet, "topWicketTaker");
        String bullet3;
        if (!topBowler.isEmpty()) {
            bullet3 = "Best bowler: " + strVal(topBowler, "name", "N/A") + " took "
                    + asInt(topBowler.get("wickets")) + " wicket(s) for " + asInt(topBowler.get("runs"))
                    + " runs (econ " + asDouble(topBowler.get("economy")) + ").";
        } else {
            Map<String, Object> extras = mapVal(factSheet, "extras");
            bullet3 = "Extras contributed " + asInt(extras.get("total")) + " run(s) with no wickets taken by bowlers.";
        }

        return List.of(bullet1, bullet2, bullet3);
    }

    @SuppressWarnings("unchecked")
    public static String buildFallbackAnswer(Map<String, Object> factSheet, String question) {
        String q = question == null ? "" : question.toLowerCase(Locale.ROOT);

        // Explicit refusal for off-match / unanswerable questions
        if (q.contains("weather") || q.contains("rain") || q.contains("temperature")
                || q.contains("forecast") || q.contains("pitch") || q.contains("toss")
                || q.contains("umpire") || q.contains("capacity") || q.contains("world cup")
                || q.contains("2011") || q.contains("who will win") || q.contains("predict")
                || q.contains("history") || q.contains("last year") || q.contains("crowd")) {
            return REFUSAL_MESSAGE;
        }

        Map<String, Object> score = mapVal(factSheet, "score");
        Map<String, Object> battingTeam = mapVal(factSheet, "battingTeam");
        String teamName = strVal(battingTeam, "name", "The batting side");

        if (q.contains("top scorer") || q.contains("highest scorer") || q.contains("most runs")
                || q.contains("leading scorer") || q.contains("best batter") || q.contains("top batsman")) {
            Map<String, Object> top = mapVal(factSheet, "topScorer");
            if (top.isEmpty()) {
                return "No batter has scored yet in the stored match data.";
            }
            return strVal(top, "name", "Unknown") + " is the top scorer with "
                    + asInt(top.get("runs")) + " runs off " + asInt(top.get("balls")) + " balls.";
        }

        if (q.contains("wicket taker") || q.contains("most wickets") || q.contains("best bowler")
                || q.contains("top bowler")) {
            Map<String, Object> top = mapVal(factSheet, "topWicketTaker");
            if (top.isEmpty()) {
                return "No wickets have fallen yet in the stored match data.";
            }
            return strVal(top, "name", "Unknown") + " leads the bowling with "
                    + asInt(top.get("wickets")) + " wicket(s) for " + asInt(top.get("runs")) + " runs.";
        }

        if (q.contains("run rate")) {
            return teamName + "'s current run rate is " + asDouble(score.get("runRate"))
                    + " after " + strVal(score, "overs", "0.0") + " overs.";
        }

        if (q.contains("target")) {
            Object target = factSheet.get("target");
            if (target == null) {
                return "No target has been set yet in the first innings.";
            }
            return "The target is " + target + " runs.";
        }

        if (q.contains("extra")) {
            Map<String, Object> extras = mapVal(factSheet, "extras");
            return "Extras total " + asInt(extras.get("total"))
                    + " (wides: " + asInt(extras.get("wides"))
                    + ", no-balls: " + asInt(extras.get("noBalls"))
                    + ", byes: " + asInt(extras.get("byes"))
                    + ", leg-byes: " + asInt(extras.get("legByes")) + ").";
        }

        if (q.contains("last over") || q.contains("recent over")) {
            Object obo = factSheet.get("overByOver");
            if (obo instanceof List<?> list && !list.isEmpty()) {
                Map<String, Object> last = (Map<String, Object>) list.get(list.size() - 1);
                return "Over " + asInt(last.get("over_number")) + " (innings " + asInt(last.get("innings"))
                        + ") produced " + asInt(last.get("runs")) + " run(s) and "
                        + asInt(last.get("wickets")) + " wicket(s).";
            }
            return "No completed or started overs are recorded yet.";
        }

        if (q.contains("score") || q.contains("runs") || q.contains("wicket") || q.contains("overs")) {
            return teamName + " are " + asInt(score.get("runs")) + "/" + asInt(score.get("wickets"))
                    + " in " + strVal(score, "overs", "0.0") + " overs (RR "
                    + asDouble(score.get("runRate")) + ").";
        }

        if (q.contains("venue") || q.contains("where")) {
            return "This match is listed at " + strVal(factSheet, "venue", "unknown venue") + ".";
        }

        if (q.contains("result") || q.contains("status")) {
            Object result = factSheet.get("result");
            if (result != null) {
                return String.valueOf(result);
            }
            return "Match status is " + strVal(factSheet, "status", "live")
                    + " (" + teamName + " " + asInt(score.get("runs")) + "/" + asInt(score.get("wickets")) + ").";
        }

        return REFUSAL_MESSAGE;
    }

    private Map<String, Object> parseJson(String json) {
        try {
            return objectMapper.readValue(json, MAP_TYPE);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to parse match state JSON.", ex);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> mapVal(Map<String, Object> parent, String key) {
        Object val = parent.get(key);
        return val instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
    }

    private static String strVal(Map<String, Object> parent, String key, String fallback) {
        Object val = parent.get(key);
        return val instanceof String s ? s : fallback;
    }

    private static int asInt(Object val) {
        return val instanceof Number n ? n.intValue() : 0;
    }

    private static double asDouble(Object val) {
        return val instanceof Number n ? n.doubleValue() : 0.0;
    }
}
