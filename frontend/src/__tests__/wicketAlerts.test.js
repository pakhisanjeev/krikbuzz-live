import { describe, expect, it } from 'vitest';
import {
  WICKET_ALERTS_KEY,
  buildWicketNotification,
  loadWicketAlertsPref,
  saveWicketAlertsPref,
  shouldNotifyWicket,
} from '../lib/wicketAlerts.js';

function createMemoryStorage() {
  const store = new Map();
  return {
    getItem: (k) => (store.has(k) ? store.get(k) : null),
    setItem: (k, v) => store.set(k, String(v)),
    removeItem: (k) => store.delete(k),
  };
}

describe('Wicket push notifications helper & deduplication', () => {
  it('persists opt-in preference using krikbuzz_wicket_alerts key', () => {
    const mem = createMemoryStorage();
    expect(loadWicketAlertsPref(mem)).toBe(false);

    saveWicketAlertsPref(true, mem);
    expect(mem.getItem(WICKET_ALERTS_KEY)).toBe('true');
    expect(loadWicketAlertsPref(mem)).toBe(true);

    saveWicketAlertsPref(false, mem);
    expect(loadWicketAlertsPref(mem)).toBe(false);
  });

  it('triggers notifications strictly for fresh, hydrated, live, deduplicated wicket balls', () => {
    const now = Date.parse('2026-12-27T05:10:00.000Z');
    const liveWicket = {
      seq: 25,
      matchId: 'demo',
      isWicket: true,
      wicketType: 'bowled',
      batterOut: 'R. Sharma',
      bowler: 'D. Chahar',
      overDisplay: '4.1',
      createdAt: '2026-12-27T05:09:58.000Z',
    };

    const baseCtx = {
      enabled: true,
      permission: 'granted',
      hydrated: true,
      ball: liveWicket,
      lastNotifiedSeq: 20,
      baselineSeq: 24,
      nowMs: now,
    };

    // Valid fresh live wicket
    expect(shouldNotifyWicket(baseCtx)).toBe(true);

    // Disabled or missing permission
    expect(shouldNotifyWicket({ ...baseCtx, enabled: false })).toBe(false);
    expect(shouldNotifyWicket({ ...baseCtx, permission: 'denied' })).toBe(false);
    expect(shouldNotifyWicket({ ...baseCtx, permission: 'default' })).toBe(false);

    // Before initial hydration completes (never spam historical sync)
    expect(shouldNotifyWicket({ ...baseCtx, hydrated: false })).toBe(false);

    // Non-wicket ball
    expect(shouldNotifyWicket({ ...baseCtx, ball: { ...liveWicket, isWicket: false } })).toBe(false);

    // Duplicate seq or historical/baseline seq
    expect(shouldNotifyWicket({ ...baseCtx, lastNotifiedSeq: 25 })).toBe(false);
    expect(shouldNotifyWicket({ ...baseCtx, baselineSeq: 25 })).toBe(false);

    // Stale replayed ball (older than 15s) after reconnect gap
    expect(
      shouldNotifyWicket({
        ...baseCtx,
        ball: { ...liveWicket, createdAt: '2026-12-27T05:09:30.000Z' },
      })
    ).toBe(false);
  });

  it('builds notification title, concise body, and dedup tag from BallRecord & scoreboard', () => {
    const ball = {
      seq: 42,
      matchId: 'demo',
      isWicket: true,
      wicketType: 'caught',
      batterOut: 'S. Yadav',
      batter: 'S. Yadav',
      bowler: 'M. Pathirana',
      overDisplay: '7.4',
      commentary: 'WICKET! Skies it straight to long-on and departs.',
    };
    const scoreboard = {
      battingTeam: { code: 'MUM', name: 'Mumbai Strikers' },
      score: { runs: 68, wickets: 3, overs: '7.4' },
    };

    const payload = buildWicketNotification(ball, scoreboard);
    expect(payload.title).toBe('WICKET! MUM 68/3 (7.4)');
    expect(payload.options.tag).toBe('krikbuzz-wicket-42');
    expect(payload.options.renotify).toBe(false);
    expect(payload.options.body).toContain('S. Yadav');
    expect(payload.options.body).toContain('M. Pathirana');
    expect(payload.options.body).toContain('caught');

    expect(buildWicketNotification({ ...ball, isWicket: false }, scoreboard)).toBeNull();
  });
});
