import { useState } from 'react';
import { ChevronDown, ChevronUp, Sparkles, Target, Trophy } from 'lucide-react';
import { getBallPillClasses, getChaseStatusBanner } from '../lib/matchUtils.js';

export function ScoreboardCard({ match, scoreboard, summaries = [], loading = false }) {
  const [summaryExpanded, setSummaryExpanded] = useState(true);

  if (!scoreboard) {
    return (
      <section
        aria-label={loading ? 'Loading live scoreboard' : 'Scoreboard'}
        className="min-h-[280px] overflow-hidden rounded-2xl border border-slate-800/90 bg-gradient-to-br from-[#0f1c31] via-[#0d1626] to-[#0a1322] shadow-xl shadow-black/30 sm:min-h-[256px]"
      >
        <div className="flex items-center justify-between border-b border-slate-800/80 bg-slate-950/40 px-3.5 py-2.5 sm:px-4">
          <div className="flex items-center gap-2">
            <div className="h-4 w-12 animate-pulse rounded-md bg-slate-800" />
            <div className="h-4 w-14 animate-pulse rounded-md bg-slate-800" />
          </div>
          <div className="h-3 w-28 animate-pulse rounded bg-slate-800/80" />
        </div>
        <div className="space-y-3 p-3.5 sm:p-4">
          <div className="flex items-start justify-between gap-3">
            <div className="space-y-2">
              <div className="h-3.5 w-28 animate-pulse rounded bg-slate-800" />
              <div className="h-9 w-36 animate-pulse rounded-lg bg-slate-800/90" />
            </div>
            <div className="h-12 w-16 animate-pulse rounded-xl bg-slate-800/80" />
          </div>
          <div className="grid grid-cols-1 gap-2 sm:grid-cols-2">
            <div className="h-[72px] animate-pulse rounded-xl bg-slate-800/60" />
            <div className="h-[72px] animate-pulse rounded-xl bg-slate-800/60" />
          </div>
          <div className="h-[42px] animate-pulse rounded-xl bg-slate-800/50" />
        </div>
      </section>
    );
  }

  const score = scoreboard.score || { runs: 0, wickets: 0, overs: '0.0', runRate: 0 };
  const battingTeam = scoreboard.battingTeam || { code: 'TEAM', name: 'Batting Team' };
  const bowlingTeam = scoreboard.bowlingTeam || { code: 'OPP', name: 'Bowling Team' };
  const striker = scoreboard.striker;
  const nonStriker = scoreboard.nonStriker;
  const bowler = scoreboard.currentBowler;
  const currentOver = Array.isArray(scoreboard.currentOver) ? scoreboard.currentOver : [];
  const latestSummary = summaries.length > 0 ? summaries[0] : null;
  const phase = scoreboard.phase || 'LIVE';

  const firstInnSummary = Array.isArray(scoreboard.inningsSummary)
    ? scoreboard.inningsSummary.find((s) => Number(s.innings) === 1)
    : null;
  const statusBanner = getChaseStatusBanner(scoreboard);

  return (
    <section
      aria-label="Live scoreboard"
      className="min-h-[280px] overflow-hidden rounded-2xl border border-slate-800/90 bg-gradient-to-br from-[#0f1c31] via-[#0d1626] to-[#0a1322] shadow-xl shadow-black/30 sm:min-h-[256px]"
    >
      {/* Top Broadcast Strip */}
      <div className="flex flex-wrap items-center justify-between gap-2 border-b border-slate-800/80 bg-slate-950/40 px-3.5 py-2 sm:px-4">
        <div className="flex items-center gap-2 text-[11px] font-semibold">
          <span className="rounded-md bg-emerald-500/15 px-2 py-0.5 uppercase tracking-wider text-emerald-300 ring-1 ring-emerald-500/30">
            Inn {scoreboard.innings || 1}
          </span>
          <span className="rounded-md bg-slate-800/90 px-2 py-0.5 uppercase tracking-wider text-slate-300">
            Cycle {scoreboard.cycleId || match?.cycleId || 1}
          </span>
          {phase === 'INNINGS_BREAK' && (
            <span className="rounded-md bg-amber-500/20 px-2 py-0.5 uppercase tracking-wider text-amber-300">
              Innings Break
            </span>
          )}
          {phase === 'COMPLETED' && (
            <span className="rounded-md bg-sky-500/20 px-2 py-0.5 uppercase tracking-wider text-sky-300">
              Completed
            </span>
          )}
        </div>
        <span className="truncate text-[11px] text-slate-400">
          {match?.venue || `${battingTeam.code} vs ${bowlingTeam.code}`}
        </span>
      </div>

      {/* Main Scoreline */}
      <div className="p-3.5 sm:p-4">
        <div className="flex items-start justify-between gap-3" aria-live="polite" aria-atomic="true">
          <div className="min-w-0">
            <div className="flex items-baseline gap-2">
              <span className="text-xs font-bold uppercase tracking-wider text-emerald-400">
                {battingTeam.code}
              </span>
              <span className="truncate text-xs text-slate-400">
                {battingTeam.name}
              </span>
            </div>
            <div className="mt-0.5 flex items-baseline gap-2">
              <span className="tabular-nums text-3xl font-extrabold tracking-tight text-white sm:text-4xl">
                {score.runs}/{score.wickets}
              </span>
              <span className="tabular-nums text-sm font-semibold text-slate-300 sm:text-base">
                ({score.overs}/{scoreboard.oversLimit || 20})
              </span>
            </div>
            {scoreboard.innings === 2 && firstInnSummary && (
              <p className="mt-1 tabular-nums text-[11px] text-slate-400">
                {firstInnSummary.battingTeamCode}: {firstInnSummary.runs}/{firstInnSummary.wickets} ({firstInnSummary.overs})
              </p>
            )}
          </div>

          <div className="flex shrink-0 flex-col items-end gap-1.5 text-right">
            <div className="rounded-xl border border-slate-800 bg-slate-950/50 px-2.5 py-1.5">
              <div className="text-[9px] font-semibold uppercase tracking-wider text-slate-400">
                CRR
              </div>
              <div className="tabular-nums text-sm font-bold text-emerald-300">
                {Number(score.runRate || 0).toFixed(2)}
              </div>
            </div>
            {scoreboard.target != null && (
              <div className="rounded-xl border border-amber-500/30 bg-amber-500/10 px-2.5 py-1">
                <div className="flex items-center justify-end gap-1 text-[9px] font-semibold uppercase tracking-wider text-amber-300">
                  <Target className="h-2.5 w-2.5" />
                  Target {scoreboard.target}
                </div>
                <div className="tabular-nums text-[11px] font-bold text-amber-200">
                  RRR {scoreboard.requiredRunRate != null ? Number(scoreboard.requiredRunRate).toFixed(2) : '—'}
                </div>
              </div>
            )}
          </div>
        </div>

        {/* Dynamic live chase / innings break / result banner */}
        {statusBanner && (
          <div
            role="status"
            aria-live="polite"
            className={`mt-2.5 flex items-center gap-1.5 rounded-xl border px-3 py-1.5 text-xs font-medium tabular-nums ${
              statusBanner.kind === 'result'
                ? 'border-sky-500/30 bg-sky-500/10 text-sky-200'
                : statusBanner.kind === 'chase'
                  ? 'border-emerald-500/30 bg-emerald-500/10 text-emerald-200'
                  : 'border-amber-500/30 bg-amber-500/10 text-amber-200'
            }`}
          >
            {statusBanner.kind === 'result' && (
              <Trophy className="h-3.5 w-3.5 shrink-0 text-sky-300" aria-hidden="true" />
            )}
            <span>{statusBanner.text}</span>
          </div>
        )}

        {/* Batters & Bowler grid */}
        <div className="mt-3 grid grid-cols-1 gap-2 sm:grid-cols-2">
          <div className="rounded-xl border border-slate-800/80 bg-slate-950/40 p-2.5">
            <div className="mb-1 flex items-center justify-between text-[10px] font-semibold uppercase tracking-wider text-slate-400">
              <span>Batters</span>
              <span>R (B) • 4s/6s • SR</span>
            </div>
            {[
              { data: striker, isStriker: true },
              { data: nonStriker, isStriker: false },
            ].map(({ data, isStriker }, idx) =>
              data ? (
                <div
                  key={`${data.name}-${idx}`}
                  className="flex items-center justify-between gap-2 py-0.5 text-xs"
                >
                  <span className="truncate font-semibold text-slate-100">
                    {data.name}
                    {isStriker && <span className="ml-1 text-emerald-400">*</span>}
                  </span>
                  <span className="shrink-0 tabular-nums text-slate-300">
                    <strong className="text-white">{data.runs}</strong>
                    <span className="text-slate-400">({data.balls})</span>
                    <span className="ml-1.5 text-[10px] text-slate-400">
                      {data.fours}/{data.sixes}
                    </span>
                    <span className="ml-1.5 text-[10px] text-emerald-300/90">
                      {Number(data.strikeRate || 0).toFixed(0)}
                    </span>
                  </span>
                </div>
              ) : null
            )}
          </div>

          <div className="rounded-xl border border-slate-800/80 bg-slate-950/40 p-2.5">
            <div className="mb-1 flex items-center justify-between text-[10px] font-semibold uppercase tracking-wider text-slate-400">
              <span>Bowler</span>
              <span>O • R • W • Econ</span>
            </div>
            {bowler ? (
              <div className="flex items-center justify-between gap-2 py-0.5 text-xs">
                <span className="truncate font-semibold text-slate-100">{bowler.name}</span>
                <span className="shrink-0 tabular-nums text-slate-300">
                  {bowler.overs} • {bowler.runs} •{' '}
                  <strong className="text-emerald-300">{bowler.wickets}</strong>
                  <span className="ml-1.5 text-[10px] text-slate-400">
                    ({Number(bowler.economy || 0).toFixed(2)})
                  </span>
                </span>
              </div>
            ) : (
              <p className="text-xs text-slate-500">Waiting for first delivery…</p>
            )}
            <div className="mt-1.5 flex items-center justify-between text-[10px] text-slate-400">
              <span>Extras: {score.extras?.total ?? 0}</span>
              <span>FOW: {scoreboard.fallOfWickets?.length ?? 0}</span>
            </div>
          </div>
        </div>

        {/* This Over pill bar */}
        <div className="mt-3 flex min-h-[42px] items-center gap-2 overflow-x-auto no-scrollbar rounded-xl border border-slate-800/70 bg-slate-950/50 px-2.5 py-2">
          <span className="shrink-0 text-[10px] font-bold uppercase tracking-wider text-slate-400">
            This Over
          </span>
          <div className="flex items-center gap-1.5">
            {currentOver.length > 0 ? (
              currentOver.map((token, idx) => (
                <span
                  key={`${token}-${idx}`}
                  className={`inline-flex h-6 min-w-6 items-center justify-center rounded-full border px-1.5 text-[11px] font-bold tabular-nums ${getBallPillClasses(
                    token
                  )}`}
                >
                  {token}
                </span>
              ))
            ) : (
              <span className="text-xs text-slate-500">New over ready</span>
            )}
          </div>
        </div>
      </div>

      {/* G2 AI Innings Summary banner / collapsible drawer */}
      {latestSummary && Array.isArray(latestSummary.highlights) && latestSummary.highlights.length > 0 && (
        <div className="border-t border-emerald-500/20 bg-emerald-950/25">
          <button
            type="button"
            aria-expanded={summaryExpanded}
            aria-label={`Toggle AI Innings ${latestSummary.innings} Summary`}
            onClick={() => setSummaryExpanded((v) => !v)}
            className="flex w-full items-center justify-between gap-2 px-3.5 py-2 text-left transition hover:bg-emerald-500/10 sm:px-4"
          >
            <span className="flex items-center gap-1.5 text-xs font-semibold text-emerald-300">
              <Sparkles className="h-3.5 w-3.5" />
              AI Innings {latestSummary.innings} Summary
              <span className="rounded bg-emerald-500/20 px-1.5 py-0.5 text-[9px] uppercase tracking-wider text-emerald-200">
                Cycle {latestSummary.cycleId}
              </span>
            </span>
            {summaryExpanded ? (
              <ChevronUp className="h-4 w-4 text-emerald-300/80" />
            ) : (
              <ChevronDown className="h-4 w-4 text-emerald-300/80" />
            )}
          </button>
          {summaryExpanded && (
            <ul className="space-y-1.5 px-3.5 pb-3 text-xs leading-relaxed text-slate-200 sm:px-4">
              {latestSummary.highlights.map((bullet, idx) => (
                <li key={idx} className="flex items-start gap-2">
                  <span className="mt-1.5 h-1.5 w-1.5 shrink-0 rounded-full bg-emerald-400" />
                  <span>{bullet}</span>
                </li>
              ))}
            </ul>
          )}
        </div>
      )}
    </section>
  );
}
