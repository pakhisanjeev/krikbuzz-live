import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  MessageSquare,
  Radio,
  ShieldCheck,
  Sparkles,
  Trophy,
  WifiOff,
} from 'lucide-react';
import { api } from './lib/api.js';
import {
  clearAuth,
  loadAuth,
  loadOfflineSnapshot,
  saveAuth,
  saveOfflineSnapshot,
} from './lib/storage.js';
import {
  mergeBall,
  mergeBalls,
  mergeChatMessage,
  mergeSummary,
  patchBallCommentary,
} from './lib/matchUtils.js';
import { useMatchSocket } from './lib/useMatchSocket.js';
import { Header } from './components/Header.jsx';
import { ScoreboardCard } from './components/ScoreboardCard.jsx';
import { CommentaryTab } from './components/CommentaryTab.jsx';
import { PredictTab } from './components/PredictTab.jsx';
import { ChatTab } from './components/ChatTab.jsx';
import { AskAiTab } from './components/AskAiTab.jsx';
import { AdminTab } from './components/AdminTab.jsx';
import { AuthModal } from './components/AuthModal.jsx';

const BASE_TABS = [
  { id: 'commentary', label: 'Live Feed', icon: Radio },
  { id: 'predict', label: 'Predict', icon: Trophy },
  { id: 'chat', label: 'Chat', icon: MessageSquare },
  { id: 'ask', label: 'Ask AI', icon: Sparkles },
];

