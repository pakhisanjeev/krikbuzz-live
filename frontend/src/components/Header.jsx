import { Bell, BellOff, LogIn, LogOut, Radio, ShieldCheck, User } from 'lucide-react';

const STATUS_STYLES = {
  LIVE: {
    pill: 'bg-emerald-500/15 text-emerald-300 border-emerald-500/40',
    dot: 'bg-emerald-400 animate-pulse',
    label: 'LIVE',
  },
  RECONNECTING: {
    pill: 'bg-amber-500/15 text-amber-300 border-amber-500/40',
    dot: 'bg-amber-400 animate-pulse',
    label: 'RECONNECTING',
  },
  OFFLINE: {
    pill: 'bg-rose-500/15 text-rose-300 border-rose-500/40',
    dot: 'bg-rose-400',
    label: 'OFFLINE',
  },
};

export function Header({
  matches,
  selectedMatchId,
  onSelectMatch,
  wsStatus,
  user,
  onOpenAuth,
  onLogout,
  wicketAlertsState = 'off',
  onToggleWicketAlerts,
}) {
  const badge = STATUS_STYLES[wsStatus] || STATUS_STYLES.OFFLINE;
  const alertsOn = wicketAlertsState === 'on';
  const alertsBlocked = wicketAlertsState === 'blocked' || wicketAlertsState === 'unsupported';
  const alertsLabel = alertsOn
    ? 'On'
    : wicketAlertsState === 'blocked'
      ? 'Blocked'
      : wicketAlertsState === 'unsupported'
        ? 'Off'
        : 'Off';
  const alertsAria = alertsOn
    ? 'Disable wicket push notifications'
    : wicketAlertsState === 'blocked'
      ? 'Wicket alerts blocked by browser notification permission'
      : wicketAlertsState === 'unsupported'
        ? 'Wicket alerts unsupported in this browser'
        : 'Enable wicket push notifications';

  return (
    <header className="sticky top-0 z-30 border-b border-slate-800/80 bg-[#070d17]/92 backdrop-blur-md">
      <div className="mx-auto flex max-w-7xl flex-wrap items-center justify-between gap-2 px-3 py-2.5 sm:px-5">
        {/* Brand */}
        <div className="flex items-center gap-2.5">
          <div className="flex h-8 w-8 items-center justify-center rounded-xl bg-emerald-500/15 ring-1 ring-emerald-500/40">
            <Radio className="h-4 w-4 text-emerald-400" />
          </div>
          <div className="leading-tight">
            <div className="flex items-center gap-1.5">
              <span className="text-sm font-bold tracking-tight text-white sm:text-base">
                Krikbuzz <span className="text-emerald-400">Live</span>
              </span>
            </div>
            <p className="hidden text-[10px] font-medium uppercase tracking-wider text-slate-400 sm:block">
              Real-Time Match Centre
            </p>
          </div>
        </div>

        {/* Status + Wicket Alerts + Auth */}
        <div className="flex items-center gap-1.5 sm:order-3 sm:gap-2">
          <button
            type="button"
            onClick={onToggleWicketAlerts}
            aria-pressed={alertsOn}
            aria-label={alertsAria}
            title={`Wicket Alerts: ${alertsLabel}`}
            className={`inline-flex items-center gap-1 rounded-full border px-2.5 py-1 text-[10px] font-bold tracking-wide transition sm:text-[11px] ${
              alertsOn
                ? 'border-emerald-500/50 bg-emerald-500/15 text-emerald-200 hover:bg-emerald-500/25'
                : alertsBlocked
                  ? 'border-rose-500/40 bg-rose-500/10 text-rose-300 hover:bg-rose-500/20'
                  : 'border-slate-700 bg-slate-900/90 text-slate-300 hover:border-slate-600 hover:text-white'
            }`}
          >
            {alertsOn ? (
              <Bell className="h-3.5 w-3.5 text-emerald-300" aria-hidden="true" />
            ) : (
              <BellOff className={`h-3.5 w-3.5 ${alertsBlocked ? 'text-rose-400' : 'text-slate-400'}`} aria-hidden="true" />
            )}
            <span className="hidden sm:inline">Wickets:</span>
            <span>{alertsLabel}</span>
          </button>

          <span
            className={`inline-flex items-center gap-1.5 rounded-full border px-2.5 py-1 text-[10px] font-bold tracking-wider sm:text-[11px] ${badge.pill}`}
            aria-live="polite"
          >
            <span className={`h-1.5 w-1.5 rounded-full ${badge.dot}`} />
            {badge.label}
          </span>

          {user ? (
            <div className="flex items-center gap-1.5">
              <span className="hidden items-center gap-1.5 rounded-full border border-slate-700/80 bg-slate-900/90 px-2.5 py-1 text-xs font-medium text-slate-200 sm:inline-flex">
                {user.role === 'admin' ? (
                  <ShieldCheck className="h-3.5 w-3.5 text-amber-400" />
                ) : (
                  <User className="h-3.5 w-3.5 text-emerald-400" />
                )}
                <span className="max-w-[110px] truncate">{user.name}</span>
                <span
                  className={`rounded px-1.5 py-0.5 text-[9px] font-bold uppercase ${
                    user.role === 'admin'
                      ? 'bg-amber-500/20 text-amber-300'
                      : 'bg-emerald-500/15 text-emerald-300'
                  }`}
                >
                  {user.role}
                </span>
              </span>
              <button
                type="button"
                onClick={onLogout}
                aria-label={`Log out ${user.name}`}
                title={`Logout (${user.name} • ${user.role})`}
                className="inline-flex items-center gap-1 rounded-full border border-slate-700 bg-slate-900 px-2.5 py-1 text-xs font-medium text-slate-300 transition hover:border-rose-500/50 hover:text-rose-200"
              >
                <LogOut className="h-3.5 w-3.5" aria-hidden="true" />
                <span className="hidden sm:inline">Logout</span>
              </button>
            </div>
          ) : (
            <button
              type="button"
              onClick={onOpenAuth}
              aria-label="Open sign in or fan signup dialog"
              className="inline-flex items-center gap-1.5 rounded-full bg-emerald-500 px-3 py-1.5 text-xs font-semibold text-slate-950 shadow-sm shadow-emerald-500/25 transition hover:bg-emerald-400 active:scale-[0.98]"
            >
              <LogIn className="h-3.5 w-3.5" aria-hidden="true" />
              <span>Sign in</span>
            </button>
          )}
        </div>

        {/* Match Selector */}
        <div
          role="tablist"
          aria-label="Select live match"
          className="flex w-full items-center gap-1.5 overflow-x-auto no-scrollbar sm:order-2 sm:w-auto"
        >
          {(matches.length > 0
            ? matches
            : [
                { id: 'demo', shortTitle: 'MUM vs CHE', status: 'live' },
                { id: 'ind-aus-t20', shortTitle: 'IND vs AUS', status: 'scheduled' },
              ]
          ).map((match) => {
            const active = match.id === selectedMatchId;
            return (
              <button
                key={match.id}
                type="button"
                role="tab"
                aria-selected={active}
                aria-label={`Switch to ${match.shortTitle || match.id}${match.status === 'live' ? ' (live)' : ''}`}
                onClick={() => onSelectMatch(match.id)}
                className={`inline-flex shrink-0 items-center gap-1.5 rounded-full border px-3 py-1 text-xs font-semibold transition ${
                  active
                    ? 'border-emerald-500/60 bg-emerald-500/15 text-emerald-200'
                    : 'border-slate-800 bg-slate-900/70 text-slate-400 hover:border-slate-700 hover:text-slate-200'
                }`}
              >
                {match.status === 'live' && (
                  <span
                    className={`h-1.5 w-1.5 rounded-full ${
                      active ? 'bg-emerald-400' : 'bg-emerald-500/70'
                    }`}
                  />
                )}
                <span>{match.shortTitle || match.id}</span>
                {match.id === 'demo' && (
                  <span className="text-[9px] uppercase tracking-wider opacity-70">demo</span>
                )}
              </button>
            );
          })}
        </div>
      </div>
    </header>
  );
}
