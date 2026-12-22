import { pool } from '../db/pool.js';
import {
  applyDelivery,
  buildMatchSummary,
  pickSimulatedOutcome,
} from '../cricket/engine.js';

// Per-match in-process mutex ensures DB commit order matches WS broadcast order strictly.
const matchLocks = new Map();

function withMatchLock(matchId, task) {
  const previous = matchLocks.get(matchId) || Promise.resolve();
  const next = previous.then(task, task);
  // Keep a never-rejecting tail promise in the map so rejected deliveries never trigger unhandledRejection
  const tail = next.then(
    () => {},
    () => {}
  );
  matchLocks.set(matchId, tail);
  return next.finally(() => {
    if (matchLocks.get(matchId) === tail) {
      matchLocks.delete(matchId);
    }
  });
}

export function formatBallRow(row) {
  return {
    seq: Number(row.seq),
    matchId: row.match_id,
    cycleId: Number(row.cycle_id),
    innings: Number(row.innings),
    overNumber: Number(row.over_number),
    ballInOver: Number(row.ball_in_over),
    overDisplay: row.over_display,
    isLegal: Boolean(row.is_legal),
    runsBat: Number(row.runs_bat),
    runsExtra: Number(row.runs_extra),
    runsTotal: Number(row.runs_total),
    extraType: row.extra_type,
    isWicket: Boolean(row.is_wicket),
    wicketType: row.wicket_type,
    batterOut: row.batter_out,
    batter: row.batter,
    nonStriker: row.non_striker,
    bowler: row.bowler,
    eventTag: row.event_tag,
    commentary: row.commentary,
    scoreboard: row.scoreboard,
    createdAt: row.created_at,
  };
}

export async function listMatches() {
  const result = await pool.query(
    `SELECT * FROM matches
     ORDER BY CASE WHEN id = 'demo' THEN 0 ELSE 1 END, created_at ASC`
  );
  return result.rows.map(buildMatchSummary);
}

export async function getMatchRow(matchId) {
  const result = await pool.query('SELECT * FROM matches WHERE id = $1', [matchId]);
  return result.rowCount > 0 ? result.rows[0] : null;
}

export async function getMatchLastSeq(matchId) {
  const result = await pool.query('SELECT last_seq FROM matches WHERE id = $1', [matchId]);
  if (result.rowCount === 0) return null;
  return Number(result.rows[0].last_seq);
}

export async function getBallsSince(matchId, sinceSeq = 0) {
  const result = await pool.query(
    `SELECT *
     FROM balls
     WHERE match_id = $1 AND seq > $2
     ORDER BY seq ASC`,
    [matchId, sinceSeq]
  );
  return result.rows.map(formatBallRow);
}

/**
 * Atomically generates, persists, and (after COMMIT) broadcasts the next delivery for a match.
 * Guarantees strictly monotonic seq even across cycle rollovers, restarts, and concurrent calls.
 */
export function deliverNextBall(matchId, { outcome, onCommitted } = {}) {
  return withMatchLock(matchId, async () => {
    const client = await pool.connect();
    let ballRecord;
    let matchSummary;

    try {
      await client.query('BEGIN');

      const matchRes = await client.query('SELECT * FROM matches WHERE id = $1 FOR UPDATE', [matchId]);
      if (matchRes.rowCount === 0) {
        await client.query('ROLLBACK');
        const err = new Error(`Match "${matchId}" not found.`);
        err.status = 404;
        throw err;
      }

      const matchRow = matchRes.rows[0];
      const currentSeq = Number(matchRow.last_seq);
      const nextSeq = currentSeq + 1;

      const selectedOutcome = outcome || pickSimulatedOutcome(matchRow.state);
      const { nextState, ball } = applyDelivery(matchRow.state, selectedOutcome);

      // Keep the demo match status as 'live' forever across cycles; other matches switch to 'live' when simulated
      const nextStatus = matchId === 'demo' ? 'live' : 'live';
      nextState.status = nextStatus;
      ball.scoreboard.status = nextStatus;

      const insertRes = await client.query(
        `INSERT INTO balls (
           match_id, seq, cycle_id, innings, over_number, ball_in_over, over_display,
           is_legal, runs_bat, runs_extra, runs_total, extra_type,
           is_wicket, wicket_type, batter_out,
           batter, non_striker, bowler,
           event_tag, commentary, scoreboard
         ) VALUES (
           $1,$2,$3,$4,$5,$6,$7,
           $8,$9,$10,$11,$12,
           $13,$14,$15,
           $16,$17,$18,
           $19,$20,$21::jsonb
         )
         RETURNING *`,
        [
          matchId,
          nextSeq,
          ball.cycleId,
          ball.innings,
          ball.overNumber,
          ball.ballInOver,
          ball.overDisplay,
          ball.isLegal,
          ball.runsBat,
          ball.runsExtra,
          ball.runsTotal,
          ball.extraType,
          ball.isWicket,
          ball.wicketType,
          ball.batterOut,
          ball.batter,
          ball.nonStriker,
          ball.bowler,
          ball.eventTag,
          ball.commentary,
          JSON.stringify(ball.scoreboard),
        ]
      );

      const updatedMatchRes = await client.query(
        `UPDATE matches
         SET cycle_id = $2,
             last_seq = $3,
             status = $4,
             state = $5::jsonb,
             updated_at = NOW()
         WHERE id = $1
         RETURNING *`,
        [matchId, nextState.cycleId, nextSeq, nextStatus, JSON.stringify(nextState)]
      );

      await client.query('COMMIT');

      ballRecord = formatBallRow(insertRes.rows[0]);
      matchSummary = buildMatchSummary(updatedMatchRes.rows[0]);
    } catch (err) {
      await client.query('ROLLBACK').catch(() => {});
      throw err;
    } finally {
      client.release();
    }

    if (typeof onCommitted === 'function') {
      onCommitted(ballRecord, matchSummary);
    }

    return { ball: ballRecord, scoreboard: ballRecord.scoreboard, match: matchSummary };
  });
}