export default function App() {
  const [auth, setAuth] = useState(() => loadAuth());
  const [authModalOpen, setAuthModalOpen] = useState(false);

  const [matches, setMatches] = useState([]);
  const [selectedMatchId, setSelectedMatchId] = useState('demo');
  const [activeTab, setActiveTab] = useState('commentary');
  const [isOnline, setIsOnline] = useState(() =>
    typeof navigator !== 'undefined' ? navigator.onLine : true
  );

  // Per-match reactive state initialized immediately from offline snapshot when available
  const initialSnap = useMemo(() => loadOfflineSnapshot('demo'), []);
  const [matchDetail, setMatchDetail] = useState(initialSnap?.match || null);
  const [scoreboard, setScoreboard] = useState(initialSnap?.scoreboard || null);
  const [balls, setBalls] = useState(initialSnap?.balls || []);
  const [leaderboard, setLeaderboard] = useState(initialSnap?.leaderboard || []);
  const [summaries, setSummaries] = useState(initialSnap?.summaries || []);
  const [chatMessages, setChatMessages] = useState([]);
  const [myPredictions, setMyPredictions] = useState([]);
  const [lastSeq, setLastSeq] = useState(initialSnap?.lastSeq || 0);
  const [snapshotSavedAt, setSnapshotSavedAt] = useState(initialSnap?.savedAt || null);
  const [loadingMatch, setLoadingMatch] = useState(() => !initialSnap?.scoreboard);

  const isAdmin = auth?.user?.role === 'admin';
  const tabs = useMemo(
    () =>
      isAdmin
        ? [...BASE_TABS, { id: 'admin', label: 'Admin', icon: ShieldCheck }]
        : BASE_TABS,
    [isAdmin]
  );

  // Ensure non-admins cannot remain on the admin tab after logout
  useEffect(() => {
    if (!isAdmin && activeTab === 'admin') {
      setActiveTab('commentary');
    }
  }, [isAdmin, activeTab]);

  // Track browser online / offline transitions
  useEffect(() => {
    const onOnline = () => setIsOnline(true);
    const onOffline = () => setIsOnline(false);
    window.addEventListener('online', onOnline);
    window.addEventListener('offline', onOffline);
    return () => {
      window.removeEventListener('online', onOnline);
      window.removeEventListener('offline', onOffline);
    };
  }, []);

  const authTokenRef = useRef(auth?.token || null);
  authTokenRef.current = auth?.token || null;

  const refreshMyPredictions = useCallback(async (matchId) => {
    const token = authTokenRef.current;
    if (!token || !matchId) return;
    try {
      const res = await api.getMyPredictions(matchId, token);
      setMyPredictions(Array.isArray(res?.predictions) ? res.predictions : []);
    } catch {
      // ignore transient errors
    }
  }, []);

  // Load match list on mount & when coming back online
  useEffect(() => {
    if (!isOnline) return;
    let cancelled = false;
    api
      .listMatches()
      .then((res) => {
        if (!cancelled && Array.isArray(res?.matches)) {
          setMatches(res.matches);
        }
      })
      .catch(() => {
        // Offline fallback handled cleanly by cached snapshot
      });
    return () => {
      cancelled = true;
    };
  }, [isOnline]);

  // Hydrate selected match from offline cache immediately, then sync fresh REST state
  useEffect(() => {
    const cached = loadOfflineSnapshot(selectedMatchId);
    setMatchDetail(cached?.match || null);
    setScoreboard(cached?.scoreboard || null);
    setBalls(cached?.balls || []);
    setLeaderboard(cached?.leaderboard || []);
    setSummaries(cached?.summaries || []);
    setLastSeq(cached?.lastSeq || 0);
    setSnapshotSavedAt(cached?.savedAt || null);
    setChatMessages([]);
    setMyPredictions([]);
    setLoadingMatch(!cached?.scoreboard);

    if (!isOnline) {
      setLoadingMatch(false);
      return undefined;
    }

    let cancelled = false;
    const hydrate = async () => {
      try {
        const [detailRes, lbRes, chatRes] = await Promise.all([
          api.getMatch(selectedMatchId),
          api.getLeaderboard(selectedMatchId).catch(() => ({ leaderboard: [] })),
          api.getChat(selectedMatchId, 50).catch(() => ({ messages: [] })),
        ]);
        if (cancelled) return;

        setMatchDetail(detailRes);
        if (detailRes?.scoreboard) setScoreboard(detailRes.scoreboard);
        if (Array.isArray(detailRes?.summaries)) setSummaries(detailRes.summaries);
        if (Array.isArray(lbRes?.leaderboard)) setLeaderboard(lbRes.leaderboard);
        if (Array.isArray(chatRes?.messages)) setChatMessages(chatRes.messages);

        const remoteLastSeq = Number(detailRes?.lastSeq ?? 0);
        const sinceForRecent = Math.max(0, remoteLastSeq - 60);
        const ballsRes = await api.getBalls(selectedMatchId, sinceForRecent).catch(() => ({ balls: [] }));
        if (cancelled) return;

        const fetchedBalls = Array.isArray(ballsRes?.balls) ? ballsRes.balls : [];
        if (fetchedBalls.length > 0) {
          setBalls((prev) => mergeBalls(prev, fetchedBalls));
          const maxSeq = fetchedBalls[fetchedBalls.length - 1].seq;
          setLastSeq((prev) => Math.max(prev, maxSeq));
        } else if (remoteLastSeq > 0) {
          setLastSeq((prev) => Math.max(prev, remoteLastSeq));
        }

        if (authTokenRef.current) {
          refreshMyPredictions(selectedMatchId);
        }
      } catch {
        // Stay on cached offline snapshot when backend is unreachable
      } finally {
        if (!cancelled) {
          setLoadingMatch(false);
        }
      }
    };

    hydrate();
    return () => {
      cancelled = true;
    };
  }, [selectedMatchId, isOnline, refreshMyPredictions]);

  // Reload user predictions on login/logout
  useEffect(() => {
    if (auth?.token && isOnline) {
      refreshMyPredictions(selectedMatchId);
    } else if (!auth?.token) {
      setMyPredictions([]);
    }
  }, [auth?.token, selectedMatchId, isOnline, refreshMyPredictions]);

  // Native WebSocket connection with automatic reconnect replay
  const { status: wsStatus, syncLastSeq } = useMatchSocket(selectedMatchId, lastSeq, {
    onBall: (msg) => {
      if (msg.ball) {
        const incoming = { ...msg.ball, awaitingAi: true };
        setBalls((prev) => mergeBall(prev, incoming));
      }
      if (msg.scoreboard) {
        setScoreboard(msg.scoreboard);
      }
      if (Number.isFinite(msg.seq)) {
        setLastSeq((prev) => Math.max(prev, Number(msg.seq)));
      }
    },
    onCommentary: (msg) => {
      if (Number.isFinite(msg.seq) && typeof msg.commentary === 'string') {
        setBalls((prev) => patchBallCommentary(prev, Number(msg.seq), msg.commentary));
      }
    },
    onLeaderboard: (msg) => {
      if (Array.isArray(msg.leaderboard)) {
        setLeaderboard(msg.leaderboard);
      }
      if (authTokenRef.current) {
        refreshMyPredictions(selectedMatchId);
      }
    },
    onChat: (msg) => {
      if (msg.message) {
        setChatMessages((prev) => mergeChatMessage(prev, msg.message));
      }
    },
    onInningsSummary: (msg) => {
      if (Array.isArray(msg.highlights)) {
        setSummaries((prev) =>
          mergeSummary(prev, {
            id: `${msg.cycleId}-${msg.innings}`,
            matchId: msg.matchId,
            cycleId: msg.cycleId,
            innings: msg.innings,
            highlights: msg.highlights,
          })
        );
      }
    },
  });

  // Keep WS hook's lastSeq synchronized with REST hydration
  useEffect(() => {
    if (lastSeq > 0) {
      syncLastSeq(lastSeq);
    }
  }, [lastSeq, syncLastSeq]);

  // Persist offline PWA scorecard snapshot to localStorage per matchId
  useEffect(() => {
    if (!scoreboard && balls.length === 0) return;
    const savedAt = new Date().toISOString();
    saveOfflineSnapshot(selectedMatchId, {
      savedAt,
      match: matchDetail,
      scoreboard,
      lastSeq,
      balls,
      leaderboard,
      summaries,
    });
    setSnapshotSavedAt(savedAt);
  }, [selectedMatchId, matchDetail, scoreboard, lastSeq, balls, leaderboard, summaries]);

  const handleAuthSuccess = (payload) => {
    saveAuth(payload);
    setAuth(payload);
  };

  const handleLogout = () => {
    clearAuth();
    setAuth(null);
    setMyPredictions([]);
  };

  const handlePredictionCreated = (created) => {
    setMyPredictions((prev) => [created, ...prev.filter((p) => p.id !== created.id)]);
  };

  const handleChatSent = (saved) => {
    setChatMessages((prev) => mergeChatMessage(prev, saved));
  };

  const handleBallSimulated = (res) => {
    if (res?.ball) {
      setBalls((prev) => mergeBall(prev, { ...res.ball, awaitingAi: true }));
      setLastSeq((prev) => Math.max(prev, Number(res.ball.seq)));
    }
    if (res?.scoreboard) {
      setScoreboard(res.scoreboard);
    }
  };

  const effectiveWsStatus = !isOnline ? 'OFFLINE' : wsStatus;

  const renderPanelContent = (tabId) => {
    switch (tabId) {
      case 'commentary':
        return <CommentaryTab balls={balls} loading={loadingMatch} />;
      case 'predict':
        return (
          <PredictTab
            matchId={selectedMatchId}
            scoreboard={scoreboard}
            balls={balls}
            leaderboard={leaderboard}
            myPredictions={myPredictions}
            auth={auth}
            onPredictionCreated={handlePredictionCreated}
            onOpenAuth={() => setAuthModalOpen(true)}
          />
        );
      case 'chat':
        return (
          <ChatTab
            matchId={selectedMatchId}
            messages={chatMessages}
            auth={auth}
            onMessageSent={handleChatSent}
            onOpenAuth={() => setAuthModalOpen(true)}
          />
        );
      case 'ask':
        return <AskAiTab matchId={selectedMatchId} />;
      case 'admin':
        return isAdmin ? (
          <AdminTab
            matchId={selectedMatchId}
            token={auth.token}
            onBallSimulated={handleBallSimulated}
          />
        ) : null;
      default:
        return <CommentaryTab balls={balls} />;
    }
  };

  // On desktop (lg+), Live Feed sits permanently below Scoreboard; right column shows interactive tabs
  const desktopTabs = tabs.filter((t) => t.id !== 'commentary');
  const activeDesktopTab = activeTab === 'commentary' ? 'predict' : activeTab;

  return (
    <div className="min-h-dvh bg-[#070d17] text-slate-100">
      <Header
        matches={matches}
        selectedMatchId={selectedMatchId}
        onSelectMatch={(id) => {
          setSelectedMatchId(id);
        }}
        wsStatus={effectiveWsStatus}
        user={auth?.user || null}
        onOpenAuth={() => setAuthModalOpen(true)}
        onLogout={handleLogout}
      />

      {/* Persistent Offline Mode Banner */}
      {!isOnline && (
        <div
          role="status"
          className="border-b border-rose-500/40 bg-rose-950/80 px-3 py-2 text-center text-xs font-medium text-rose-100"
        >
          <span className="inline-flex flex-wrap items-center justify-center gap-1.5">
            <WifiOff className="h-3.5 w-3.5 shrink-0 text-rose-300" />
            <span>
              <strong>Offline Mode</strong> — Showing last synced scorecard (auto-resyncs when back online)
            </span>
            {snapshotSavedAt && (
              <span className="text-rose-300/80">
                • Last synced {new Date(snapshotSavedAt).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' })}
              </span>
            )}
          </span>
        </div>
      )}

      {/* Main Content */}
      <main className="mx-auto max-w-7xl px-3 pb-24 pt-3 sm:px-5 lg:pb-10 lg:pt-5">
        {/* Desktop Split Dashboard */}
        <div className="grid grid-cols-1 gap-4 lg:grid-cols-12 lg:items-start lg:gap-5">
          {/* Left Column: Sticky Scoreboard + Live Feed on Desktop */}
          <div className="space-y-4 lg:col-span-7">
            <div className="lg:sticky lg:top-[68px] lg:z-10">
              <ScoreboardCard
                match={matchDetail}
                scoreboard={scoreboard}
                summaries={summaries}
                loading={loadingMatch}
              />
            </div>

            {/* Mobile active tab content */}
            <div className="lg:hidden">{renderPanelContent(activeTab)}</div>

            {/* Desktop always-visible commentary feed */}
            <div className="hidden lg:block">
              <div className="mb-2.5 flex items-center justify-between">
                <h2 className="flex items-center gap-1.5 text-xs font-bold uppercase tracking-wider text-slate-400">
                  <Radio className="h-3.5 w-3.5 text-emerald-400" />
                  Live Ball-by-Ball Commentary
                </h2>
                <span className="tabular-nums text-[11px] text-slate-500">
                  {balls.length} recent deliveries
                </span>
              </div>
              <CommentaryTab balls={balls} loading={loadingMatch} />
            </div>
          </div>

          {/* Right Column (Desktop only): Tabbed Interactive Hub */}
          <aside className="hidden lg:col-span-5 lg:sticky lg:top-[68px] lg:block">
            <div
              role="tablist"
              aria-label="Match interactive tabs"
              className="mb-3 flex gap-1 rounded-2xl border border-slate-800/90 bg-[#0d1626] p-1"
            >
              {desktopTabs.map((tab) => {
                const Icon = tab.icon;
                const active = activeDesktopTab === tab.id;
                return (
                  <button
                    key={tab.id}
                    type="button"
                    role="tab"
                    aria-selected={active}
                    aria-label={tab.label}
                    onClick={() => setActiveTab(tab.id)}
                    className={`flex flex-1 items-center justify-center gap-1.5 rounded-xl py-2 text-xs font-semibold transition ${
                      active
                        ? tab.id === 'admin'
                          ? 'bg-amber-400 text-slate-950'
                          : 'bg-emerald-500 text-slate-950'
                        : 'text-slate-400 hover:bg-slate-800/60 hover:text-slate-100'
                    }`}
                  >
                    <Icon className="h-3.5 w-3.5" />
                    <span>{tab.label}</span>
                  </button>
                );
              })}
            </div>
            {renderPanelContent(activeDesktopTab)}
          </aside>
        </div>
      </main>

      {/* Mobile Bottom Navigation Bar */}
      <nav
        aria-label="Primary navigation"
        className="fixed inset-x-0 bottom-0 z-30 border-t border-slate-800/90 bg-[#070d17]/95 pb-[env(safe-area-inset-bottom)] backdrop-blur-md lg:hidden"
      >
        <div
          role="tablist"
          aria-label="Match views"
          className="mx-auto grid max-w-lg"
          style={{ gridTemplateColumns: `repeat(${tabs.length}, minmax(0, 1fr))` }}
        >
          {tabs.map((tab) => {
            const Icon = tab.icon;
            const active = activeTab === tab.id;
            return (
              <button
                key={tab.id}
                type="button"
                role="tab"
                aria-selected={active}
                aria-label={tab.label}
                onClick={() => setActiveTab(tab.id)}
                className={`flex flex-col items-center justify-center gap-0.5 py-2.5 text-[10px] font-semibold transition ${
                  active
                    ? tab.id === 'admin'
                      ? 'text-amber-300'
                      : 'text-emerald-400'
                    : 'text-slate-400 hover:text-slate-200'
                }`}
              >
                <Icon className={`h-4 w-4 ${active ? 'scale-110' : ''} transition-transform`} />
                <span>{tab.label}</span>
              </button>
            );
          })}
        </div>
      </nav>

      <AuthModal
        open={authModalOpen}
        onClose={() => setAuthModalOpen(false)}
        onAuthSuccess={handleAuthSuccess}
      />
    </div>
  );
}
