import { describe, expect, it } from 'vitest';
import {
  buildPredictionPayload,
  formatOverLabel,
  getChaseStatusBanner,
  getNextUnlockedOver,
  isOverLocked,
  mergeBall,
  mergeBalls,
  patchBallCommentary,
} from '../lib/matchUtils.js';
import { loadOfflineSnapshot, saveOfflineSnapshot } from '../lib/storage.js';

function createMemoryStorage() {
  const store = new Map();
  return {
    getItem: (k) => (store.has(k) ? store.get(k) : null),
    setItem: (k, v) => store.set(k, String(v)),
    removeItem: (k) => store.delete(k),
  };
}

describe('WS ball deduplication and in-place commentary patch', () => {
  it('deduplicates balls by seq and maintains strict ascending order', () => {
    const initial = [
      { seq: 2, commentary: 'Ball 2', runsTotal: 4 },
      { seq: 1, commentary: 'Ball 1', runsTotal: 0 },
    ];
    const merged = mergeBalls(initial, [
      { seq: 2, commentary: 'Duplicate 2', runsTotal: 4 },
      { seq: 3, commentary: 'Ball 3', runsTotal: 6 },
    ]);

    expect(merged.map((b) => b.seq)).toEqual([1, 2, 3]);
    expect(merged.length).toBe(3);

    const afterOne = mergeBall(merged, { seq: 3, commentary: 'Dup 3', runsTotal: 6 });
    expect(afterOne.map((b) => b.seq)).toEqual([1, 2, 3]);
  });

  it('patches async AI commentary onto the exact seq ball and preserves it across replay merges', () => {
    const balls = [
      { seq: 10, commentary: 'Pending...', runsTotal: 4 },
      { seq: 11, commentary: 'Pending...', runsTotal: 1 },
    ];

    const patched = patchBallCommentary(balls, 10, 'AI: Screaming cover drive for FOUR!');
    expect(patched[0].commentary).toBe('AI: Screaming cover drive for FOUR!');
    expect(patched[0].aiPatched).toBe(true);
    expect(patched[1].commentary).toBe('Pending...');
    expect(patched[1].aiPatched).toBeUndefined();

    // Replay arrives with stale commentary -> patched AI commentary must win
    const replayed = mergeBalls(patched, [{ seq: 10, commentary: 'Old DB text', runsTotal: 4 }]);
    expect(replayed[0].commentary).toBe('AI: Screaming cover drive for FOUR!');
    expect(replayed[0].aiPatched).toBe(true);
  });
});

describe('0-indexed over mapping for predictions', () => {
  it('formats 0-indexed backend overs as 1-indexed labels and sends 0-indexed payloads', () => {
    expect(formatOverLabel(0)).toBe('Over 1');
    expect(formatOverLabel(4)).toBe('Over 5');

    expect(buildPredictionPayload({ innings: 1, displayOver: 1, bucket: '6-10' })).toEqual({
      innings: 1,
      over: 0,
      bucket: '6-10',
    });
    expect(buildPredictionPayload({ innings: 2, displayOver: 7, bucket: '11+' })).toEqual({
      innings: 2,
      over: 6,
      bucket: '11+',
    });
  });

  it('locks started/past overs including wide on ball 0.0 and picks next unlocked over', () => {
    const freshScoreboard = {
      cycleId: 1,
      innings: 1,
      oversLimit: 20,
      phase: 'LIVE',
      score: { legalBalls: 0 },
    };
    expect(isOverLocked(freshScoreboard, 1, 0, [])).toBe(false);
    expect(getNextUnlockedOver(freshScoreboard, [])).toEqual({
      innings: 1,
      overNumber: 0,
      displayOver: 1,
      locked: false,
    });

    // Wide at 0.0 locks over 0 even though legalBalls is still 0
    const wideBalls = [{ cycleId: 1, innings: 1, overNumber: 0, extraType: 'WD' }];
    expect(isOverLocked(freshScoreboard, 1, 0, wideBalls)).toBe(true);
    expect(isOverLocked(freshScoreboard, 1, 1, wideBalls)).toBe(false);
    expect(getNextUnlockedOver(freshScoreboard, wideBalls)).toEqual({
      innings: 1,
      overNumber: 1,
      displayOver: 2,
      locked: false,
    });

    // Mid-over 2 (legalBalls = 8 -> over 1 started, over 0 finished)
    const midScoreboard = { ...freshScoreboard, score: { legalBalls: 8 } };
    expect(isOverLocked(midScoreboard, 1, 0, [])).toBe(true);
    expect(isOverLocked(midScoreboard, 1, 1, [])).toBe(true);
    expect(isOverLocked(midScoreboard, 1, 2, [])).toBe(false);
    expect(getNextUnlockedOver(midScoreboard, [])).toEqual({
      innings: 1,
      overNumber: 2,
      displayOver: 3,
      locked: false,
    });
  });
});

