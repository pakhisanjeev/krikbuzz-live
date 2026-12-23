package com.krikbuzz.live.cricket;

import com.krikbuzz.live.cricket.Teams.PlayerSpec;
import com.krikbuzz.live.cricket.Teams.TeamSpec;
import com.krikbuzz.live.model.DeliveryOutcome;
import com.krikbuzz.live.model.MatchRow;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.DoubleSupplier;

/**
 * Pure, unit-testable T20 cricket scoring engine.
 * Side-effect free; operates on plain JSON-compatible Map/List structures so it reads and writes
 * the exact same PostgreSQL JSONB state format used by the live Neon database.
 */
public final class CricketEngine {

    private static final Random DEFAULT_RANDOM = new Random();
    private static final List<String> WICKET_TYPES = List.of(
            "caught", "bowled", "lbw", "caught", "run out", "stumped"
    );

    public record DeliveryResult(
            Map<String, Object> nextState,
            Map<String, Object> ball
    ) {
    }

    private CricketEngine() {
    }

    public static String formatOvers(int legalBalls) {
        int safeBalls = Math.max(0, legalBalls);
        int completedOvers = safeBalls / 6;
        int ballsInOver = safeBalls % 6;
        return completedOvers + "." + ballsInOver;
    }

    public static double calculateRunRate(int runs, int legalBalls) {
        if (legalBalls <= 0) {
            return 0.0;
        }
        return round2(runs / (legalBalls / 6.0));
    }

    public static Double calculateRequiredRunRate(Integer target, int runs, int legalBalls, int oversLimit) {
        if (target == null) {
            return null;
        }
        int runsNeeded = target - runs;
        if (runsNeeded <= 0) {
            return 0.0;
        }
        int remainingBalls = oversLimit * 6 - legalBalls;
        if (remainingBalls <= 0) {
            return null;
        }
        return round2(runsNeeded / (remainingBalls / 6.0));
    }

    public static double calculateStrikeRate(int runs, int ballsFaced) {
        if (ballsFaced <= 0) {
            return 0.0;
        }
        return round2((runs / (double) ballsFaced) * 100.0);
    }

    public static double calculateEconomy(int runsConceded, int legalBallsBowled) {
        if (legalBallsBowled <= 0) {
            return 0.0;
        }
        return round2(runsConceded / (legalBallsBowled / 6.0));
    }

    public static Map<String, Object> createInitialMatchState(
            TeamSpec teamA, TeamSpec teamB, int oversLimit, int cycleId
    ) {
        Map<String, Object> teamAMap = teamSpecToMap(teamA);
        Map<String, Object> teamBMap = teamSpecToMap(teamB);

        Map<String, Object> teams = new LinkedHashMap<>();
        teams.put("teamA", teamAMap);
        teams.put("teamB", teamBMap);

        Map<String, Object> state = new LinkedHashMap<>();
        state.put("cycleId", cycleId);
        state.put("oversLimit", oversLimit);
        state.put("teams", teams);
        state.put("phase", "LIVE");
        state.put("status", "live");
        state.put("innings", 1);
        state.put("target", null);
        state.put("result", null);
        state.put("inningsHistory", new ArrayList<>());
        state.put("recentBalls", new ArrayList<>());
        state.put("current", createInningsState(teamAMap, teamBMap, 1));
        return state;
    }

