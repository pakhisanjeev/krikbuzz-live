package com.krikbuzz.live.cricket;

import static org.junit.jupiter.api.Assertions.*;

import com.krikbuzz.live.model.DeliveryOutcome;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.DoubleSupplier;
import org.junit.jupiter.api.Test;

class CricketEngineTest {

    private Map<String, Object> newMatch(int oversLimit, int cycleId) {
        return CricketEngine.createInitialMatchState(Teams.MUM, Teams.CHE, oversLimit, cycleId);
    }

    @Test
    void formatsOversAccuratelyFromLegalBallCount() {
        assertEquals("0.0", CricketEngine.formatOvers(0));
        assertEquals("0.1", CricketEngine.formatOvers(1));
        assertEquals("0.5", CricketEngine.formatOvers(5));
        assertEquals("1.0", CricketEngine.formatOvers(6));
        assertEquals("4.3", CricketEngine.formatOvers(27));
        assertEquals("20.0", CricketEngine.formatOvers(120));
        assertEquals("0.0", CricketEngine.formatOvers(-3));
    }

    @Test
    void calculatesRunRateSafelyWhenLegalBallsIsZero() {
        assertEquals(0.0, CricketEngine.calculateRunRate(0, 0));
        assertEquals(0.0, CricketEngine.calculateRunRate(5, 0));
        assertEquals(5.0, CricketEngine.calculateRunRate(30, 36));
        assertEquals(10.0, CricketEngine.calculateRunRate(45, 27));
        assertEquals(8.14, CricketEngine.calculateRunRate(19, 14));
    }

    @Test
    void calculatesRequiredRunRateStrikeRateAndEconomySafely() {
        assertNull(CricketEngine.calculateRequiredRunRate(null, 0, 0, 20));
        assertEquals(0.0, CricketEngine.calculateRequiredRunRate(100, 100, 60, 20));
        assertEquals(6.0, CricketEngine.calculateRequiredRunRate(121, 61, 60, 20));
        assertNull(CricketEngine.calculateRequiredRunRate(150, 120, 120, 20));
        assertEquals(0.0, CricketEngine.calculateStrikeRate(0, 0));
        assertEquals(150.0, CricketEngine.calculateStrikeRate(30, 20));
        assertEquals(0.0, CricketEngine.calculateEconomy(10, 0));
        assertEquals(9.0, CricketEngine.calculateEconomy(18, 12));
    }

