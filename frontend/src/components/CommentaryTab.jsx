import { Sparkles } from 'lucide-react';
import { computeOverLabelFromBall, formatBallToken, getBallPillClasses } from '../lib/matchUtils.js';

export function CommentaryTab({ balls = [] }) {
  const ordered = [...balls].reverse();

  if (ordered.length === 0) {
    return (
      <div className="rounded-2xl border border-slate-800/80 bg-[#0d1626] p-8 text-center">
        <p className="text-sm font-semibold text-slate-300">Waiting for the next delivery…</p>
        <p className="mt-1 text-xs text-slate-500">
          Live ball-by-ball updates and AI commentary will stream here automatically.
        </p>
      </div>
    );
  }

  return (
    <div className="space-y-2">
      {ordered.map((ball) => {
        const token = formatBallToken(ball);
        const overLabel = computeOverLabelFromBall(ball);
        const isBigEvent = ball.isWicket || ball.runsBat === 6 || ball.runsBat === 4;
        const awaitingAi = ball.awaitingAi && !ball.aiPatched;

        return (
          <article
            key={ball.seq}
            className={`rounded-2xl border p-3 transition sm:p-3.5 ${
              ball.isWicket
                ? 'border-rose-500/35 bg-rose-950/15'
                : ball.runsBat === 6
                  ? 'border-emerald-500/35 bg-emerald-950/15'
                  : ball.runsBat === 4
                    ? 'border-sky-500/30 bg-sky-950/15'
                    : 'border-slate-800/80 bg-[#0d1626]'
            }`}
          >
            <div className="flex items-start gap-3">
              {/* Over + Token */}
              <div className="flex shrink-0 flex-col items-center gap-1 pt-0.5">
                <span className="tabular-nums text-[11px] font-bold text-slate-400">
                  {overLabel}
                </span>
                <span
                  className={`inline-flex h-7 min-w-7 items-center justify-center rounded-full border px-2 text-xs font-extrabold tabular-nums ${getBallPillClasses(
                    token
                  )}`}
                >
                  {token}
                </span>
              </div>

              {/* Commentary Content */}
              <div className="min-w-0 flex-1">
                <div className="flex flex-wrap items-center justify-between gap-1.5">
                  <p className="text-xs font-semibold text-slate-200">
                    {ball.bowler} <span className="text-slate-500">to</span> {ball.batter}
                  </p>
                  <div className="flex items-center gap-1.5">
                    {isBigEvent && (
                      <span
                        className={`rounded px-1.5 py-0.5 text-[9px] font-bold uppercase tracking-wider ${
                          ball.isWicket
                            ? 'bg-rose-500/20 text-rose-300'
                            : ball.runsBat === 6
                              ? 'bg-emerald-500/20 text-emerald-300'
                              : 'bg-sky-500/20 text-sky-300'
                        }`}
                      >
                        {ball.eventTag}
                      </span>
                    )}
                    <span className="tabular-nums text-[10px] text-slate-500">#{ball.seq}</span>
                  </div>
                </div>

                <p className="mt-1.5 text-sm leading-relaxed text-slate-100">
                  {ball.commentary}
                </p>

                <div className="mt-1.5 flex items-center gap-1.5 text-[10px]">
                  {ball.aiPatched ? (
                    <span className="inline-flex items-center gap-1 font-medium text-emerald-400/90">
                      <Sparkles className="h-3 w-3" />
                      AI Commentary
                    </span>
                  ) : awaitingAi ? (
                    <span className="inline-flex items-center gap-1.5 text-slate-400">
                      <span className="h-1.5 w-1.5 animate-pulse rounded-full bg-emerald-400" />
                      Enhancing with AI commentary…
                    </span>
                  ) : null}
                  <span className="ml-auto text-slate-500 tabular-nums">
                    Inn {ball.innings} • C{ball.cycleId}
                  </span>
                </div>
              </div>
            </div>
          </article>
        );
      })}
    </div>
  );
}