    public static DeliveryResult applyDelivery(Map<String, Object> inputState, DeliveryOutcome rawOutcome) {
        DeliveryOutcome outcome = rawOutcome != null ? rawOutcome : DeliveryOutcome.run(0);
        String phase = str(inputState, "phase", "LIVE");

        Map<String, Object> state;
        if ("COMPLETED".equals(phase)) {
            Map<String, Object> teams = map(inputState, "teams");
            Map<String, Object> teamA = deepCopyMap(map(teams, "teamA"));
            Map<String, Object> teamB = deepCopyMap(map(teams, "teamB"));
            state = createInitialMatchStateFromMaps(
                    teamA,
                    teamB,
                    intVal(inputState, "oversLimit", 20),
                    intVal(inputState, "cycleId", 1) + 1
            );
        } else if ("INNINGS_BREAK".equals(phase)) {
            state = deepCopyMap(inputState);
            Map<String, Object> teams = map(state, "teams");
            state.put("phase", "LIVE");
            state.put("innings", 2);
            state.put("current", createInningsState(map(teams, "teamB"), map(teams, "teamA"), 2));
        } else {
            state = deepCopyMap(inputState);
        }

        Map<String, Object> inn = map(state, "current");
        int legalBallsBefore = intVal(inn, "legalBalls", 0);
        int overIndexBefore = legalBallsBefore / 6;
        if (legalBallsBefore % 6 == 0 && intVal(inn, "currentOverNumber", 0) != overIndexBefore) {
            inn.put("currentOver", new ArrayList<>());
            inn.put("currentOverNumber", overIndexBefore);
        }

        List<Map<String, Object>> battingCard = listOfMaps(inn, "battingCard");
        List<Map<String, Object>> bowlingCard = listOfMaps(inn, "bowlingCard");
        int strikerIdx = intVal(inn, "strikerIdx", 0);
        int nonStrikerIdx = intVal(inn, "nonStrikerIdx", 1);
        int bowlerIdx = intVal(inn, "bowlerIdx", 0);

        Map<String, Object> striker = battingCard.get(strikerIdx);
        Map<String, Object> nonStriker = battingCard.get(nonStrikerIdx);
        Map<String, Object> bowler = bowlingCard.get(bowlerIdx);

        String batterName = str(striker, "name", "");
        String nonStrikerName = str(nonStriker, "name", "");
        String bowlerName = str(bowler, "name", "");

        Map<String, Object> extras = map(inn, "extras");

        String kind = outcome.normalizedKind();
        boolean isLegal = true;
        int runsBat = 0;
        int runsExtra = 0;
        String extraType = null;
        boolean isWicket = false;
        String wicketType = null;
        String batterOut = null;
        boolean shouldRotateStrike = false;

        switch (kind) {
            case "WD" -> {
                isLegal = false;
                extraType = "WD";
                runsExtra = Math.max(1, outcome.runsExtra() != null ? outcome.runsExtra() : 1);
                addInt(inn, "runs", runsExtra);
                addInt(extras, "wides", runsExtra);
                addInt(extras, "total", runsExtra);
                addInt(bowler, "runs", runsExtra);
                addInt(bowler, "wides", runsExtra);
                addInt(inn, "bowlerRunsThisOver", runsExtra);
                shouldRotateStrike = runsExtra % 2 == 0;
            }
            case "NB" -> {
                isLegal = false;
                extraType = "NB";
                runsExtra = 1;
                runsBat = Math.max(0, outcome.runsBat() != null ? outcome.runsBat() : 0);
                int total = runsExtra + runsBat;
                addInt(inn, "runs", total);
                addInt(extras, "noBalls", 1);
                addInt(extras, "total", 1);
                addInt(striker, "runs", runsBat);
                addInt(striker, "balls", 1); // MCC Law: ball faced counts on a no-ball
                if (runsBat == 4) addInt(striker, "fours", 1);
                if (runsBat == 6) addInt(striker, "sixes", 1);
                addInt(bowler, "runs", total);
                addInt(bowler, "noBalls", 1);
                addInt(inn, "bowlerRunsThisOver", total);
                shouldRotateStrike = runsBat % 2 == 1;
            }
            case "BYE" -> {
                isLegal = true;
                extraType = "BYE";
                runsExtra = Math.max(1, outcome.runsExtra() != null ? outcome.runsExtra() : 1);
                addInt(inn, "runs", runsExtra);
                addInt(extras, "byes", runsExtra);
                addInt(extras, "total", runsExtra);
                addInt(striker, "balls", 1);
                addInt(inn, "legalBalls", 1);
                addInt(bowler, "legalBalls", 1);
                shouldRotateStrike = runsExtra % 2 == 1;
            }
            case "LB" -> {
                isLegal = true;
                extraType = "LB";
                runsExtra = Math.max(1, outcome.runsExtra() != null ? outcome.runsExtra() : 1);
                addInt(inn, "runs", runsExtra);
                addInt(extras, "legByes", runsExtra);
                addInt(extras, "total", runsExtra);
                addInt(striker, "balls", 1);
                addInt(inn, "legalBalls", 1);
                addInt(bowler, "legalBalls", 1);
                shouldRotateStrike = runsExtra % 2 == 1;
            }
            case "WICKET" -> {
                isLegal = true;
                isWicket = true;
                wicketType = (outcome.wicketType() == null || outcome.wicketType().isBlank())
                        ? "caught"
                        : outcome.wicketType();
                runsBat = Math.max(0, outcome.runsBat() != null ? outcome.runsBat() : 0);
                addInt(inn, "runs", runsBat);
                addInt(striker, "runs", runsBat);
                addInt(striker, "balls", 1);
                addInt(bowler, "runs", runsBat);
                addInt(inn, "bowlerRunsThisOver", runsBat);
                addInt(inn, "legalBalls", 1);
                addInt(bowler, "legalBalls", 1);
                addInt(inn, "wickets", 1);

                if (!"run out".equals(wicketType)) {
                    addInt(bowler, "wickets", 1);
                }

                boolean runOutNonStriker = "run out".equals(wicketType)
                        && Boolean.TRUE.equals(outcome.runOutNonStriker());
                int dismissedIdx = runOutNonStriker ? nonStrikerIdx : strikerIdx;
                Map<String, Object> dismissedPlayer = battingCard.get(dismissedIdx);
                dismissedPlayer.put("isOut", true);
                dismissedPlayer.put("dismissal", formatDismissal(wicketType, bowlerName));
                batterOut = str(dismissedPlayer, "name", "");

                List<Map<String, Object>> fow = listOfMaps(inn, "fallOfWickets");
                Map<String, Object> fowEntry = new LinkedHashMap<>();
                fowEntry.put("wicketNumber", intVal(inn, "wickets", 0));
                fowEntry.put("score", intVal(inn, "runs", 0));
                fowEntry.put("overs", formatOvers(intVal(inn, "legalBalls", 0)));
                fowEntry.put("batter", batterOut);
                fowEntry.put("bowler", bowlerName);
                fowEntry.put("wicketType", wicketType);
                fow.add(fowEntry);

                int nextBatterIdx = intVal(inn, "nextBatterIdx", 2);
                if (intVal(inn, "wickets", 0) < 10 && nextBatterIdx < battingCard.size()) {
                    if (dismissedIdx == nonStrikerIdx) {
                        inn.put("nonStrikerIdx", nextBatterIdx);
                    } else {
                        inn.put("strikerIdx", nextBatterIdx);
                    }
                    inn.put("nextBatterIdx", nextBatterIdx + 1);
                }
                shouldRotateStrike = runsBat % 2 == 1;
            }
            default -> {
                kind = "RUN";
                isLegal = true;
                runsBat = Math.max(0, outcome.runs() != null ? outcome.runs() : 0);
                addInt(inn, "runs", runsBat);
                addInt(striker, "runs", runsBat);
                addInt(striker, "balls", 1);
                if (runsBat == 4) addInt(striker, "fours", 1);
                if (runsBat == 6) addInt(striker, "sixes", 1);
                addInt(bowler, "runs", runsBat);
                addInt(inn, "bowlerRunsThisOver", runsBat);
                addInt(inn, "legalBalls", 1);
                addInt(bowler, "legalBalls", 1);
                shouldRotateStrike = runsBat % 2 == 1;
            }
        }

        int legalBallsAfter = intVal(inn, "legalBalls", 0);
        int runsTotal = runsBat + runsExtra;
        int overNumber = Math.max(0, (isLegal ? legalBallsAfter - 1 : legalBallsAfter) / 6);
        int ballInOver = isLegal ? ((legalBallsAfter - 1) % 6) + 1 : legalBallsAfter % 6;
        String overDisplay = formatOvers(legalBallsAfter);
        String token = makeBallToken(kind, runsBat, runsExtra);
        String eventTag = makeEventTag(kind, runsBat);

        List<String> currentOver = listOfStrings(inn, "currentOver");
        currentOver.add(token);

        List<Map<String, Object>> recentBalls = listOfMaps(state, "recentBalls");
        Map<String, Object> recentEntry = new LinkedHashMap<>();
        recentEntry.put("cycleId", intVal(state, "cycleId", 1));
        recentEntry.put("innings", intVal(state, "innings", 1));
        recentEntry.put("overDisplay", overDisplay);
        recentEntry.put("token", token);
        recentEntry.put("eventTag", eventTag);
        recentEntry.put("runsTotal", runsTotal);
        recentEntry.put("isWicket", isWicket);
        recentEntry.put("isLegal", isLegal);
        recentBalls.add(recentEntry);
        if (recentBalls.size() > 18) {
            state.put("recentBalls", new ArrayList<>(recentBalls.subList(recentBalls.size() - 18, recentBalls.size())));
        }

        if (shouldRotateStrike && intVal(inn, "wickets", 0) < 10) {
            swapStrike(inn);
        }

        int oversLimit = intVal(state, "oversLimit", 20);
        int maxLegalBalls = oversLimit * 6;
        int innings = intVal(state, "innings", 1);
        Integer target = nullableInt(state, "target");
        int runs = intVal(inn, "runs", 0);
        int wickets = intVal(inn, "wickets", 0);

        boolean targetReached = innings == 2 && target != null && runs >= target;
        boolean allOut = wickets >= 10;
        boolean oversCompleted = legalBallsAfter >= maxLegalBalls;
        boolean inningsEnded = targetReached || allOut || oversCompleted;

        // End-of-over maiden check & bowler rotation (only on legal balls finishing an over)
        if (isLegal && legalBallsAfter > 0 && legalBallsAfter % 6 == 0) {
            if (intVal(inn, "bowlerRunsThisOver", 0) == 0) {
                addInt(bowler, "maidens", 1);
            }
            inn.put("bowlerRunsThisOver", 0);
            inn.put("lastBowlerIdx", bowlerIdx);
            if (!inningsEnded) {
                swapStrike(inn);
                inn.put("bowlerIdx", selectNextBowlerIdx(inn, bowlingCard.size()));
            }
        }

        if (inningsEnded) {
            Map<String, Object> summary = summarizeInnings(inn);
            List<Map<String, Object>> history = listOfMaps(state, "inningsHistory");
            history.removeIf(h -> intVal(h, "innings", 0) == innings);
            history.add(summary);

            if (innings == 1) {
                int newTarget = runs + 1;
                state.put("target", newTarget);
                state.put("phase", "INNINGS_BREAK");
                String teamBName = str(map(map(state, "teams"), "teamB"), "name", "Team B");
                state.put("result", "Innings break — " + teamBName + " need " + newTarget
                        + " runs in " + oversLimit + " overs.");
            } else {
                state.put("phase", "COMPLETED");
                Map<String, Object> firstInn = history.stream()
                        .filter(h -> intVal(h, "innings", 0) == 1)
                        .findFirst()
                        .orElse(null);
                if (targetReached) {
                    int wicketsLeft = 10 - wickets;
                    state.put("result", str(inn, "battingTeamName", "")
                            + " won by " + wicketsLeft + " wicket" + (wicketsLeft == 1 ? "" : "s") + ".");
                } else if (firstInn != null && runs == intVal(firstInn, "runs", 0)) {
                    state.put("result", "Match tied.");
                } else {
                    int runMargin = (firstInn != null ? intVal(firstInn, "runs", 0) : 0) - runs;
                    state.put("result", str(inn, "bowlingTeamName", "")
                            + " won by " + runMargin + " run" + (runMargin == 1 ? "" : "s") + ".");
                }
            }
        }

        Map<String, Object> scoreboard = buildScoreboardSnapshot(state);
        String commentary = buildCommentary(kind, batterName, bowlerName, runsBat, runsExtra, wicketType);

        Map<String, Object> ball = new LinkedHashMap<>();
        ball.put("cycleId", intVal(state, "cycleId", 1));
        ball.put("innings", intVal(state, "innings", 1));
        ball.put("overNumber", overNumber);
        ball.put("ballInOver", ballInOver);
        ball.put("overDisplay", overDisplay);
        ball.put("isLegal", isLegal);
        ball.put("runsBat", runsBat);
        ball.put("runsExtra", runsExtra);
        ball.put("runsTotal", runsTotal);
        ball.put("extraType", extraType);
        ball.put("isWicket", isWicket);
        ball.put("wicketType", wicketType);
        ball.put("batterOut", batterOut);
        ball.put("batter", batterName);
        ball.put("nonStriker", nonStrikerName);
        ball.put("bowler", bowlerName);
        ball.put("token", token);
        ball.put("eventTag", eventTag);
        ball.put("commentary", commentary);
        ball.put("scoreboard", scoreboard);

        return new DeliveryResult(state, ball);
    }