    @Test
    @SuppressWarnings("unchecked")
    void handlesWidesWithoutIncrementingLegalBallsOversOrBatterBalls() {
        Map<String, Object> state = newMatch(20, 1);
        Map<String, Object> inn0 = (Map<String, Object>) state.get("current");
        String initialStriker = (String) ((List<Map<String, Object>>) inn0.get("battingCard")).get(0).get("name");
        String initialBowler = (String) ((List<Map<String, Object>>) inn0.get("bowlingCard")).get(0).get("name");

        CricketEngine.DeliveryResult r1 = CricketEngine.applyDelivery(state, DeliveryOutcome.wide(1));
        state = r1.nextState();
        Map<String, Object> inn = (Map<String, Object>) state.get("current");
        Map<String, Object> extras = (Map<String, Object>) inn.get("extras");
        Map<String, Object> sb = (Map<String, Object>) r1.ball().get("scoreboard");
        Map<String, Object> score = (Map<String, Object>) sb.get("score");
        Map<String, Object> striker = (Map<String, Object>) sb.get("striker");
        Map<String, Object> bowler = (Map<String, Object>) sb.get("currentBowler");

        assertEquals(false, r1.ball().get("isLegal"));
        assertEquals("WD", r1.ball().get("extraType"));
        assertEquals(1, r1.ball().get("runsTotal"));
        assertEquals("0.0", r1.ball().get("overDisplay"));
        assertEquals(1, inn.get("runs"));
        assertEquals(0, inn.get("legalBalls"));
        assertEquals(1, extras.get("wides"));
        assertEquals(1, extras.get("total"));
        assertEquals(0.0, score.get("runRate"));
        assertEquals(initialStriker, striker.get("name"));
        assertEquals(0, striker.get("balls"));
        assertEquals(initialBowler, bowler.get("name"));
        assertEquals(1, bowler.get("runs"));
        assertEquals(0, bowler.get("legalBalls"));

        // 2-run wide rotates strike, still illegal
        CricketEngine.DeliveryResult r2 = CricketEngine.applyDelivery(state, DeliveryOutcome.wide(2));
        state = r2.nextState();
        Map<String, Object> inn2 = (Map<String, Object>) state.get("current");
        Map<String, Object> sb2 = (Map<String, Object>) r2.ball().get("scoreboard");
        assertEquals(3, inn2.get("runs"));
        assertEquals(0, inn2.get("legalBalls"));
        assertNotEquals(initialStriker, ((Map<String, Object>) sb2.get("striker")).get("name"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void handlesNoBallsWithoutIncrementingLegalBallsWhileCreditingBatterAndBowler() {
        Map<String, Object> state = newMatch(20, 1);
        Map<String, Object> inn0 = (Map<String, Object>) state.get("current");
        String strikerBefore = (String) ((List<Map<String, Object>>) inn0.get("battingCard")).get(0).get("name");

        CricketEngine.DeliveryResult r1 = CricketEngine.applyDelivery(state, DeliveryOutcome.noBall(4));
        state = r1.nextState();
        Map<String, Object> inn = (Map<String, Object>) state.get("current");
        Map<String, Object> extras = (Map<String, Object>) inn.get("extras");
        Map<String, Object> sb = (Map<String, Object>) r1.ball().get("scoreboard");
        Map<String, Object> striker = (Map<String, Object>) sb.get("striker");
        Map<String, Object> bowler = (Map<String, Object>) sb.get("currentBowler");

        assertEquals(false, r1.ball().get("isLegal"));
        assertEquals("NB", r1.ball().get("extraType"));
        assertEquals(4, r1.ball().get("runsBat"));
        assertEquals(1, r1.ball().get("runsExtra"));
        assertEquals(5, r1.ball().get("runsTotal"));
        assertEquals("0.0", r1.ball().get("overDisplay"));
        assertEquals(5, inn.get("runs"));
        assertEquals(0, inn.get("legalBalls"));
        assertEquals(1, extras.get("noBalls"));
        assertEquals(strikerBefore, striker.get("name"));
        assertEquals(4, striker.get("runs"));
        assertEquals(1, striker.get("balls"));
        assertEquals(1, striker.get("fours"));
        assertEquals(5, bowler.get("runs"));
        assertEquals(0, bowler.get("legalBalls"));
        assertEquals(1, bowler.get("noBalls"));

        // No-ball + 1 rotates strike
        CricketEngine.DeliveryResult r2 = CricketEngine.applyDelivery(state, DeliveryOutcome.noBall(1));
        Map<String, Object> sb2 = (Map<String, Object>) r2.ball().get("scoreboard");
        assertNotEquals(strikerBefore, ((Map<String, Object>) sb2.get("striker")).get("name"));
        assertEquals(7, ((Map<String, Object>) r2.nextState().get("current")).get("runs"));
        assertEquals(0, ((Map<String, Object>) r2.nextState().get("current")).get("legalBalls"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void tracksByesAndLegByesAsLegalBallsWithoutChargingBowlerOrBatterRuns() {
        Map<String, Object> state = newMatch(20, 1);
        state = CricketEngine.applyDelivery(state, DeliveryOutcome.bye(1)).nextState();
        CricketEngine.DeliveryResult r2 = CricketEngine.applyDelivery(state, DeliveryOutcome.legBye(2));
        state = r2.nextState();

        Map<String, Object> inn = (Map<String, Object>) state.get("current");
        Map<String, Object> extras = (Map<String, Object>) inn.get("extras");
        List<Map<String, Object>> bowling = (List<Map<String, Object>>) inn.get("bowlingCard");
        List<Map<String, Object>> batting = (List<Map<String, Object>>) inn.get("battingCard");

        assertEquals(3, inn.get("runs"));
        assertEquals(2, inn.get("legalBalls"));
        assertEquals("0.2", r2.ball().get("overDisplay"));
        assertEquals(1, extras.get("byes"));
        assertEquals(2, extras.get("legByes"));
        assertEquals(3, extras.get("total"));
        assertEquals(0, bowling.get(0).get("runs"));
        assertEquals(2, bowling.get(0).get("legalBalls"));
        assertEquals(0, batting.get(0).get("runs"));
        assertEquals(0, batting.get(1).get("runs"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void rotatesStrikeEndsOversSwitchesBowlerAndTracksMaidens() {
        Map<String, Object> state = newMatch(20, 1);
        Map<String, Object> inn0 = (Map<String, Object>) state.get("current");
        List<Map<String, Object>> batters0 = (List<Map<String, Object>>) inn0.get("battingCard");
        List<Map<String, Object>> bowlers0 = (List<Map<String, Object>>) inn0.get("bowlingCard");
        String firstBowler = (String) bowlers0.get(0).get("name");
        String opener1 = (String) batters0.get(0).get("name");
        String opener2 = (String) batters0.get(1).get("name");

        for (int i = 0; i < 6; i++) {
            if (i == 3) {
                state = CricketEngine.applyDelivery(state, DeliveryOutcome.wide(1)).nextState();
            }
            state = CricketEngine.applyDelivery(state, DeliveryOutcome.run(0)).nextState();
        }

        Map<String, Object> inn = (Map<String, Object>) state.get("current");
        List<Map<String, Object>> batters = (List<Map<String, Object>>) inn.get("battingCard");
        List<Map<String, Object>> bowlers = (List<Map<String, Object>>) inn.get("bowlingCard");
        assertEquals(6, inn.get("legalBalls"));
        assertEquals("1.0", CricketEngine.formatOvers((Integer) inn.get("legalBalls")));
        assertEquals(1, inn.get("runs"));
        assertEquals(0, bowlers.get(0).get("maidens"));
        assertEquals(opener2, batters.get((Integer) inn.get("strikerIdx")).get("name"));
        assertNotEquals(firstBowler, bowlers.get((Integer) inn.get("bowlerIdx")).get("name"));

        int secondBowlerIdx = (Integer) inn.get("bowlerIdx");
        for (int i = 0; i < 6; i++) {
            state = CricketEngine.applyDelivery(state, DeliveryOutcome.run(0)).nextState();
        }
        Map<String, Object> inn2 = (Map<String, Object>) state.get("current");
        List<Map<String, Object>> batters2 = (List<Map<String, Object>>) inn2.get("battingCard");
        List<Map<String, Object>> bowlers2 = (List<Map<String, Object>>) inn2.get("bowlingCard");
        assertEquals(1, bowlers2.get(secondBowlerIdx).get("maidens"));
        assertEquals(opener1, batters2.get((Integer) inn2.get("strikerIdx")).get("name"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void recordsWicketsAndFallOfWicketsWithoutCreditingRunOutToBowler() {
        Map<String, Object> state = newMatch(20, 1);
        state = CricketEngine.applyDelivery(state, DeliveryOutcome.wicket("bowled")).nextState();

        Map<String, Object> inn1 = (Map<String, Object>) state.get("current");
        List<Map<String, Object>> fow1 = (List<Map<String, Object>>) inn1.get("fallOfWickets");
        List<Map<String, Object>> batters1 = (List<Map<String, Object>>) inn1.get("battingCard");
        List<Map<String, Object>> bowlers1 = (List<Map<String, Object>>) inn1.get("bowlingCard");
        assertEquals(1, inn1.get("wickets"));
        assertEquals(1, bowlers1.get(0).get("wickets"));
        assertEquals(1, fow1.size());
        assertEquals(1, fow1.get(0).get("wicketNumber"));
        assertEquals("0.1", fow1.get(0).get("overs"));
        assertEquals(true, batters1.get(0).get("isOut"));
        assertEquals(Teams.MUM.players().get(2).name(), batters1.get((Integer) inn1.get("strikerIdx")).get("name"));

        // Run out MUST NOT increment bowler wickets
        state = CricketEngine.applyDelivery(state, DeliveryOutcome.wicket("run out")).nextState();
        Map<String, Object> inn2 = (Map<String, Object>) state.get("current");
        List<Map<String, Object>> fow2 = (List<Map<String, Object>>) inn2.get("fallOfWickets");
        List<Map<String, Object>> bowlers2 = (List<Map<String, Object>>) inn2.get("bowlingCard");
        assertEquals(2, inn2.get("wickets"));
        assertEquals(1, bowlers2.get(0).get("wickets"));
        assertEquals(2, fow2.size());
    }

    @Test
    @SuppressWarnings("unchecked")
    void transitionsInningsAndIncrementsCycleIdOnMatchRollover() {
        Map<String, Object> state = newMatch(1, 1);

        for (int i = 0; i < 6; i++) {
            state = CricketEngine.applyDelivery(state, DeliveryOutcome.run(2)).nextState();
        }
        assertEquals("INNINGS_BREAK", state.get("phase"));
        assertEquals(13, state.get("target"));
        assertEquals(1, state.get("innings"));

        state = CricketEngine.applyDelivery(state, DeliveryOutcome.run(6)).nextState();
        assertEquals("LIVE", state.get("phase"));
        assertEquals(2, state.get("innings"));
        assertEquals(6, ((Map<String, Object>) state.get("current")).get("runs"));
        assertEquals(1, ((Map<String, Object>) state.get("current")).get("legalBalls"));

        state = CricketEngine.applyDelivery(state, DeliveryOutcome.run(6)).nextState();
        state = CricketEngine.applyDelivery(state, DeliveryOutcome.run(1)).nextState();
        assertEquals("COMPLETED", state.get("phase"));
        assertTrue(String.valueOf(state.get("result")).toLowerCase().contains("won by 10 wickets"));

        CricketEngine.DeliveryResult nextCycle = CricketEngine.applyDelivery(state, DeliveryOutcome.run(4));
        Map<String, Object> cycleInn = (Map<String, Object>) nextCycle.nextState().get("current");
        assertEquals(2, nextCycle.nextState().get("cycleId"));
        assertEquals(2, nextCycle.ball().get("cycleId"));
        assertEquals(1, nextCycle.nextState().get("innings"));
        assertNull(nextCycle.nextState().get("target"));
        assertEquals(4, cycleInn.get("runs"));
        assertEquals(1, cycleInn.get("legalBalls"));
        assertEquals("0.1", nextCycle.ball().get("overDisplay"));
        assertEquals(0, ((List<?>) cycleInn.get("fallOfWickets")).size());
    }

    @Test
    @SuppressWarnings("unchecked")
    void producesValidScoreboardSnapshotsAcross200SimulatedDeliveriesWithMonotonicSeq() {
        AtomicLong seed = new AtomicLong(42L);
        DoubleSupplier rng = () -> {
            long next = (seed.get() * 1664525L + 1013904223L) % 4294967296L;
            seed.set(next);
            return next / 4294967296.0;
        };

        Map<String, Object> state = newMatch(2, 1);
        boolean sawCycle2 = false;
        int prevSeq = 0;

        for (int seq = 1; seq <= 200; seq++) {
            DeliveryOutcome outcome = CricketEngine.pickSimulatedOutcome(rng);
            CricketEngine.DeliveryResult res = CricketEngine.applyDelivery(state, outcome);
            state = res.nextState();
            if ((Integer) state.get("cycleId") >= 2) {
                sawCycle2 = true;
            }
            assertTrue(seq > prevSeq);
            prevSeq = seq;

            Map<String, Object> snap = CricketEngine.buildScoreboardSnapshot(state);
            Map<String, Object> score = (Map<String, Object>) snap.get("score");
            double runRate = ((Number) score.get("runRate")).doubleValue();
            int runs = ((Number) score.get("runs")).intValue();
            assertTrue(Double.isFinite(runRate));
            assertTrue(runs >= 0);
            assertTrue(String.valueOf(res.ball().get("overDisplay")).matches("^\\d+\\.[0-5]$"));
        }
        assertTrue(sawCycle2, "Expected match to loop into cycle 2 within 200 deliveries in a 2-over game");
    }
}
