/**
 * Pure T20 cricket scoring engine.
 * All functions are side-effect free and operate on plain JSON-serializable state objects.
 */

export function formatOvers(legalBalls) {
  const safeBalls = Math.max(0, Number.isFinite(legalBalls) ? Math.floor(legalBalls) : 0);
  const completedOvers = Math.floor(safeBalls / 6);
  const ballsInOver = safeBalls % 6;
  return `${completedOvers}.${ballsInOver}`;
}

export function calculateRunRate(runs, legalBalls) {
  if (!Number.isFinite(legalBalls) || legalBalls <= 0) return 0;
  return Number((runs / (legalBalls / 6)).toFixed(2));
}

export function calculateRequiredRunRate(target, runs, legalBalls, oversLimit) {
  if (target == null) return null;
  const runsNeeded = target - runs;
  if (runsNeeded <= 0) return 0;
  const remainingBalls = oversLimit * 6 - legalBalls;
  if (remainingBalls <= 0) return null;
  return Number((runsNeeded / (remainingBalls / 6)).toFixed(2));
}

export function calculateStrikeRate(runs, ballsFaced) {
  if (!Number.isFinite(ballsFaced) || ballsFaced <= 0) return 0;
  return Number(((runs / ballsFaced) * 100).toFixed(2));
}

export function calculateEconomy(runsConceded, legalBallsBowled) {
  if (!Number.isFinite(legalBallsBowled) || legalBallsBowled <= 0) return 0;
  return Number((runsConceded / (legalBallsBowled / 6)).toFixed(2));
}

function cloneState(state) {
  return JSON.parse(JSON.stringify(state));
}

function createBatterEntry(player) {
  return {
    name: player.name,
    role: player.role,
    runs: 0,
    balls: 0,
    fours: 0,
    sixes: 0,
    isOut: false,
    dismissal: null,
  };
}

function createBowlerEntry(name) {
  return {
    name,
    legalBalls: 0,
    maidens: 0,
    runs: 0,
    wickets: 0,
    wides: 0,
    noBalls: 0,
  };
}

function createInningsState(battingTeam, bowlingTeam, number) {
  return {
    number,
    battingTeamCode: battingTeam.code,
    battingTeamName: battingTeam.name,
    bowlingTeamCode: bowlingTeam.code,
    bowlingTeamName: bowlingTeam.name,
    runs: 0,
    wickets: 0,
    legalBalls: 0,
    extras: {
      total: 0,
      wides: 0,
      noBalls: 0,
      byes: 0,
      legByes: 0,
    },
    battingCard: battingTeam.players.map(createBatterEntry),
    bowlingCard: bowlingTeam.bowlers.map(createBowlerEntry),
    strikerIdx: 0,
    nonStrikerIdx: 1,
    nextBatterIdx: 2,
    bowlerIdx: 0,
    lastBowlerIdx: -1,
    bowlerRunsThisOver: 0,
    currentOver: [],
    currentOverNumber: 0,
    fallOfWickets: [],
  };
}

export function createInitialMatchState({ teamA, teamB, oversLimit = 20, cycleId = 1 }) {
  return {
    cycleId,
    oversLimit,
    teams: {
      teamA: {
        code: teamA.code,
        name: teamA.name,
        shortName: teamA.shortName || teamA.name,
        color: teamA.color || '#1D4ED8',
        players: teamA.players,
        bowlers: teamA.bowlers,
      },
      teamB: {
        code: teamB.code,
        name: teamB.name,
        shortName: teamB.shortName || teamB.name,
        color: teamB.color || '#CA8A04',
        players: teamB.players,
        bowlers: teamB.bowlers,
      },
    },
    phase: 'LIVE', // 'LIVE' | 'INNINGS_BREAK' | 'COMPLETED'
    status: 'live',
    innings: 1,
    target: null,
    result: null,
    inningsHistory: [],
    recentBalls: [],
    current: createInningsState(teamA, teamB, 1),
  };
}