    public static Map<String, Object> buildScoreboardSnapshot(Map<String, Object> state) {
        Map<String, Object> inn = map(state, "current");
        int oversLimit = intVal(state, "oversLimit", 20);
        int maxLegalBalls = oversLimit * 6;
        int legalBalls = intVal(inn, "legalBalls", 0);
        int runs = intVal(inn, "runs", 0);
        int wickets = intVal(inn, "wickets", 0);
        int innings = intVal(state, "innings", 1);
        Integer target = nullableInt(state, "target");

        int ballsRemaining = Math.max(0, maxLegalBalls - legalBalls);
        Integer requiredRuns = (innings == 2 && target != null) ? Math.max(0, target - runs) : null;

        List<Map<String, Object>> battingCardRaw = listOfMaps(inn, "battingCard");
        List<Map<String, Object>> bowlingCardRaw = listOfMaps(inn, "bowlingCard");
        int strikerIdx = intVal(inn, "strikerIdx", 0);
        int nonStrikerIdx = intVal(inn, "nonStrikerIdx", 1);
        int bowlerIdx = intVal(inn, "bowlerIdx", 0);

        Map<String, Object> strikerRaw = safeGet(battingCardRaw, strikerIdx);
        Map<String, Object> nonStrikerRaw = safeGet(battingCardRaw, nonStrikerIdx);
        Map<String, Object> bowlerRaw = safeGet(bowlingCardRaw, bowlerIdx);

        List<Map<String, Object>> battingSummary = new ArrayList<>();
        for (int i = 0; i < battingCardRaw.size(); i++) {
            Map<String, Object> b = battingCardRaw.get(i);
            if (intVal(b, "balls", 0) > 0 || boolVal(b, "isOut", false)
                    || i == strikerIdx || i == nonStrikerIdx) {
                battingSummary.add(formatBatter(b));
            }
        }

        List<Map<String, Object>> bowlingSummary = new ArrayList<>();
        for (int i = 0; i < bowlingCardRaw.size(); i++) {
            Map<String, Object> bw = bowlingCardRaw.get(i);
            if (intVal(bw, "legalBalls", 0) > 0 || intVal(bw, "runs", 0) > 0 || i == bowlerIdx) {
                bowlingSummary.add(formatBowler(bw));
            }
        }

        List<Map<String, Object>> inningsSummary = new ArrayList<>();
        for (Map<String, Object> h : listOfMaps(state, "inningsHistory")) {
            if (intVal(h, "innings", 0) != innings) {
                inningsSummary.add(deepCopyMap(h));
            }
        }
        inningsSummary.add(summarizeInnings(inn));
        inningsSummary.sort(Comparator.comparingInt(h -> intVal(h, "innings", 0)));

        List<Map<String, Object>> recentAll = listOfMaps(state, "recentBalls");
        int fromIdx = Math.max(0, recentAll.size() - 12);
        List<Map<String, Object>> recentSlice = new ArrayList<>();
        for (int i = fromIdx; i < recentAll.size(); i++) {
            recentSlice.add(deepCopyMap(recentAll.get(i)));
        }

        Map<String, Object> teamsRaw = map(state, "teams");
        Map<String, Object> teamA = map(teamsRaw, "teamA");
        Map<String, Object> teamB = map(teamsRaw, "teamB");

        Map<String, Object> score = new LinkedHashMap<>();
        score.put("runs", runs);
        score.put("wickets", wickets);
        score.put("legalBalls", legalBalls);
        score.put("overs", formatOvers(legalBalls));
        score.put("runRate", calculateRunRate(runs, legalBalls));
        score.put("extras", deepCopyMap(map(inn, "extras")));

        Map<String, Object> battingTeam = new LinkedHashMap<>();
        battingTeam.put("code", str(inn, "battingTeamCode", ""));
        battingTeam.put("name", str(inn, "battingTeamName", ""));

        Map<String, Object> bowlingTeam = new LinkedHashMap<>();
        bowlingTeam.put("code", str(inn, "bowlingTeamCode", ""));
        bowlingTeam.put("name", str(inn, "bowlingTeamName", ""));

        Map<String, Object> teamASummary = new LinkedHashMap<>();
        teamASummary.put("code", str(teamA, "code", ""));
        teamASummary.put("name", str(teamA, "name", ""));
        teamASummary.put("shortName", str(teamA, "shortName", str(teamA, "name", "")));
        teamASummary.put("color", str(teamA, "color", "#1D4ED8"));

        Map<String, Object> teamBSummary = new LinkedHashMap<>();
        teamBSummary.put("code", str(teamB, "code", ""));
        teamBSummary.put("name", str(teamB, "name", ""));
        teamBSummary.put("shortName", str(teamB, "shortName", str(teamB, "name", "")));
        teamBSummary.put("color", str(teamB, "color", "#CA8A04"));

        Map<String, Object> teamsSummary = new LinkedHashMap<>();
        teamsSummary.put("teamA", teamASummary);
        teamsSummary.put("teamB", teamBSummary);

        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("cycleId", intVal(state, "cycleId", 1));
        snapshot.put("innings", innings);
        snapshot.put("oversLimit", oversLimit);
        snapshot.put("phase", str(state, "phase", "LIVE"));
        snapshot.put("status", str(state, "status", "live"));
        snapshot.put("result", state.get("result"));
        snapshot.put("battingTeam", battingTeam);
        snapshot.put("bowlingTeam", bowlingTeam);
        snapshot.put("target", target);
        snapshot.put("requiredRuns", requiredRuns);
        snapshot.put("ballsRemaining", ballsRemaining);
        snapshot.put("requiredRunRate", calculateRequiredRunRate(target, runs, legalBalls, oversLimit));
        snapshot.put("score", score);
        snapshot.put("inningsSummary", inningsSummary);
        snapshot.put("striker", strikerRaw != null ? formatBatter(strikerRaw) : null);
        snapshot.put("nonStriker", nonStrikerRaw != null ? formatBatter(nonStrikerRaw) : null);
        snapshot.put("currentBowler", bowlerRaw != null ? formatBowler(bowlerRaw) : null);
        snapshot.put("currentOver", new ArrayList<>(listOfStrings(inn, "currentOver")));
        snapshot.put("fallOfWickets", deepCopyListOfMaps(listOfMaps(inn, "fallOfWickets")));
        snapshot.put("recentBalls", recentSlice);
        snapshot.put("battingCard", battingSummary);
        snapshot.put("bowlingCard", bowlingSummary);
        snapshot.put("teams", teamsSummary);
        return snapshot;
    }

