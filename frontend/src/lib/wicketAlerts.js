export const WICKET_ALERTS_KEY = 'krikbuzz_wicket_alerts';
export const DEFAULT_LIVE_BALL_MAX_AGE_MS = 15_000;

function resolveStorage(explicit) {
  if (explicit) return explicit;
  try {
    return typeof window !== 'undefined' && window.localStorage ? window.localStorage : null;
  } catch {
    return null;
  }
}

export function loadWicketAlertsPref(storage) {
  const s = resolveStorage(storage);
  if (!s) return false;
  try {
    return s.getItem(WICKET_ALERTS_KEY) === 'true';
  } catch {
    return false;
  }
}

export function saveWicketAlertsPref(enabled, storage) {
  const s = resolveStorage(storage);
  if (!s) return;
  try {
    s.setItem(WICKET_ALERTS_KEY, enabled ? 'true' : 'false');
  } catch {
    // Ignore storage quota errors
  }
}

export function getNotificationPermission() {
  if (typeof window === 'undefined' || !('Notification' in window)) {
    return 'unsupported';
  }
  return window.Notification.permission || 'default';
}

export function isWicketAlertActive(enabled, permission) {
  return Boolean(enabled) && permission === 'granted';
}

/**
 * Guards wicket notifications so they ONLY fire for fresh, live, deduplicated wicket deliveries
 * after initial REST/WS sync completes (never for historical balls or reconnect replay bursts).
 */
export function shouldNotifyWicket({
  enabled,
  permission,
  hydrated,
  ball,
  lastNotifiedSeq = 0,
  baselineSeq = 0,
  nowMs = Date.now(),
  maxAgeMs = DEFAULT_LIVE_BALL_MAX_AGE_MS,
}) {
  if (!isWicketAlertActive(enabled, permission)) return false;
  if (!hydrated) return false;
  if (!ball || ball.isWicket !== true) return false;
  if (!Number.isInteger(ball.seq)) return false;
  if (ball.seq <= lastNotifiedSeq) return false;
  if (ball.seq <= baselineSeq) return false;

  if (ball.createdAt) {
    const createdMs = Date.parse(ball.createdAt);
    if (Number.isFinite(createdMs) && nowMs - createdMs > maxAgeMs) {
      return false;
    }
  }

  return true;
}

/**
 * Builds the exact push notification & in-app toast payload from existing BallRecord + scoreboard fields.
 */
export function buildWicketNotification(ball, scoreboard) {
  if (!ball || ball.isWicket !== true || !Number.isInteger(ball.seq)) {
    return null;
  }

  const board = scoreboard || ball.scoreboard || {};
  const teamCode = board.battingTeam?.code || board.battingTeam?.name || 'TEAM';
  const runs = board.score?.runs ?? 0;
  const wickets = board.score?.wickets ?? 0;
  const overs = board.score?.overs || ball.overDisplay || '0.0';

  const title = `WICKET! ${teamCode} ${runs}/${wickets} (${overs})`;

  const dismissed = ball.batterOut || ball.batter || 'Batter';
  const wicketType = ball.wicketType ? `(${ball.wicketType})` : 'out';
  const bowlerPart = ball.bowler ? `b ${ball.bowler}` : '';
  const lead = [dismissed, wicketType, bowlerPart].filter(Boolean).join(' ');
  const commentarySnippet = typeof ball.commentary === 'string' ? ball.commentary.trim() : '';

  let body = commentarySnippet ? `${lead} — ${commentarySnippet}` : lead;
  if (body.length > 140) {
    body = `${body.slice(0, 137)}...`;
  }

  return {
    seq: ball.seq,
    matchId: ball.matchId || null,
    title,
    options: {
      body,
      tag: `krikbuzz-wicket-${ball.seq}`,
      renotify: false,
      icon: '/icon.svg',
      badge: '/icon.svg',
      data: {
        url: '/',
        matchId: ball.matchId || 'demo',
        seq: ball.seq,
      },
    },
  };
}

/**
 * Dispatches a browser/PWA notification preferring ServiceWorkerRegistration.showNotification
 * and falling back cleanly to window.Notification when SW is unavailable.
 */
export async function dispatchWicketNotification(notification) {
  if (!notification || typeof window === 'undefined' || !('Notification' in window)) {
    return false;
  }
  if (window.Notification.permission !== 'granted') {
    return false;
  }

  if ('serviceWorker' in navigator && navigator.serviceWorker?.ready) {
    try {
      const registration = await navigator.serviceWorker.ready;
      if (registration && typeof registration.showNotification === 'function') {
        await registration.showNotification(notification.title, notification.options);
        return true;
      }
    } catch {
      // Fall through to standard Notification constructor
    }
  }

  try {
    new window.Notification(notification.title, notification.options);
    return true;
  } catch {
    return false;
  }
}
