export const MAX_FEED_BALLS = 60;
export const PREDICTION_BUCKETS = [
  { id: '0-5', label: '0–5', hint: 'Quiet over' },
  { id: '6-10', label: '6–10', hint: 'Balanced' },
  { id: '11+', label: '11+', hint: 'Big over' },
];

/**
 * Merges incoming balls into an existing list, deduplicating by seq and keeping strict seq ASC order.
 */
export function mergeBalls(existing = [], incoming = [], maxCount = MAX_FEED_BALLS) {
  const bySeq = new Map();
  for (const ball of existing) {
    if (ball && Number.isFinite(ball.seq)) {
      bySeq.set(ball.seq, ball);
    }
  }
  for (const ball of incoming) {
    if (ball && Number.isFinite(ball.seq)) {
      const prev = bySeq.get(ball.seq);
      if (prev && prev.aiPatched && !ball.aiPatched) {
        // Preserve already-received async AI commentary when replaying older DB rows
        bySeq.set(ball.seq, { ...ball, commentary: prev.commentary, aiPatched: true });
      } else {
        bySeq.set(ball.seq, ball);
      }
    }
  }
  const sorted = Array.from(bySeq.values()).sort((a, b) => a.seq - b.seq);
  return maxCount > 0 && sorted.length > maxCount ? sorted.slice(-maxCount) : sorted;
}

export function mergeBall(existing = [], ball, maxCount = MAX_FEED_BALLS) {
  return mergeBalls(existing, [ball], maxCount);
}

/**
 * Immutably patches async AI commentary onto the exact ball matching seq.
 */
export function patchBallCommentary(balls = [], seq, commentary) {
  let changed = false;
  const next = balls.map((ball) => {
    if (ball.seq === seq) {
      changed = true;
      return {
        ...ball,
        commentary,
        aiPatched: true,
      };
    }
    return ball;
  });
  return changed ? next : balls;
}

export function mergeChatMessage(existing = [], incoming, maxCount = 100) {
  if (!incoming || incoming.id == null) return existing;
  const byId = new Map();
  for (const msg of existing) {
    if (msg && msg.id != null) byId.set(msg.id, msg);
  }
  byId.set(incoming.id, incoming);
  const sorted = Array.from(byId.values()).sort((a, b) => Number(a.id) - Number(b.id));
  return sorted.length > maxCount ? sorted.slice(-maxCount) : sorted;
}

export function mergeSummary(existing = [], incoming) {
  if (!incoming) return existing;
  const keyOf = (s) => `${s.cycleId}:${s.innings}`;
  const byKey = new Map();
  for (const item of existing) {
    byKey.set(keyOf(item), item);
  }
  byKey.set(keyOf(incoming), incoming);
  return Array.from(byKey.values()).sort((a, b) => {
    if (b.cycleId !== a.cycleId) return b.cycleId - a.cycleId;
    return a.innings - b.innings;
  });
}

/**
 * Converts a 0-indexed backend over number to a human-friendly 1-indexed label.
 */
export function formatOverLabel(overZeroIndexed) {
  return `Over ${Number(overZeroIndexed) + 1}`;
}

/**
 * Builds the exact backend POST /api/matches/{id}/predictions request payload,
 * converting the UI's human-friendly 1-indexed displayOver to the backend's 0-indexed over.
 */
export function buildPredictionPayload({ innings, displayOver, bucket }) {
  const overZeroIndexed = Number(displayOver) - 1;
  return {
    innings: Number(innings),
    over: overZeroIndexed,
    bucket,
  };
}

/**
 * Mirrors backend PredictionService locking rules strictly (0-indexed overNumber).
 */
export function isOverLocked(scoreboard, innings, overZeroIndexed, balls = []) {
  if (!scoreboard) return false;
  const phase = scoreboard.phase || 'LIVE';
  const currentInnings = Number(scoreboard.innings ?? 1);
  const cycleId = Number(scoreboard.cycleId ?? 1);
  const legalBalls = Number(scoreboard.score?.legalBalls ?? 0);
  const currentOverIdx = Math.floor(legalBalls / 6);

  if (phase === 'COMPLETED') return true;
  if (innings < currentInnings) return true;
  if (innings === currentInnings) {
    if (phase === 'INNINGS_BREAK') return true;
    if (overZeroIndexed < currentOverIdx) return true;
    if (overZeroIndexed === currentOverIdx && legalBalls % 6 > 0) return true;
  }

  // Catch illegal deliveries (wide / no-ball) bowled as ball 0.0 of an over
  return balls.some(
    (b) =>
      Number(b.cycleId) === cycleId &&
      Number(b.innings) === Number(innings) &&
      Number(b.overNumber) === Number(overZeroIndexed)
  );
}

/**
 * Computes the default next upcoming unlocked over (returns 0-indexed overNumber + 1-indexed displayOver).
 */
export function getNextUnlockedOver(scoreboard, balls = []) {
  const oversLimit = Number(scoreboard?.oversLimit ?? 20);
  const phase = scoreboard?.phase || 'LIVE';
  const currentInnings = Number(scoreboard?.innings ?? 1);

  if (phase === 'INNINGS_BREAK') {
    return {
      innings: 2,
      overNumber: 0,
      displayOver: 1,
      locked: false,
    };
  }

  if (phase === 'COMPLETED') {
    return {
      innings: currentInnings,
      overNumber: Math.max(0, oversLimit - 1),
      displayOver: oversLimit,
      locked: true,
    };
  }

  // Check current innings first
  for (let over = 0; over < oversLimit; over += 1) {
    if (!isOverLocked(scoreboard, currentInnings, over, balls)) {
      return {
        innings: currentInnings,
        overNumber: over,
        displayOver: over + 1,
        locked: false,
      };
    }
  }

  // If current innings has no open overs left and we are in innings 1, default to innings 2 over 1
  if (currentInnings === 1) {
    return {
      innings: 2,
      overNumber: 0,
      displayOver: 1,
      locked: false,
    };
  }

  return {
    innings: currentInnings,
    overNumber: Math.max(0, oversLimit - 1),
    displayOver: oversLimit,
    locked: true,
  };
}