function summarizeInnings(inningsState) {
  return {
    innings: inningsState.number,
    battingTeamCode: inningsState.battingTeamCode,
    battingTeamName: inningsState.battingTeamName,
    bowlingTeamCode: inningsState.bowlingTeamCode,
    bowlingTeamName: inningsState.bowlingTeamName,
    runs: inningsState.runs,
    wickets: inningsState.wickets,
    legalBalls: inningsState.legalBalls,
    overs: formatOvers(inningsState.legalBalls),
    runRate: calculateRunRate(inningsState.runs, inningsState.legalBalls),
    extras: { ...inningsState.extras },
  };
}

function swapStrike(inn) {
  const tmp = inn.strikerIdx;
  inn.strikerIdx = inn.nonStrikerIdx;
  inn.nonStrikerIdx = tmp;
}

function selectNextBowlerIdx(inn) {
  const count = inn.bowlingCard.length;
  if (count <= 1) return 0;
  let candidate = (inn.bowlerIdx + 1) % count;
  if (candidate === inn.lastBowlerIdx) {
    candidate = (candidate + 1) % count;
  }
  return candidate;
}

function buildCommentary({ outcome, batter, bowler, runsBat, runsExtra, wicketType }) {
  switch (outcome.kind) {
    case 'WD':
      return runsExtra > 1
        ? `Wide down leg from ${bowler}, batters scamper extra runs (${runsExtra} wides).`
        : `Wide ball from ${bowler}, drifting outside the tramline.`;
    case 'NB':
      if (runsBat === 6) return `NO BALL AND SIX! ${batter} launches ${bowler} into the stands! Free hit coming up.`;
      if (runsBat === 4) return `NO BALL AND FOUR! ${batter} cashes in on the overstep from ${bowler}.`;
      if (runsBat > 0) return `No ball by ${bowler}! ${batter} picks up ${runsBat} off the bat.`;
      return `No ball! ${bowler} oversteps — extra run awarded.`;
    case 'BYE':
      return `${runsExtra} bye${runsExtra > 1 ? 's' : ''}! Beats ${batter} and the keeper.`;
    case 'LB':
      return `${runsExtra} leg bye${runsExtra > 1 ? 's' : ''}, deflected off the pad of ${batter}.`;
    case 'WICKET':
      if (wicketType === 'bowled') return `WICKET! ${bowler} shatters the stumps! ${batter} departs.`;
      if (wicketType === 'lbw') return `WICKET! Plumb LBW! ${bowler} traps ${batter} right in front.`;
      if (wicketType === 'stumped') return `WICKET! Quick glovework — ${batter} stumped off ${bowler}!`;
      if (wicketType === 'run out') return `WICKET! Direct hit! ${batter} is run out after a mix-up.`;
      return `WICKET! ${batter} skies it and is caught off ${bowler}!`;
    case 'RUN':
    default:
      if (runsBat === 6) return `SIX! Towering hit by ${batter} off ${bowler} — sails clean over long-on!`;
      if (runsBat === 4) return `FOUR! Crisp timing from ${batter}, racing to the boundary off ${bowler}.`;
      if (runsBat === 3) return `Three runs! Great running between the wickets by ${batter}.`;
      if (runsBat === 2) return `Two runs pushed into the deep gap by ${batter}.`;
      if (runsBat === 1) return `Single nudged into the gap by ${batter} off ${bowler}.`;
      return `Dot ball. Tight line from ${bowler} to ${batter}.`;
  }
}

function makeBallToken(outcome, runsBat, runsExtra) {
  switch (outcome.kind) {
    case 'WD':
      return runsExtra > 1 ? `${runsExtra}WD` : 'WD';
    case 'NB':
      return runsBat > 0 ? `NB+${runsBat}` : 'NB';
    case 'BYE':
      return `${runsExtra}B`;
    case 'LB':
      return `${runsExtra}LB`;
    case 'WICKET':
      return 'W';
    default:
      return String(runsBat);
  }
}