    public static DeliveryOutcome pickSimulatedOutcome() {
        return pickSimulatedOutcome(DEFAULT_RANDOM::nextDouble);
    }

    public static DeliveryOutcome pickSimulatedOutcome(DoubleSupplier rng) {
        double r = rng.getAsDouble();
        if (r < 0.28) return DeliveryOutcome.run(0);
        if (r < 0.56) return DeliveryOutcome.run(1);
        if (r < 0.67) return DeliveryOutcome.run(2);
        if (r < 0.69) return DeliveryOutcome.run(3);
        if (r < 0.80) return DeliveryOutcome.run(4);
        if (r < 0.86) return DeliveryOutcome.run(6);
        if (r < 0.90) return DeliveryOutcome.wide(1);
        if (r < 0.92) {
            int nbBat = rng.getAsDouble() < 0.25 ? 4 : rng.getAsDouble() < 0.5 ? 1 : 0;
            return DeliveryOutcome.noBall(nbBat);
        }
        if (r < 0.94) return DeliveryOutcome.legBye(1);
        if (r < 0.95) return DeliveryOutcome.bye(1);

        int idx = (int) Math.floor(rng.getAsDouble() * WICKET_TYPES.size()) % WICKET_TYPES.size();
        return DeliveryOutcome.wicket(WICKET_TYPES.get(Math.abs(idx)));
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> buildMatchSummary(MatchRow row) {
        Map<String, Object> scoreboard = buildScoreboardSnapshot(row.state());
        Map<String, Object> teams = (Map<String, Object>) scoreboard.get("teams");

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("id", row.id());
        summary.put("title", row.title());
        summary.put("shortTitle", row.shortTitle());
        summary.put("format", row.format());
        summary.put("venue", row.venue());
        summary.put("status", row.status());
        summary.put("oversLimit", row.oversLimit());
        summary.put("cycleId", row.cycleId());
        summary.put("lastSeq", row.lastSeq());
        summary.put("teamA", teams.get("teamA"));
        summary.put("teamB", teams.get("teamB"));
        summary.put("scoreboard", scoreboard);
        summary.put("updatedAt", row.updatedAt());
        return summary;
    }

    private static Map<String, Object> createInitialMatchStateFromMaps(
            Map<String, Object> teamA, Map<String, Object> teamB, int oversLimit, int cycleId
    ) {
        Map<String, Object> teams = new LinkedHashMap<>();
        teams.put("teamA", teamA);
        teams.put("teamB", teamB);

        Map<String, Object> state = new LinkedHashMap<>();
        state.put("cycleId", cycleId);
        state.put("oversLimit", oversLimit);
        state.put("teams", teams);
        state.put("phase", "LIVE");
        state.put("status", "live");
        state.put("innings", 1);
        state.put("target", null);
        state.put("result", null);
        state.put("inningsHistory", new ArrayList<>());
        state.put("recentBalls", new ArrayList<>());
        state.put("current", createInningsState(teamA, teamB, 1));
        return state;
    }

    private static Map<String, Object> teamSpecToMap(TeamSpec spec) {
        List<Map<String, Object>> players = new ArrayList<>();
        for (PlayerSpec p : spec.players()) {
            Map<String, Object> pm = new LinkedHashMap<>();
            pm.put("name", p.name());
            pm.put("role", p.role());
            players.add(pm);
        }
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("code", spec.code());
        map.put("name", spec.name());
        map.put("shortName", spec.shortName());
        map.put("color", spec.color());
        map.put("players", players);
        map.put("bowlers", new ArrayList<>(spec.bowlers()));
        return map;
    }

    private static Map<String, Object> createInningsState(
            Map<String, Object> battingTeam, Map<String, Object> bowlingTeam, int number
    ) {
        Map<String, Object> extras = new LinkedHashMap<>();
        extras.put("total", 0);
        extras.put("wides", 0);
        extras.put("noBalls", 0);
        extras.put("byes", 0);
        extras.put("legByes", 0);

        List<Map<String, Object>> battingCard = new ArrayList<>();
        for (Map<String, Object> p : listOfMaps(battingTeam, "players")) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("name", str(p, "name", ""));
            entry.put("role", str(p, "role", "BAT"));
            entry.put("runs", 0);
            entry.put("balls", 0);
            entry.put("fours", 0);
            entry.put("sixes", 0);
            entry.put("isOut", false);
            entry.put("dismissal", null);
            battingCard.add(entry);
        }

        List<Map<String, Object>> bowlingCard = new ArrayList<>();
        for (String bowlerName : listOfStrings(bowlingTeam, "bowlers")) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("name", bowlerName);
            entry.put("legalBalls", 0);
            entry.put("maidens", 0);
            entry.put("runs", 0);
            entry.put("wickets", 0);
            entry.put("wides", 0);
            entry.put("noBalls", 0);
            bowlingCard.add(entry);
        }

