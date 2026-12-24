import { useState } from 'react';
import { CheckCircle2, Play, ShieldCheck } from 'lucide-react';
import { api } from '../lib/api.js';
import { formatBallToken, getBallPillClasses } from '../lib/matchUtils.js';

export function AdminTab({ matchId, token, onBallSimulated }) {
  const [running, setRunning] = useState(false);
  const [lastResult, setLastResult] = useState(null);
  const [error, setError] = useState('');

  const handleSimulate = async () => {
    setRunning(true);
    setError('');
    try {
      const res = await api.simulateNextBall(matchId, token);
      setLastResult(res.ball);
      onBallSimulated?.(res);
    } catch (err) {
      setError(err.message || 'Simulation failed.');
    } finally {
      setRunning(false);
    }
  };

  return (
    <section className="rounded-2xl border border-amber-500/30 bg-[#0d1626] p-4 shadow-lg sm:p-5">
      <div className="flex items-center gap-2">
        <div className="flex h-8 w-8 items-center justify-center rounded-xl bg-amber-500/15 ring-1 ring-amber-500/40">
          <ShieldCheck className="h-4 w-4 text-amber-400" />
        </div>
        <div>
          <h2 className="text-sm font-bold text-white">Admin Match Simulator</h2>
          <p className="text-[11px] text-slate-400">
            Active match: <code className="text-emerald-300">{matchId}</code>
          </p>
        </div>
      </div>

      <p className="mt-3 text-xs leading-relaxed text-slate-300">
        Triggers one atomic simulated delivery via <code className="text-amber-200">POST /api/matches/{matchId}/simulate</code>.
        The ball is persisted to PostgreSQL, broadcast over WebSocket, scored against over predictions, and enhanced with async AI commentary.
      </p>

      <button
        type="button"
        onClick={handleSimulate}
        disabled={running}
        className="mt-4 inline-flex w-full items-center justify-center gap-2 rounded-xl bg-amber-400 py-3 text-sm font-bold text-slate-950 shadow-sm shadow-amber-500/20 transition hover:bg-amber-300 disabled:cursor-not-allowed disabled:opacity-60"
      >
        <Play className="h-4 w-4 fill-current" />
        <span>{running ? 'Simulating delivery…' : 'Simulate Next Ball'}</span>
      </button>

      {error && (
        <div className="mt-3 rounded-xl border border-rose-500/40 bg-rose-500/15 px-3 py-2 text-xs text-rose-200">
          {error}
        </div>
      )}

      {lastResult && (
        <div className="mt-3 flex items-center gap-3 rounded-xl border border-emerald-500/35 bg-emerald-500/10 p-3">
          <CheckCircle2 className="h-4 w-4 shrink-0 text-emerald-400" />
          <div className="min-w-0 flex-1 text-xs">
            <div className="flex items-center gap-2">
              <span className="font-bold text-emerald-200 tabular-nums">
                Ball #{lastResult.seq} delivered
              </span>
              <span
                className={`inline-flex h-5 items-center rounded-full border px-1.5 text-[10px] font-bold ${getBallPillClasses(
                  formatBallToken(lastResult)
                )}`}
              >
                {formatBallToken(lastResult)}
              </span>
            </div>
            <p className="mt-0.5 truncate text-slate-300">
              {lastResult.overDisplay} • {lastResult.bowler} to {lastResult.batter}
            </p>
          </div>
        </div>
      )}
    </section>
  );
}
