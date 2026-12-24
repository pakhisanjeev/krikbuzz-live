import { useEffect, useState } from 'react';
import { CheckCircle2, Clock, Lock, Medal, Sparkles, Trophy } from 'lucide-react';
import { api } from '../lib/api.js';
import {
  PREDICTION_BUCKETS,
  buildPredictionPayload,
  formatOverLabel,
  getNextUnlockedOver,
  isOverLocked,
} from '../lib/matchUtils.js';

export function PredictTab({
  matchId,
  scoreboard,
  balls,
  leaderboard,
  myPredictions,
  auth,
  onPredictionCreated,
  onOpenAuth,
}) {
  const defaultSlot = getNextUnlockedOver(scoreboard, balls);
  const oversLimit = Number(scoreboard?.oversLimit ?? 20);

  const [innings, setInnings] = useState(defaultSlot.innings);
  const [displayOver, setDisplayOver] = useState(defaultSlot.displayOver);
  const [bucket, setBucket] = useState('6-10');
  const [submitting, setSubmitting] = useState(false);
  const [feedback, setFeedback] = useState(null);

  // Reset default target when switching match
  useEffect(() => {
    const next = getNextUnlockedOver(scoreboard, balls);
    setInnings(next.innings);
    setDisplayOver(next.displayOver);
    setFeedback(null);
  }, [matchId]);

  const overZeroIndexed = Number(displayOver) - 1;
  const locked = isOverLocked(scoreboard, innings, overZeroIndexed, balls);
  const existingForOver = myPredictions.find(
    (p) =>
      Number(p.cycleId) === Number(scoreboard?.cycleId ?? 1) &&
      Number(p.innings) === Number(innings) &&
      Number(p.overNumber) === overZeroIndexed
  );

  const handleSubmit = async (e) => {
    e.preventDefault();
    if (!auth?.token) {
      onOpenAuth();
      return;
    }
    setFeedback(null);
    setSubmitting(true);
    try {
      const payload = buildPredictionPayload({ innings, displayOver, bucket });
      const created = await api.createPrediction(matchId, auth.token, payload);
      onPredictionCreated(created);
      setFeedback({
        type: 'success',
        text: `Locked in "${bucket}" for Innings ${innings}, ${formatOverLabel(payload.over)}!`,
      });
      // Advance picker to the next upcoming open over
      const next = getNextUnlockedOver(scoreboard, balls);
      if (next.overNumber === payload.over && next.innings === payload.innings && next.displayOver < oversLimit) {
        setDisplayOver(next.displayOver + 1);
      }
    } catch (err) {
      if (err.status === 409) {
        setFeedback({
          type: 'locked',
          text: err.message || 'This over is already locked or you already predicted it.',
        });
      } else if (err.status === 401) {
        onOpenAuth();
      } else {
        setFeedback({
          type: 'error',
          text: err.message || 'Could not submit prediction.',
        });
      }
    } finally {
      setSubmitting(false);
    }
  };

  const jumpToNextOpen = () => {
    const next = getNextUnlockedOver(scoreboard, balls);
    setInnings(next.innings);
    setDisplayOver(next.displayOver);
    setFeedback(null);
  };

  return (
    <div className="space-y-4">
      {/* Prediction Card */}
      <section className="rounded-2xl border border-slate-800/90 bg-[#0d1626] p-4 shadow-lg">
        <div className="flex items-start justify-between gap-2">
          <div>
            <h2 className="flex items-center gap-1.5 text-sm font-bold text-white">
              <Sparkles className="h-4 w-4 text-emerald-400" />
              Over Runs Prediction
            </h2>
            <p className="mt-0.5 text-[11px] text-slate-400">
              Exact = <span className="font-semibold text-emerald-300">+10 pts</span> • Adjacent ={' '}
              <span className="font-semibold text-amber-300">+3 pts</span> • Opposite = 0
            </p>
          </div>
          <button
            type="button"
            onClick={jumpToNextOpen}
            className="shrink-0 rounded-lg border border-slate-700 bg-slate-900 px-2.5 py-1 text-[10px] font-semibold text-emerald-300 transition hover:border-emerald-500/50"
          >
            Next Open
          </button>
        </div>

        <form onSubmit={handleSubmit} className="mt-3.5 space-y-3">
          {/* Innings & 1-indexed over selector (submits 0-indexed to backend) */}
          <div className="grid grid-cols-2 gap-2.5">
            <div>
              <label htmlFor="pred-innings" className="mb-1 block text-[11px] font-semibold text-slate-400">
                Innings
              </label>
              <select
                id="pred-innings"
                value={innings}
                onChange={(e) => {
                  setInnings(Number(e.target.value));
                  setFeedback(null);
                }}
                className="w-full rounded-xl border border-slate-700 bg-slate-950 px-3 py-2 text-sm font-semibold text-white outline-none focus:border-emerald-500"
              >
                <option value={1}>Innings 1</option>
                <option value={2}>Innings 2</option>
              </select>
            </div>
            <div>
              <label htmlFor="pred-over" className="mb-1 block text-[11px] font-semibold text-slate-400">
                Target Over
              </label>
              <select
                id="pred-over"
                value={displayOver}
                onChange={(e) => {
                  setDisplayOver(Number(e.target.value));
                  setFeedback(null);
                }}
                className="w-full rounded-xl border border-slate-700 bg-slate-950 px-3 py-2 text-sm font-semibold text-white outline-none focus:border-emerald-500"
              >
                {Array.from({ length: oversLimit }, (_, idx) => {
                  const overNum = idx + 1;
                  const optLocked = isOverLocked(scoreboard, innings, idx, balls);
                  return (
                    <option key={overNum} value={overNum}>
                      Over {overNum} {optLocked ? '(Locked)' : ''}
                    </option>
                  );
                })}
              </select>
            </div>
          </div>

          {/* Bucket pills */}
          <div className="grid grid-cols-3 gap-2">
            {PREDICTION_BUCKETS.map((b) => {
              const selected = bucket === b.id;
              return (
                <button
                  key={b.id}
                  type="button"
                  onClick={() => setBucket(b.id)}
                  className={`rounded-xl border p-2.5 text-center transition ${
                    selected
                      ? 'border-emerald-400 bg-emerald-500/20 text-emerald-100 ring-1 ring-emerald-400/40'
                      : 'border-slate-700/80 bg-slate-950/70 text-slate-300 hover:border-slate-600'
                  }`}
                >
                  <div className="tabular-nums text-base font-extrabold">{b.label}</div>
                  <div className="text-[10px] opacity-75">{b.hint}</div>
                </button>
              );
            })}
          </div>

          {/* Status badge */}
          {(locked || existingForOver) && (
            <div className="flex items-center gap-2 rounded-xl border border-amber-500/35 bg-amber-500/10 px-3 py-2 text-xs text-amber-200">
              {locked ? (
                <>
                  <Lock className="h-3.5 w-3.5 shrink-0" />
                  <span>
                    <strong>LOCKED</strong> — Innings {innings}, Over {displayOver} has already started or ended.
                  </span>
                </>
              ) : (
                <>
                  <CheckCircle2 className="h-3.5 w-3.5 shrink-0 text-emerald-300" />
                  <span>
                    You already predicted <strong>{existingForOver.bucket}</strong> for Innings {innings}, Over {displayOver}.
                  </span>
                </>
              )}
            </div>
          )}

          {feedback && (
            <div
              className={`rounded-xl border px-3 py-2 text-xs ${
                feedback.type === 'success'
                  ? 'border-emerald-500/40 bg-emerald-500/15 text-emerald-200'
                  : feedback.type === 'locked'
                    ? 'border-amber-500/40 bg-amber-500/15 text-amber-200'
                    : 'border-rose-500/40 bg-rose-500/15 text-rose-200'
              }`}
            >
              {feedback.text}
            </div>
          )}

          <button
            type="submit"
            disabled={submitting || (auth?.token && (locked || Boolean(existingForOver)))}
            className="w-full rounded-xl bg-emerald-500 py-2.5 text-sm font-bold text-slate-950 transition hover:bg-emerald-400 disabled:cursor-not-allowed disabled:bg-slate-800 disabled:text-slate-500"
          >
            {!auth?.token
              ? 'Sign in to Submit Prediction'
              : submitting
                ? 'Locking in…'
                : locked
                  ? `Over ${displayOver} Locked`
                  : existingForOver
                    ? `Predicted (${existingForOver.bucket})`
                    : `Predict ${bucket} runs for Over ${displayOver}`}
          </button>
        </form>
      </section>

      {/* Live Leaderboard */}
      <section className="rounded-2xl border border-slate-800/90 bg-[#0d1626] p-4 shadow-lg">
        <h2 className="flex items-center gap-1.5 text-sm font-bold text-white">
          <Trophy className="h-4 w-4 text-amber-400" />
          Live Leaderboard
        </h2>
        {leaderboard.length === 0 ? (
          <p className="mt-3 rounded-xl border border-slate-800 bg-slate-950/40 p-4 text-center text-xs text-slate-400">
            No predictions scored yet. Be the first to claim #1!
          </p>
        ) : (
          <div className="mt-3 overflow-x-auto">
            <table className="w-full min-w-[280px] text-left text-xs">
              <thead>
                <tr className="border-b border-slate-800 text-[10px] font-semibold uppercase tracking-wider text-slate-400">
                  <th className="py-2 pr-2">#</th>
                  <th className="py-2 pr-2">Fan</th>
                  <th className="py-2 pr-2 text-right">Pts</th>
                  <th className="py-2 pr-2 text-right">Exact</th>
                  <th className="py-2 text-right">Total</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-slate-800/70">
                {leaderboard.map((row, idx) => {
                  const isMe = auth?.user?.id === row.userId;
                  return (
                    <tr
                      key={row.userId}
                      className={isMe ? 'bg-emerald-500/10 text-emerald-100' : 'text-slate-200'}
                    >
                      <td className="py-2.5 pr-2 font-bold tabular-nums">
                        {idx === 0 ? (
                          <Medal className="h-4 w-4 text-amber-400" />
                        ) : (
                          <span className="text-slate-400">{idx + 1}</span>
                        )}
                      </td>
                      <td className="py-2.5 pr-2 font-semibold">
                        {row.name}
                        {isMe && (
                          <span className="ml-1.5 rounded bg-emerald-500/20 px-1 py-0.5 text-[9px] uppercase text-emerald-300">
                            You
                          </span>
                        )}
                      </td>
                      <td className="py-2.5 pr-2 text-right font-extrabold tabular-nums text-emerald-300">
                        {row.points}
                      </td>
                      <td className="py-2.5 pr-2 text-right tabular-nums text-slate-300">
                        {row.exactHits}
                      </td>
                      <td className="py-2.5 text-right tabular-nums text-slate-400">
                        {row.totalPredictions}
                      </td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
        )}
      </section>

      {/* My Predictions */}
      {auth?.token && (
        <section className="rounded-2xl border border-slate-800/90 bg-[#0d1626] p-4 shadow-lg">
          <h2 className="text-sm font-bold text-white">My Predictions</h2>
          {myPredictions.length === 0 ? (
            <p className="mt-2 text-xs text-slate-400">You haven’t placed any predictions in this match yet.</p>
          ) : (
            <ul className="mt-3 space-y-2">
              {myPredictions.map((pred) => {
                const scored = pred.status === 'SCORED';
                const badgeClass = !scored
                  ? 'bg-slate-800 text-slate-300 border-slate-700'
                  : pred.points === 10
                    ? 'bg-emerald-500/20 text-emerald-300 border-emerald-500/40'
                    : pred.points === 3
                      ? 'bg-amber-500/20 text-amber-300 border-amber-500/40'
                      : 'bg-rose-500/15 text-rose-300 border-rose-500/40';
                return (
                  <li
                    key={pred.id}
                    className="flex items-center justify-between gap-2 rounded-xl border border-slate-800 bg-slate-950/50 px-3 py-2 text-xs"
                  >
                    <div>
                      <span className="font-semibold text-white">
                        Inn {pred.innings} • {formatOverLabel(pred.overNumber)}
                      </span>
                      <span className="ml-2 rounded bg-slate-800 px-1.5 py-0.5 text-[10px] font-bold text-slate-200">
                        {pred.bucket}
                      </span>
                      <div className="mt-0.5 text-[10px] text-slate-400">
                        Cycle {pred.cycleId}
                        {scored && pred.actualRuns != null && ` • Actual: ${pred.actualRuns} runs`}
                      </div>
                    </div>
                    <span
                      className={`inline-flex items-center gap-1 rounded-full border px-2.5 py-0.5 text-[10px] font-bold uppercase tabular-nums ${badgeClass}`}
                    >
                      {scored ? `+${pred.points} pts` : (
                        <>
                          <Clock className="h-3 w-3" />
                          Pending
                        </>
                      )}
                    </span>
                  </li>
                );
              })}
            </ul>
          )}
        </section>
      )}
    </div>
  );
}