describe('Offline PWA snapshot storage', () => {
  it('saves and reloads match state, caps balls to latest 60, and persists lastSeq', () => {
    const mem = createMemoryStorage();
    const seventyBalls = Array.from({ length: 70 }, (_, i) => ({
      seq: i + 1,
      runsTotal: 1,
    }));

    const ok = saveOfflineSnapshot(
      'demo',
      {
        savedAt: '2026-12-24T08:00:00.000Z',
        match: { id: 'demo', shortTitle: 'MUM vs CHE' },
        scoreboard: { score: { runs: 70, wickets: 2, overs: '11.4' } },
        lastSeq: 70,
        balls: seventyBalls,
        leaderboard: [{ userId: 'u1', name: 'Fan A', points: 10 }],
        summaries: [{ innings: 1, cycleId: 1, highlights: ['H1', 'H2', 'H3'] }],
      },
      mem
    );

    expect(ok).toBe(true);
    const loaded = loadOfflineSnapshot('demo', mem);
    expect(loaded.matchId).toBe('demo');
    expect(loaded.lastSeq).toBe(70);
    expect(loaded.balls.length).toBe(60);
    expect(loaded.balls[0].seq).toBe(11);
    expect(loaded.balls[59].seq).toBe(70);
    expect(loaded.leaderboard[0].points).toBe(10);
    expect(loaded.summaries[0].highlights.length).toBe(3);
  });
});

describe('Live 2nd-innings chase banner', () => {
  it('shows dynamic chase equation instead of stale innings break message once chasing begins', () => {
    const base = {
      innings: 2,
      oversLimit: 20,
      target: 151,
      battingTeam: { name: 'Chennai Royals', code: 'CHE' },
      bowlingTeam: { name: 'Mumbai Strikers', code: 'MUM' },
      result: 'Innings break — Chennai Royals need 151 runs in 20 overs.',
    };

    // Before ball 1 of innings 2: keep innings break banner
    expect(
      getChaseStatusBanner({ ...base, phase: 'INNINGS_BREAK', score: { runs: 0, wickets: 0, legalBalls: 0 } })
    ).toEqual({
      kind: 'break',
      text: 'Innings break — Chennai Royals need 151 runs in 20 overs.',
    });

    // Mid-chase: replace stale break text with live chase equation
    expect(
      getChaseStatusBanner({ ...base, phase: 'LIVE', score: { runs: 150, wickets: 4, legalBalls: 119 } })
    ).toEqual({
      kind: 'chase',
      text: 'Chennai Royals need 1 run off 1 ball',
    });

    // Normal plural chase equation
    expect(
      getChaseStatusBanner({ ...base, phase: 'LIVE', score: { runs: 61, wickets: 2, legalBalls: 42 } })
    ).toEqual({
      kind: 'chase',
      text: 'Chennai Royals need 90 runs off 78 balls',
    });

    // Target reached / completed shows result
    expect(
      getChaseStatusBanner({
        ...base,
        phase: 'COMPLETED',
        result: 'Chennai Royals won by 6 wickets.',
        score: { runs: 152, wickets: 4, legalBalls: 114 },
      })
    ).toEqual({
      kind: 'result',
      text: 'Chennai Royals won by 6 wickets.',
    });
  });
});