function makeEventTag(outcome, runsBat) {
  switch (outcome.kind) {
    case 'WD':
      return 'WIDE';
    case 'NB':
      return 'NO_BALL';
    case 'BYE':
      return 'BYE';
    case 'LB':
      return 'LEG_BYE';
    case 'WICKET':
      return 'WICKET';
    default:
      if (runsBat === 6) return 'SIX';
      if (runsBat === 4) return 'FOUR';
      if (runsBat === 0) return 'DOT';
      return 'RUN';
  }
}

/**
 * Applies a single delivery to the match state and returns { nextState, ball }.
 * Automatically handles:
 *   - COMPLETED -> increments cycleId, resets innings/scoreboard, delivers ball 1 of new cycle
 *   - INNINGS_BREAK -> starts innings 2 and delivers ball 1 of innings 2
 */
export function applyDelivery(inputState, outcome = { kind: 'RUN', runs: 0 }) {
  let state;
  if (inputState.phase === 'COMPLETED') {
    state = createInitialMatchState({
      teamA: inputState.teams.teamA,
      teamB: inputState.teams.teamB,
      oversLimit: inputState.oversLimit,
      cycleId: inputState.cycleId + 1,
    });
  } else if (inputState.phase === 'INNINGS_BREAK') {
    state = cloneState(inputState);
    state.phase = 'LIVE';
    state.innings = 2;
    state.current = createInningsState(state.teams.teamB, state.teams.teamA, 2);
  } else {
    state = cloneState(inputState);
  }

  const inn = state.current;
  // Reset currentOver display array at the start of a new over
  const overIndexBefore = Math.floor(inn.legalBalls / 6);
  if (inn.legalBalls % 6 === 0 && inn.currentOverNumber !== overIndexBefore) {
    inn.currentOver = [];
    inn.currentOverNumber = overIndexBefore;
  }

  const striker = inn.battingCard[inn.strikerIdx];
  const nonStriker = inn.battingCard[inn.nonStrikerIdx];
  const bowler = inn.bowlingCard[inn.bowlerIdx];

  const batterName = striker.name;
  const nonStrikerName = nonStriker.name;
  const bowlerName = bowler.name;

  let isLegal = true;
  let runsBat = 0;
  let runsExtra = 0;
  let extraType = null;
  let isWicket = false;
  let wicketType = null;
  let batterOut = null;
  let shouldRotateStrike = false;

  switch (outcome.kind) {
    case 'WD': {
      isLegal = false;
      extraType = 'WD';
      runsExtra = Math.max(1, Number(outcome.runsExtra ?? 1));
      inn.runs += runsExtra;
      inn.extras.wides += runsExtra;
      inn.extras.total += runsExtra;
      bowler.runs += runsExtra;
      bowler.wides += runsExtra;
      inn.bowlerRunsThisOver += runsExtra;
      // If batters ran an odd number of extra runs on top of the wide (total wide runs even), rotate strike
      shouldRotateStrike = runsExtra % 2 === 0;
      break;
    }
    case 'NB': {
      isLegal = false;
      extraType = 'NB';
      runsExtra = 1;
      runsBat = Math.max(0, Number(outcome.runsBat ?? 0));
      const total = runsExtra + runsBat;
      inn.runs += total;
      inn.extras.noBalls += 1;
      inn.extras.total += 1;
      striker.runs += runsBat;
      striker.balls += 1; // MCC Law: ball faced counts on a no-ball
      if (runsBat === 4) striker.fours += 1;
      if (runsBat === 6) striker.sixes += 1;
      bowler.runs += total;
      bowler.noBalls += 1;
      inn.bowlerRunsThisOver += total;
      shouldRotateStrike = runsBat % 2 === 1;
      break;
    }
    case 'BYE': {
      isLegal = true;
      extraType = 'BYE';
      runsExtra = Math.max(1, Number(outcome.runsExtra ?? 1));
      inn.runs += runsExtra;
      inn.extras.byes += runsExtra;
      inn.extras.total += runsExtra;
      striker.balls += 1;
      inn.legalBalls += 1;
      bowler.legalBalls += 1;
      shouldRotateStrike = runsExtra % 2 === 1;
      break;
    }
    case 'LB': {
      isLegal = true;
      extraType = 'LB';
      runsExtra = Math.max(1, Number(outcome.runsExtra ?? 1));
      inn.runs += runsExtra;
      inn.extras.legByes += runsExtra;
      inn.extras.total += runsExtra;
      striker.balls += 1;
      inn.legalBalls += 1;
      bowler.legalBalls += 1;
      shouldRotateStrike = runsExtra % 2 === 1;
      break;
    }
    case 'WICKET': {
      isLegal = true;
      isWicket = true;
      wicketType = outcome.wicketType || 'caught';
      runsBat = Math.max(0, Number(outcome.runsBat ?? 0));
      inn.runs += runsBat;
      striker.runs += runsBat;
      striker.balls += 1;
      bowler.runs += runsBat;
      inn.bowlerRunsThisOver += runsBat;
      inn.legalBalls += 1;
      bowler.legalBalls += 1;
      inn.wickets += 1;

      if (wicketType !== 'run out') {
        bowler.wickets += 1;
      }

      const dismissedIdx =
        wicketType === 'run out' && outcome.runOutNonStriker ? inn.nonStrikerIdx : inn.strikerIdx;
      const dismissedPlayer = inn.battingCard[dismissedIdx];
      dismissedPlayer.isOut = true;
      dismissedPlayer.dismissal =
        wicketType === 'bowled'
          ? `b ${bowlerName}`
          : wicketType === 'lbw'
            ? `lbw b ${bowlerName}`
            : wicketType === 'stumped'
              ? `st wk b ${bowlerName}`
              : wicketType === 'run out'
                ? 'run out'
                : `c fielder b ${bowlerName}`;
      batterOut = dismissedPlayer.name;

      inn.fallOfWickets.push({
        wicketNumber: inn.wickets,
        score: inn.runs,
        overs: formatOvers(inn.legalBalls),
        batter: batterOut,
        bowler: bowlerName,
        wicketType,
      });

      if (inn.wickets < 10 && inn.nextBatterIdx < inn.battingCard.length) {
        if (dismissedIdx === inn.nonStrikerIdx) {
          inn.nonStrikerIdx = inn.nextBatterIdx;
        } else {
          inn.strikerIdx = inn.nextBatterIdx;
        }
        inn.nextBatterIdx += 1;
      }
      shouldRotateStrike = runsBat % 2 === 1;
      break;
    }
    case 'RUN':
    default: {
      isLegal = true;
      runsBat = Math.max(0, Number(outcome.runs ?? 0));
      inn.runs += runsBat;
      striker.runs += runsBat;
      striker.balls += 1;
      if (runsBat === 4) striker.fours += 1;
      if (runsBat === 6) striker.sixes += 1;
      bowler.runs += runsBat;
      inn.bowlerRunsThisOver += runsBat;
      inn.legalBalls += 1;
      bowler.legalBalls += 1;
      shouldRotateStrike = runsBat % 2 === 1;
      break;
    }
  }

  const runsTotal = runsBat + runsExtra;
  const overNumber = Math.floor((isLegal ? inn.legalBalls - 1 : inn.legalBalls) / 6);
  const ballInOver = isLegal ? ((inn.legalBalls - 1) % 6) + 1 : inn.legalBalls % 6;
  const overDisplay = formatOvers(inn.legalBalls);
  const token = makeBallToken(outcome, runsBat, runsExtra);
  const eventTag = makeEventTag(outcome, runsBat);

  inn.currentOver.push(token);
  state.recentBalls.push({
    cycleId: state.cycleId,
    innings: state.innings,
    overDisplay,
    token,
    eventTag,
    runsTotal,
    isWicket,
    isLegal,
  });
  if (state.recentBalls.length > 18) {
    state.recentBalls = state.recentBalls.slice(-18);
  }

  if (shouldRotateStrike && inn.wickets < 10) {
    swapStrike(inn);
  }

  // Check if innings / match has concluded
  const maxLegalBalls = state.oversLimit * 6;
  const targetReached = state.innings === 2 && state.target != null && inn.runs >= state.target;
  const allOut = inn.wickets >= 10;
  const oversCompleted = inn.legalBalls >= maxLegalBalls;
  const inningsEnded = targetReached || allOut || oversCompleted;

  // Handle end-of-over bowler rotation & maiden check (only on legal balls finishing an over)
  if (isLegal && inn.legalBalls > 0 && inn.legalBalls % 6 === 0) {
    if (inn.bowlerRunsThisOver === 0) {
      bowler.maidens += 1;
    }
    inn.bowlerRunsThisOver = 0;
    inn.lastBowlerIdx = inn.bowlerIdx;
    if (!inningsEnded) {
      swapStrike(inn);
      inn.bowlerIdx = selectNextBowlerIdx(inn);
    }
  }

  if (inningsEnded) {
    const summary = summarizeInnings(inn);
    state.inningsHistory = state.inningsHistory.filter((h) => h.innings !== state.innings);
    state.inningsHistory.push(summary);

    if (state.innings === 1) {
      state.target = inn.runs + 1;
      state.phase = 'INNINGS_BREAK';
      state.result = `Innings break — ${state.teams.teamB.name} need ${state.target} runs in ${state.oversLimit} overs.`;
    } else {
      state.phase = 'COMPLETED';
      const firstInn = state.inningsHistory.find((h) => h.innings === 1);
      if (targetReached) {
        const wicketsLeft = 10 - inn.wickets;
        state.result = `${inn.battingTeamName} won by ${wicketsLeft} wicket${wicketsLeft === 1 ? '' : 's'}.`;
      } else if (firstInn && inn.runs === firstInn.runs) {
        state.result = 'Match tied.';
      } else {
        const runMargin = (firstInn?.runs ?? 0) - inn.runs;
        state.result = `${inn.bowlingTeamName} won by ${runMargin} run${runMargin === 1 ? '' : 's'}.`;
      }
    }
  }

  const scoreboard = buildScoreboardSnapshot(state);
  const commentary = buildCommentary({
    outcome,
    batter: batterName,
    bowler: bowlerName,
    runsBat,
    runsExtra,
    wicketType,
  });

  const ball = {
    cycleId: state.cycleId,
    innings: state.innings,
    overNumber,
    ballInOver,
    overDisplay,
    isLegal,
    runsBat,
    runsExtra,
    runsTotal,
    extraType,
    isWicket,
    wicketType,
    batterOut,
    batter: batterName,
    nonStriker: nonStrikerName,
    bowler: bowlerName,
    token,
    eventTag,
    commentary,
    scoreboard,
  };

  return { nextState: state, ball };
}

