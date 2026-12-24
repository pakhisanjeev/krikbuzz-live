const AUTH_KEY = 'krikbuzz.auth.v1';
const LAST_SEQ_PREFIX = 'krikbuzz.lastSeq.v1.';
const SNAPSHOT_PREFIX = 'krikbuzz.snapshot.v1.';
const MAX_CACHED_BALLS = 60;

function resolveStorage(explicit) {
  if (explicit) return explicit;
  try {
    return typeof window !== 'undefined' && window.localStorage ? window.localStorage : null;
  } catch {
    return null;
  }
}

export function loadAuth(storage) {
  const s = resolveStorage(storage);
  if (!s) return null;
  try {
    const raw = s.getItem(AUTH_KEY);
    if (!raw) return null;
    const parsed = JSON.parse(raw);
    if (parsed && typeof parsed.token === 'string' && parsed.user?.id) {
      return parsed;
    }
    return null;
  } catch {
    return null;
  }
}

export function saveAuth(auth, storage) {
  const s = resolveStorage(storage);
  if (!s) return;
  try {
    s.setItem(AUTH_KEY, JSON.stringify(auth));
  } catch {
    // Ignore storage quota errors
  }
}

export function clearAuth(storage) {
  const s = resolveStorage(storage);
  if (!s) return;
  try {
    s.removeItem(AUTH_KEY);
  } catch {
    // Ignore storage errors
  }
}

export function loadLastSeq(matchId, storage) {
  const s = resolveStorage(storage);
  if (!s || !matchId) return 0;
  try {
    const raw = s.getItem(LAST_SEQ_PREFIX + matchId);
    const parsed = Number.parseInt(raw, 10);
    return Number.isFinite(parsed) && parsed >= 0 ? parsed : 0;
  } catch {
    return 0;
  }
}

export function saveLastSeq(matchId, seq, storage) {
  const s = resolveStorage(storage);
  if (!s || !matchId) return;
  const safeSeq = Math.max(0, Number.parseInt(seq, 10) || 0);
  try {
    s.setItem(LAST_SEQ_PREFIX + matchId, String(safeSeq));
  } catch {
    // Ignore storage errors
  }
}

export function saveOfflineSnapshot(matchId, snapshot, storage) {
  const s = resolveStorage(storage);
  if (!s || !matchId || !snapshot) return false;
  try {
    const trimmedBalls = Array.isArray(snapshot.balls)
      ? snapshot.balls.slice(-MAX_CACHED_BALLS)
      : [];
    const payload = {
      matchId,
      savedAt: snapshot.savedAt || new Date().toISOString(),
      match: snapshot.match || null,
      scoreboard: snapshot.scoreboard || null,
      lastSeq: Number.isFinite(snapshot.lastSeq) ? snapshot.lastSeq : 0,
      balls: trimmedBalls,
      leaderboard: Array.isArray(snapshot.leaderboard) ? snapshot.leaderboard : [],
      summaries: Array.isArray(snapshot.summaries) ? snapshot.summaries : [],
    };
    s.setItem(SNAPSHOT_PREFIX + matchId, JSON.stringify(payload));
    if (payload.lastSeq > 0) {
      saveLastSeq(matchId, payload.lastSeq, s);
    }
    return true;
  } catch {
    return false;
  }
}

export function loadOfflineSnapshot(matchId, storage) {
  const s = resolveStorage(storage);
  if (!s || !matchId) return null;
  try {
    const raw = s.getItem(SNAPSHOT_PREFIX + matchId);
    if (!raw) return null;
    const parsed = JSON.parse(raw);
    if (!parsed || typeof parsed !== 'object') return null;
    return {
      matchId: parsed.matchId || matchId,
      savedAt: parsed.savedAt || null,
      match: parsed.match || null,
      scoreboard: parsed.scoreboard || null,
      lastSeq: Number.isFinite(parsed.lastSeq) ? parsed.lastSeq : 0,
      balls: Array.isArray(parsed.balls) ? parsed.balls : [],
      leaderboard: Array.isArray(parsed.leaderboard) ? parsed.leaderboard : [],
      summaries: Array.isArray(parsed.summaries) ? parsed.summaries : [],
    };
  } catch {
    return null;
  }
}
