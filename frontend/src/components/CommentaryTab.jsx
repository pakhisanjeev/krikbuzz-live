import { Radio, Sparkles } from 'lucide-react';
import { computeOverLabelFromBall, formatBallToken, getBallPillClasses } from '../lib/matchUtils.js';

export function CommentaryTab({ balls = [], loading = false }) {
  const ordered = [...balls].reverse();

  if (loading && ordered.length === 0) {
    return (
      <div aria-label="Loading commentary" className="space-y-2">
        {[1, 2, 3, 4].map((idx) => (
          <div
            key={idx}
            className="min-h-[92px] rounded-2xl border border-slate-800/80 bg-[#0d1626] p-3.5"
          >
            <div className="flex items-start gap-3">
              <div className="flex flex-col items-center gap-1.5">
                <div className="h-3 w-7 animate-pulse rounded bg-slate-800" />
                <div className="h-7 w-7 animate-pulse rounded-full bg-slate-800" />
              </div>
              <div className="flex-1 space-y-2">
                <div className="h-3 w-36 animate-pulse rounded bg-slate-800" />
                <div className="h-3.5 w-full animate-pulse rounded bg-slate-800/70" />
                <div className="h-3 w-2/3 animate-pulse rounded bg-slate-800/50" />
              </div>
            </div>
          </div>
        ))}
      </div>
    );
  }

  if (ordered.length === 0) {
    return (
      <div className="flex min-h-[200px] flex-col items-center justify-center rounded-2xl border border-slate-800/80 bg-[#0d1626] p-8 text-center">
        <div className="flex h-10 w-10 items-center justify-center rounded-full bg-emerald-500/10 ring-1 ring-emerald-500/30">
          <Radio className="h-5 w-5 text-emerald-400" />
        </div>
        <p className="mt-3 text-sm font-semibold text-slate-200">No deliveries yet</p>
        <p className="mt-1 max-w-xs text-xs text-slate-400">
          Ball-by-ball updates and AI commentary will stream here automatically the moment the match bowls.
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

                <div className="mt-1.5 flex min-h-[18px] items-center gap-1.5 text-[10px]">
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