export function buildScoreboardSnapshot(state) {
  const inn = state.current;
  const maxLegalBalls = state.oversLimit * 6;
  const ballsRemaining = Math.max(0, maxLegalBalls - inn.legalBalls);
  const requiredRuns = state.innings === 2 && state.target != null ? Math.max(0, state.target - inn.runs) : null;

  const strikerRaw = inn.battingCard[inn.strikerIdx] || null;
  const nonStrikerRaw = inn.battingCard[inn.nonStrikerIdx] || null;
  const bowlerRaw = inn.bowlingCard[inn.bowlerIdx] || null;

  const formatBatter = (b) =>
    b
      ? {
          name: b.name,
          role: b.role,
          runs: b.runs,
          balls: b.balls,
          fours: b.fours,
          sixes: b.sixes,
          strikeRate: calculateStrikeRate(b.runs, b.balls),
          isOut: b.isOut,
          dismissal: b.dismissal,
        }
      : null;

  const formatBowler = (bw) =>
    bw
      ? {
          name: bw.name,
          overs: formatOvers(bw.legalBalls),
          legalBalls: bw.legalBalls,
          maidens: bw.maidens,
          runs: bw.runs,
          wickets: bw.wickets,
          economy: calculateEconomy(bw.runs, bw.legalBalls),
          wides: bw.wides,
          noBalls: bw.noBalls,
        }
      : null;

  return {
    cycleId: state.cycleId,
    innings: state.innings,
    oversLimit: state.oversLimit,
    phase: state.phase,
    status: state.status,
    result: state.result,
    battingTeam: {
      code: inn.battingTeamCode,
      name: inn.battingTeamName,
    },
    bowlingTeam: {
      code: inn.bowlingTeamCode,
      name: inn.bowlingTeamName,
    },
    target: state.target,
    requiredRuns,
    ballsRemaining,
    requiredRunRate: calculateRequiredRunRate(state.target, inn.runs, inn.legalBalls, state.oversLimit),
    score: {
      runs: inn.runs,
      wickets: inn.wickets,
      legalBalls: inn.legalBalls,
      overs: formatOvers(inn.legalBalls),
      runRate: calculateRunRate(inn.runs, inn.legalBalls),
      extras: { ...inn.extras },
    },
    inningsSummary: [
      ...state.inningsHistory.filter((h) => h.innings !== state.innings),
      summarizeInnings(inn),
    ].sort((a, b) => a.innings - b.innings),
    striker: formatBatter(strikerRaw),
    nonStriker: formatBatter(nonStrikerRaw),
    currentBowler: formatBowler(bowlerRaw),
    currentOver: [...inn.currentOver],
    fallOfWickets: [...inn.fallOfWickets],
    recentBalls: state.recentBalls.slice(-12),
    battingCard: inn.battingCard
      .filter((b, idx) => b.balls > 0 || b.isOut || idx === inn.strikerIdx || idx === inn.nonStrikerIdx)
      .map(formatBatter),
    bowlingCard: inn.bowlingCard
      .filter((bw, idx) => bw.legalBalls > 0 || bw.runs > 0 || idx === inn.bowlerIdx)
      .map(formatBowler),
    teams: {
      teamA: {
        code: state.teams.teamA.code,
        name: state.teams.teamA.name,
        shortName: state.teams.teamA.shortName,
        color: state.teams.teamA.color,
      },
      teamB: {
        code: state.teams.teamB.code,
        name: state.teams.teamB.name,
        shortName: state.teams.teamB.shortName,
        color: state.teams.teamB.color,
      },
    },
  };
}

