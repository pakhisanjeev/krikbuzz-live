import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import {
  applyDelivery,
  buildScoreboardSnapshot,
  calculateEconomy,
  calculateRequiredRunRate,
  calculateRunRate,
  calculateStrikeRate,
  createInitialMatchState,
  formatOvers,
  pickSimulatedOutcome,
} from '../../backend/src/cricket/engine.js';
import { TEAMS } from '../../backend/src/cricket/teams.js';

function newMatch(oversLimit = 20, cycleId = 1) {
  return createInitialMatchState({
    teamA: TEAMS.MUM,
    teamB: TEAMS.CHE,
    oversLimit,
    cycleId,
  });
}

describe('Cricket Math Helpers', () => {
  it('formats overs accurately from legal ball count', () => {
    assert.equal(formatOvers(0), '0.0');
    assert.equal(formatOvers(1), '0.1');
    assert.equal(formatOvers(5), '0.5');
    assert.equal(formatOvers(6), '1.0');
    assert.equal(formatOvers(27), '4.3');
    assert.equal(formatOvers(120), '20.0');
  });

  it('calculates run rate safely when legalBalls === 0', () => {
    assert.equal(calculateRunRate(0, 0), 0);
    assert.equal(calculateRunRate(5, 0), 0); // extras before any legal ball
    assert.equal(calculateRunRate(30, 36), 5);
    assert.equal(calculateRunRate(45, 27), 10);
    assert.equal(calculateRunRate(19, 14), 8.14);
  });

  it('calculates required run rate, strike rate, and economy safely', () => {
    assert.equal(calculateRequiredRunRate(null, 0, 0, 20), null);
    assert.equal(calculateRequiredRunRate(100, 100, 60, 20), 0);
    assert.equal(calculateRequiredRunRate(121, 61, 60, 20), 6);
    assert.equal(calculateStrikeRate(0, 0), 0);
    assert.equal(calculateStrikeRate(30, 20), 150);
    assert.equal(calculateEconomy(10, 0), 0);
    assert.equal(calculateEconomy(18, 12), 9);
  });
});