        Map<String, Object> inn = new LinkedHashMap<>();
        inn.put("number", number);
        inn.put("battingTeamCode", str(battingTeam, "code", ""));
        inn.put("battingTeamName", str(battingTeam, "name", ""));
        inn.put("bowlingTeamCode", str(bowlingTeam, "code", ""));
        inn.put("bowlingTeamName", str(bowlingTeam, "name", ""));
        inn.put("runs", 0);
        inn.put("wickets", 0);
        inn.put("legalBalls", 0);
        inn.put("extras", extras);
        inn.put("battingCard", battingCard);
        inn.put("bowlingCard", bowlingCard);
        inn.put("strikerIdx", 0);
        inn.put("nonStrikerIdx", 1);
        inn.put("nextBatterIdx", 2);
        inn.put("bowlerIdx", 0);
        inn.put("lastBowlerIdx", -1);
        inn.put("bowlerRunsThisOver", 0);
        inn.put("currentOver", new ArrayList<>());
        inn.put("currentOverNumber", 0);
        inn.put("fallOfWickets", new ArrayList<>());
        return inn;
    }

    private static Map<String, Object> summarizeInnings(Map<String, Object> inn) {
        int runs = intVal(inn, "runs", 0);
        int legalBalls = intVal(inn, "legalBalls", 0);
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("innings", intVal(inn, "number", 1));
        summary.put("battingTeamCode", str(inn, "battingTeamCode", ""));
        summary.put("battingTeamName", str(inn, "battingTeamName", ""));
        summary.put("bowlingTeamCode", str(inn, "bowlingTeamCode", ""));
        summary.put("bowlingTeamName", str(inn, "bowlingTeamName", ""));
        summary.put("runs", runs);
        summary.put("wickets", intVal(inn, "wickets", 0));
        summary.put("legalBalls", legalBalls);
        summary.put("overs", formatOvers(legalBalls));
        summary.put("runRate", calculateRunRate(runs, legalBalls));
        summary.put("extras", deepCopyMap(map(inn, "extras")));
        return summary;
    }

    private static Map<String, Object> formatBatter(Map<String, Object> b) {
        int runs = intVal(b, "runs", 0);
        int balls = intVal(b, "balls", 0);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("name", str(b, "name", ""));
        out.put("role", str(b, "role", "BAT"));
        out.put("runs", runs);
        out.put("balls", balls);
        out.put("fours", intVal(b, "fours", 0));
        out.put("sixes", intVal(b, "sixes", 0));
        out.put("strikeRate", calculateStrikeRate(runs, balls));
        out.put("isOut", boolVal(b, "isOut", false));
        out.put("dismissal", b.get("dismissal"));
        return out;
    }

    private static Map<String, Object> formatBowler(Map<String, Object> bw) {
        int legalBalls = intVal(bw, "legalBalls", 0);
        int runs = intVal(bw, "runs", 0);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("name", str(bw, "name", ""));
        out.put("overs", formatOvers(legalBalls));
        out.put("legalBalls", legalBalls);
        out.put("maidens", intVal(bw, "maidens", 0));
        out.put("runs", runs);
        out.put("wickets", intVal(bw, "wickets", 0));
        out.put("economy", calculateEconomy(runs, legalBalls));
        out.put("wides", intVal(bw, "wides", 0));
        out.put("noBalls", intVal(bw, "noBalls", 0));
        return out;
    }

    private static void swapStrike(Map<String, Object> inn) {
        int tmp = intVal(inn, "strikerIdx", 0);
        inn.put("strikerIdx", intVal(inn, "nonStrikerIdx", 1));
        inn.put("nonStrikerIdx", tmp);
    }

    private static int selectNextBowlerIdx(Map<String, Object> inn, int count) {
        if (count <= 1) {
            return 0;
        }
        int candidate = (intVal(inn, "bowlerIdx", 0) + 1) % count;
        if (candidate == intVal(inn, "lastBowlerIdx", -1)) {
            candidate = (candidate + 1) % count;
        }
        return candidate;
    }

    private static String formatDismissal(String wicketType, String bowlerName) {
        return switch (wicketType) {
            case "bowled" -> "b " + bowlerName;
            case "lbw" -> "lbw b " + bowlerName;
            case "stumped" -> "st wk b " + bowlerName;
            case "run out" -> "run out";
            default -> "c fielder b " + bowlerName;
        };
    }

    private static String buildCommentary(
            String kind, String batter, String bowler, int runsBat, int runsExtra, String wicketType
    ) {
        return switch (kind) {
            case "WD" -> runsExtra > 1
                    ? "Wide down leg from " + bowler + ", batters scamper extra runs (" + runsExtra + " wides)."
                    : "Wide ball from " + bowler + ", drifting outside the tramline.";
            case "NB" -> {
                if (runsBat == 6) yield "NO BALL AND SIX! " + batter + " launches " + bowler + " into the stands! Free hit coming up.";
                if (runsBat == 4) yield "NO BALL AND FOUR! " + batter + " cashes in on the overstep from " + bowler + ".";
                if (runsBat > 0) yield "No ball by " + bowler + "! " + batter + " picks up " + runsBat + " off the bat.";
                yield "No ball! " + bowler + " oversteps — extra run awarded.";
            }
            case "BYE" -> runsExtra + " bye" + (runsExtra > 1 ? "s" : "") + "! Beats " + batter + " and the keeper.";
            case "LB" -> runsExtra + " leg bye" + (runsExtra > 1 ? "s" : "") + ", deflected off the pad of " + batter + ".";
            case "WICKET" -> switch (wicketType != null ? wicketType : "caught") {
                case "bowled" -> "WICKET! " + bowler + " shatters the stumps! " + batter + " departs.";
                case "lbw" -> "WICKET! Plumb LBW! " + bowler + " traps " + batter + " right in front.";
                case "stumped" -> "WICKET! Quick glovework — " + batter + " stumped off " + bowler + "!";
                case "run out" -> "WICKET! Direct hit! " + batter + " is run out after a mix-up.";
                default -> "WICKET! " + batter + " skies it and is caught off " + bowler + "!";
            };
            default -> {
                if (runsBat == 6) yield "SIX! Towering hit by " + batter + " off " + bowler + " — sails clean over long-on!";
                if (runsBat == 4) yield "FOUR! Crisp timing from " + batter + ", racing to the boundary off " + bowler + ".";
                if (runsBat == 3) yield "Three runs! Great running between the wickets by " + batter + ".";
                if (runsBat == 2) yield "Two runs pushed into the deep gap by " + batter + ".";
                if (runsBat == 1) yield "Single nudged into the gap by " + batter + " off " + bowler + ".";
                yield "Dot ball. Tight line from " + bowler + " to " + batter + ".";
            }
        };
    }

    private static String makeBallToken(String kind, int runsBat, int runsExtra) {
        return switch (kind) {
            case "WD" -> runsExtra > 1 ? runsExtra + "WD" : "WD";
            case "NB" -> runsBat > 0 ? "NB+" + runsBat : "NB";
            case "BYE" -> runsExtra + "B";
            case "LB" -> runsExtra + "LB";
            case "WICKET" -> "W";
            default -> String.valueOf(runsBat);
        };
    }

    private static String makeEventTag(String kind, int runsBat) {
        return switch (kind) {
            case "WD" -> "WIDE";
            case "NB" -> "NO_BALL";
            case "BYE" -> "BYE";
            case "LB" -> "LEG_BYE";
            case "WICKET" -> "WICKET";
            default -> {
                if (runsBat == 6) yield "SIX";
                if (runsBat == 4) yield "FOUR";
                if (runsBat == 0) yield "DOT";
                yield "RUN";
            }
        };
    }

    private static double round2(double value) {
        return BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP).doubleValue();
    }

    private static void addInt(Map<String, Object> target, String key, int delta) {
        target.put(key, intVal(target, key, 0) + delta);
    }

    private static int intVal(Map<String, Object> map, String key, int fallback) {
        Object val = map.get(key);
        if (val instanceof Number n) {
            return n.intValue();
        }
        return fallback;
    }

    private static Integer nullableInt(Map<String, Object> map, String key) {
        Object val = map.get(key);
        if (val instanceof Number n) {
            return n.intValue();
        }
        return null;
    }

    private static boolean boolVal(Map<String, Object> map, String key, boolean fallback) {
        Object val = map.get(key);
        if (val instanceof Boolean b) {
            return b;
        }
        return fallback;
    }

    private static String str(Map<String, Object> map, String key, String fallback) {
        Object val = map.get(key);
        return val instanceof String s ? s : fallback;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Map<String, Object> parent, String key) {
        Object val = parent.get(key);
        if (val instanceof Map<?, ?> m) {
            return (Map<String, Object>) m;
        }
        Map<String, Object> empty = new LinkedHashMap<>();
        parent.put(key, empty);
        return empty;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> listOfMaps(Map<String, Object> parent, String key) {
        Object val = parent.get(key);
        if (val instanceof List<?> l) {
            return (List<Map<String, Object>>) l;
        }
        List<Map<String, Object>> empty = new ArrayList<>();
        parent.put(key, empty);
        return empty;
    }

    @SuppressWarnings("unchecked")
    private static List<String> listOfStrings(Map<String, Object> parent, String key) {
        Object val = parent.get(key);
        if (val instanceof List<?> l) {
            return (List<String>) l;
        }
        List<String> empty = new ArrayList<>();
        parent.put(key, empty);
        return empty;
    }

    private static Map<String, Object> safeGet(List<Map<String, Object>> list, int idx) {
        if (idx >= 0 && idx < list.size()) {
            return list.get(idx);
        }
        return null;
    }

    private static Map<String, Object> deepCopyMap(Map<String, Object> source) {
        Map<String, Object> copy = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : source.entrySet()) {
            copy.put(entry.getKey(), deepCopyValue(entry.getValue()));
        }
        return copy;
    }

    private static List<Map<String, Object>> deepCopyListOfMaps(List<Map<String, Object>> source) {
        List<Map<String, Object>> copy = new ArrayList<>(source.size());
        for (Map<String, Object> item : source) {
            copy.add(deepCopyMap(item));
        }
        return copy;
    }

    @SuppressWarnings("unchecked")
    private static Object deepCopyValue(Object value) {
        if (value instanceof Map<?, ?> m) {
            return deepCopyMap((Map<String, Object>) m);
        }
        if (value instanceof List<?> l) {
            List<Object> copy = new ArrayList<>(l.size());
            for (Object item : l) {
                copy.add(deepCopyValue(item));
            }
            return copy;
        }
        return value;
    }
}