/**
 * Picks a realistic T20 delivery outcome using the provided RNG (0..1).
 */
export function pickSimulatedOutcome(state, rng = Math.random) {
  const r = rng();
  if (r < 0.28) return { kind: 'RUN', runs: 0 };
  if (r < 0.56) return { kind: 'RUN', runs: 1 };
  if (r < 0.67) return { kind: 'RUN', runs: 2 };
  if (r < 0.69) return { kind: 'RUN', runs: 3 };
  if (r < 0.80) return { kind: 'RUN', runs: 4 };
  if (r < 0.86) return { kind: 'RUN', runs: 6 };
  if (r < 0.90) return { kind: 'WD', runsExtra: 1 };
  if (r < 0.92) {
    const nbBat = rng() < 0.25 ? 4 : rng() < 0.5 ? 1 : 0;
    return { kind: 'NB', runsBat: nbBat };
  }
  if (r < 0.94) return { kind: 'LB', runsExtra: 1 };
  if (r < 0.95) return { kind: 'BYE', runsExtra: 1 };

  const wTypes = ['caught', 'bowled', 'lbw', 'caught', 'run out', 'stumped'];
  const wicketType = wTypes[Math.floor(rng() * wTypes.length) % wTypes.length];
  return { kind: 'WICKET', wicketType, runsBat: 0 };
}

export function buildMatchSummary(row) {
  const scoreboard = buildScoreboardSnapshot(row.state);
  return {
    id: row.id,
    title: row.title,
    shortTitle: row.short_title,
    format: row.format,
    venue: row.venue,
    status: row.status,
    oversLimit: row.overs_limit,
    cycleId: Number(row.cycle_id),
    lastSeq: Number(row.last_seq),
    teamA: scoreboard.teams.teamA,
    teamB: scoreboard.teams.teamB,
    scoreboard,
    updatedAt: row.updated_at,
  };
}