describe('Cricket Engine Delivery Rules', () => {
  it('handles wides without incrementing legal balls, overs, or batter balls faced', () => {
    let state = newMatch(20);
    const initialStriker = state.current.battingCard[0].name;
    const initialBowler = state.current.bowlingCard[0].name;

    const r1 = applyDelivery(state, { kind: 'WD', runsExtra: 1 });
    state = r1.nextState;

    assert.equal(r1.ball.isLegal, false);
    assert.equal(r1.ball.extraType, 'WD');
    assert.equal(r1.ball.runsTotal, 1);
    assert.equal(r1.ball.overDisplay, '0.0');
    assert.equal(state.current.runs, 1);
    assert.equal(state.current.legalBalls, 0);
    assert.equal(state.current.extras.wides, 1);
    assert.equal(state.current.extras.total, 1);
    assert.equal(r1.ball.scoreboard.score.runRate, 0);
    assert.equal(r1.ball.scoreboard.striker.name, initialStriker);
    assert.equal(r1.ball.scoreboard.striker.balls, 0);
    assert.equal(r1.ball.scoreboard.currentBowler.name, initialBowler);
    assert.equal(r1.ball.scoreboard.currentBowler.runs, 1);
    assert.equal(r1.ball.scoreboard.currentBowler.legalBalls, 0);

    // 2-run wide rotates strike, still illegal
    const r2 = applyDelivery(state, { kind: 'WD', runsExtra: 2 });
    state = r2.nextState;
    assert.equal(state.current.runs, 3);
    assert.equal(state.current.legalBalls, 0);
    assert.notEqual(r2.ball.scoreboard.striker.name, initialStriker);
  });

  it('handles no-balls without incrementing legal balls, while crediting batter runs and bowler runs', () => {
    let state = newMatch(20);
    const strikerBefore = state.current.battingCard[0].name;

    const r1 = applyDelivery(state, { kind: 'NB', runsBat: 4 });
    state = r1.nextState;

    assert.equal(r1.ball.isLegal, false);
    assert.equal(r1.ball.extraType, 'NB');
    assert.equal(r1.ball.runsBat, 4);
    assert.equal(r1.ball.runsExtra, 1);
    assert.equal(r1.ball.runsTotal, 5);
    assert.equal(r1.ball.overDisplay, '0.0');
    assert.equal(state.current.runs, 5);
    assert.equal(state.current.legalBalls, 0);
    assert.equal(state.current.extras.noBalls, 1);
    assert.equal(r1.ball.scoreboard.striker.name, strikerBefore);
    assert.equal(r1.ball.scoreboard.striker.runs, 4);
    assert.equal(r1.ball.scoreboard.striker.balls, 1);
    assert.equal(r1.ball.scoreboard.striker.fours, 1);
    assert.equal(r1.ball.scoreboard.currentBowler.runs, 5);
    assert.equal(r1.ball.scoreboard.currentBowler.legalBalls, 0);
    assert.equal(r1.ball.scoreboard.currentBowler.noBalls, 1);

    // No-ball + 1 rotates strike
    const r2 = applyDelivery(state, { kind: 'NB', runsBat: 1 });
    assert.notEqual(r2.ball.scoreboard.striker.name, strikerBefore);
    assert.equal(r2.nextState.current.runs, 7);
    assert.equal(r2.nextState.current.legalBalls, 0);
  });

  it('tracks byes and leg-byes as legal balls without charging bowler or batter runs', () => {
    let state = newMatch(20);
    const r1 = applyDelivery(state, { kind: 'BYE', runsExtra: 1 });
    state = r1.nextState;
    const r2 = applyDelivery(state, { kind: 'LB', runsExtra: 2 });
    state = r2.nextState;

    assert.equal(state.current.runs, 3);
    assert.equal(state.current.legalBalls, 2);
    assert.equal(r2.ball.overDisplay, '0.2');
    assert.equal(state.current.extras.byes, 1);
    assert.equal(state.current.extras.legByes, 2);
    assert.equal(state.current.extras.total, 3);
    assert.equal(state.current.bowlingCard[0].runs, 0);
    assert.equal(state.current.bowlingCard[0].legalBalls, 2);
    assert.equal(state.current.battingCard[0].runs, 0);
    assert.equal(state.current.battingCard[1].runs, 0);
  });

  it('rotates strike on odd runs, ends overs after 6 legal balls, switches bowler, and tracks maidens', () => {
    let state = newMatch(20);
    const firstBowler = state.current.bowlingCard[0].name;
    const opener1 = state.current.battingCard[0].name;
    const opener2 = state.current.battingCard[1].name;

    // Bowl 6 dots + 1 wide (7 deliveries, 6 legal balls)
    for (let i = 0; i < 6; i += 1) {
      if (i === 3) {
        state = applyDelivery(state, { kind: 'WD', runsExtra: 1 }).nextState;
      }
      state = applyDelivery(state, { kind: 'RUN', runs: 0 }).nextState;
    }

    assert.equal(state.current.legalBalls, 6);
    assert.equal(formatOvers(state.current.legalBalls), '1.0');
    assert.equal(state.current.runs, 1);
    // Wide conceded 1 run, so NOT a maiden
    assert.equal(state.current.bowlingCard[0].maidens, 0);
    // Strike swapped at end of over
    assert.equal(state.current.battingCard[state.current.strikerIdx].name, opener2);
    assert.notEqual(state.current.bowlingCard[state.current.bowlerIdx].name, firstBowler);

    // Next over: 6 pure dots => maiden!
    const secondBowlerIdx = state.current.bowlerIdx;
    for (let i = 0; i < 6; i += 1) {
      state = applyDelivery(state, { kind: 'RUN', runs: 0 }).nextState;
    }
    assert.equal(state.current.bowlingCard[secondBowlerIdx].maidens, 1);
    assert.equal(state.current.battingCard[state.current.strikerIdx].name, opener1);
  });

  it('records wickets, fall of wickets, and only credits non-run-out wickets to bowler', () => {
    let state = newMatch(20);
    const r1 = applyDelivery(state, { kind: 'WICKET', wicketType: 'bowled' });
    state = r1.nextState;

    assert.equal(state.current.wickets, 1);
    assert.equal(state.current.bowlingCard[0].wickets, 1);
    assert.equal(state.current.fallOfWickets.length, 1);
    assert.equal(state.current.fallOfWickets[0].wicketNumber, 1);
    assert.equal(state.current.fallOfWickets[0].overs, '0.1');
    assert.equal(state.current.battingCard[0].isOut, true);
    assert.equal(state.current.battingCard[state.current.strikerIdx].name, TEAMS.MUM.players[2].name);

    // Run out should NOT increment bowler wickets
    const r2 = applyDelivery(state, { kind: 'WICKET', wicketType: 'run out' });
    state = r2.nextState;
    assert.equal(state.current.wickets, 2);
    assert.equal(state.current.bowlingCard[0].wickets, 1);
    assert.equal(state.current.fallOfWickets.length, 2);
  });

  it('transitions innings cleanly and increments cycleId when looping a completed match', () => {
    let state = newMatch(1, 1); // 1-over match for fast cycle test

    // Innings 1: 6 legal deliveries scoring 12 runs
    for (let i = 0; i < 6; i += 1) {
      state = applyDelivery(state, { kind: 'RUN', runs: 2 }).nextState;
    }
    assert.equal(state.phase, 'INNINGS_BREAK');
    assert.equal(state.target, 13);
    assert.equal(state.innings, 1);

    // Innings 2: chase target in 3 balls (6 + 6 + 1 = 13)
    let res;
    res = applyDelivery(state, { kind: 'RUN', runs: 6 });
    state = res.nextState;
    assert.equal(state.phase, 'LIVE');
    assert.equal(state.innings, 2);
    assert.equal(state.current.runs, 6);
    assert.equal(state.current.legalBalls, 1);

    state = applyDelivery(state, { kind: 'RUN', runs: 6 }).nextState;
    res = applyDelivery(state, { kind: 'RUN', runs: 1 });
    state = res.nextState;
    assert.equal(state.phase, 'COMPLETED');
    assert.match(state.result, /won by 10 wickets/i);

    // Next ball rolls over into cycleId 2 with clean reset
    const nextCycle = applyDelivery(state, { kind: 'RUN', runs: 4 });
    assert.equal(nextCycle.nextState.cycleId, 2);
    assert.equal(nextCycle.ball.cycleId, 2);
    assert.equal(nextCycle.nextState.innings, 1);
    assert.equal(nextCycle.nextState.target, null);
    assert.equal(nextCycle.nextState.current.runs, 4);
    assert.equal(nextCycle.nextState.current.legalBalls, 1);
    assert.equal(nextCycle.ball.overDisplay, '0.1');
    assert.equal(nextCycle.nextState.current.fallOfWickets.length, 0);
  });

  it('produces valid scoreboard snapshots across 200 simulated deliveries', () => {
    let seed = 42;
    const rng = () => {
      seed = (seed * 1664525 + 1013904223) % 4294967296;
      return seed / 4294967296;
    };

    let state = newMatch(2, 1); // 2-over match to guarantee multiple cycles
    let sawCycle2 = false;
    for (let i = 0; i < 200; i += 1) {
      const outcome = pickSimulatedOutcome(state, rng);
      const { nextState, ball } = applyDelivery(state, outcome);
      state = nextState;
      if (state.cycleId >= 2) sawCycle2 = true;

      const snap = buildScoreboardSnapshot(state);
      assert.ok(Number.isFinite(snap.score.runRate));
      assert.ok(snap.score.runs >= 0);
      assert.match(ball.overDisplay, /^\d+\.[0-5]$/);
    }
    assert.equal(sawCycle2, true);
  });
});