export function formatBallToken(ball) {
  if (!ball) return '';
  if (ball.isWicket) return 'W';
  if (ball.extraType === 'WD') return ball.runsExtra > 1 ? `${ball.runsExtra}WD` : 'WD';
  if (ball.extraType === 'NB') return ball.runsBat > 0 ? `NB+${ball.runsBat}` : 'NB';
  if (ball.extraType === 'BYE') return `${ball.runsExtra}B`;
  if (ball.extraType === 'LB') return `${ball.runsExtra}LB`;
  return String(ball.runsBat ?? ball.runsTotal ?? 0);
}

export function getBallPillClasses(token) {
  const t = String(token || '').toUpperCase();
  if (t === 'W') {
    return 'bg-rose-500/20 text-rose-300 border-rose-500/50 ring-1 ring-rose-500/30';
  }
  if (t === '6' || t.endsWith('+6')) {
    return 'bg-emerald-500/25 text-emerald-200 border-emerald-400/60 ring-1 ring-emerald-400/30';
  }
  if (t === '4' || t.endsWith('+4')) {
    return 'bg-sky-500/20 text-sky-200 border-sky-400/50';
  }
  if (t.includes('WD') || t.includes('NB')) {
    return 'bg-amber-500/20 text-amber-200 border-amber-400/50';
  }
  if (t.includes('B')) {
    return 'bg-indigo-500/20 text-indigo-200 border-indigo-400/40';
  }
  if (t === '0') {
    return 'bg-slate-800/90 text-slate-400 border-slate-700';
  }
  return 'bg-slate-800 text-slate-100 border-slate-600/80';
}

export function formatTimeShort(isoString) {
  if (!isoString) return '';
  try {
    return new Date(isoString).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' });
  } catch {
    return '';
  }
}

export function computeOverLabelFromBall(ball) {
  if (!ball) return '0.0';
  if (ball.isLegal) {
    return `${ball.overNumber}.${ball.ballInOver}`;
  }
  return `${ball.overDisplay || '0.0'}*`;
}

/**
 * Computes the dynamic scoreboard status banner, fixing stale "Innings break" text
 * once Innings 2 balls begin being bowled.
 */
export function getChaseStatusBanner(scoreboard) {
  if (!scoreboard) return null;

  const innings = Number(scoreboard.innings ?? 1);
  const phase = scoreboard.phase || 'LIVE';
  const target = scoreboard.target != null ? Number(scoreboard.target) : null;
  const oversLimit = Number(scoreboard.oversLimit ?? 20);
  const maxBalls = oversLimit * 6;
  const runs = Number(scoreboard.score?.runs ?? 0);
  const wickets = Number(scoreboard.score?.wickets ?? 0);
  const legalBalls = Number(scoreboard.score?.legalBalls ?? 0);
  const battingName = scoreboard.battingTeam?.name || scoreboard.battingTeam?.code || 'Batting side';
  const bowlingName = scoreboard.bowlingTeam?.name || scoreboard.bowlingTeam?.code || 'Bowling side';
  const rawResult = typeof scoreboard.result === 'string' ? scoreboard.result.trim() : '';
  const isBreakResult = /^innings break/i.test(rawResult);

  if (innings === 2 && target != null) {
    const chaseEnded =
      phase === 'COMPLETED' || runs >= target || wickets >= 10 || legalBalls >= maxBalls;

    if (chaseEnded) {
      if (rawResult && !isBreakResult) {
        return { kind: 'result', text: rawResult };
      }
      if (runs >= target) {
        const wLeft = Math.max(0, 10 - wickets);
        return {
          kind: 'result',
          text: `${battingName} won by ${wLeft} ${wLeft === 1 ? 'wicket' : 'wickets'}.`,
        };
      }
      const targetScore = target - 1;
      if (runs === targetScore) {
        return { kind: 'result', text: 'Match tied.' };
      }
      const margin = Math.max(0, targetScore - runs);
      return {
        kind: 'result',
        text: `${bowlingName} won by ${margin} ${margin === 1 ? 'run' : 'runs'}.`,
      };
    }

    if (legalBalls === 0 && runs === 0) {
      return {
        kind: 'break',
        text: rawResult || `Innings break — ${battingName} need ${target} ${target === 1 ? 'run' : 'runs'} in ${oversLimit} overs.`,
      };
    }

    const runsNeeded = Math.max(0, target - runs);
    const ballsRemaining = Math.max(0, maxBalls - legalBalls);
    return {
      kind: 'chase',
      text: `${battingName} need ${runsNeeded} ${runsNeeded === 1 ? 'run' : 'runs'} off ${ballsRemaining} ${ballsRemaining === 1 ? 'ball' : 'balls'}`,
    };
  }

  if (phase === 'INNINGS_BREAK' && rawResult) {
    return { kind: 'break', text: rawResult };
  }

  if (rawResult && !isBreakResult) {
    return { kind: 'result', text: rawResult };
  }

  return null;
}
