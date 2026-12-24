import { useEffect, useRef, useState } from 'react';
import { loadLastSeq, saveLastSeq } from './storage.js';

/**
 * Rock-solid native WebSocket hook connecting to /ws?matchId=<id>&since=<seq>.
 * Handles all 5 Phase 2/3 message types: ball, commentary, leaderboard, chat, innings_summary.
 * Reconnects with exponential backoff and browser online/offline transitions.
 */
export function useMatchSocket(matchId, initialLastSeq = 0, handlers = {}) {
  const [status, setStatus] = useState(() =>
    typeof navigator !== 'undefined' && !navigator.onLine ? 'OFFLINE' : 'RECONNECTING'
  );

  const handlersRef = useRef(handlers);
  handlersRef.current = handlers;

  const lastSeqRef = useRef(Math.max(initialLastSeq, loadLastSeq(matchId)));
  const activeMatchRef = useRef(matchId);

  // Sync ref when matchId changes
  useEffect(() => {
    activeMatchRef.current = matchId;
    lastSeqRef.current = Math.max(initialLastSeq || 0, loadLastSeq(matchId));
  }, [matchId, initialLastSeq]);

  // Allow external REST loads to advance lastSeq safely
  const syncLastSeq = (seq) => {
    const num = Number(seq);
    if (Number.isFinite(num) && num > lastSeqRef.current) {
      lastSeqRef.current = num;
      saveLastSeq(activeMatchRef.current, num);
    }
  };

  useEffect(() => {
    if (!matchId || typeof window === 'undefined') return undefined;

    let disposed = false;
    let ws = null;
    let reconnectTimer = null;
    let attempt = 0;

    const clearTimer = () => {
      if (reconnectTimer) {
        clearTimeout(reconnectTimer);
        reconnectTimer = null;
      }
    };

    const connect = () => {
      if (disposed) return;
      clearTimer();

      if (typeof navigator !== 'undefined' && !navigator.onLine) {
        setStatus('OFFLINE');
        return;
      }

      const protocol = window.location.protocol === 'https:' ? 'wss:' : 'ws:';
      const since = Math.max(0, lastSeqRef.current || loadLastSeq(matchId));
      const url = `${protocol}//${window.location.host}/ws?matchId=${encodeURIComponent(matchId)}&since=${encodeURIComponent(since)}`;

      setStatus(attempt === 0 ? 'RECONNECTING' : 'RECONNECTING');

      try {
        ws = new WebSocket(url);
      } catch {
        scheduleReconnect();
        return;
      }

      ws.onopen = () => {
        if (disposed) {
          ws.close();
          return;
        }
        attempt = 0;
        setStatus('LIVE');
      };

      ws.onmessage = (event) => {
        if (disposed) return;
        let msg;
        try {
          msg = JSON.parse(event.data);
        } catch {
          return;
        }
        if (!msg || !msg.type) return;

        switch (msg.type) {
          case 'ball': {
            const seq = Number(msg.seq);
            if (Number.isFinite(seq) && seq > lastSeqRef.current) {
              lastSeqRef.current = seq;
              saveLastSeq(matchId, seq);
            }
            handlersRef.current.onBall?.(msg);
            break;
          }
          case 'commentary':
            handlersRef.current.onCommentary?.(msg);
            break;
          case 'leaderboard':
            handlersRef.current.onLeaderboard?.(msg);
            break;
          case 'chat':
            handlersRef.current.onChat?.(msg);
            break;
          case 'innings_summary':
            handlersRef.current.onInningsSummary?.(msg);
            break;
          default:
            break;
        }
      };

      ws.onerror = () => {
        // Error is followed by close; handle reconnect in onclose
      };

      ws.onclose = () => {
        if (disposed) return;
        if (typeof navigator !== 'undefined' && !navigator.onLine) {
          setStatus('OFFLINE');
          return;
        }
        setStatus('RECONNECTING');
        scheduleReconnect();
      };
    };

    const scheduleReconnect = () => {
      if (disposed) return;
      clearTimer();
      const delayMs = Math.min(10_000, 500 * Math.pow(2, attempt));
      attempt += 1;
      reconnectTimer = setTimeout(connect, delayMs);
    };

    const handleOnline = () => {
      attempt = 0;
      setStatus('RECONNECTING');
      connect();
    };

    const handleOffline = () => {
      clearTimer();
      setStatus('OFFLINE');
      if (ws) {
        try {
          ws.close();
        } catch {
          // ignore
        }
      }
    };

    window.addEventListener('online', handleOnline);
    window.addEventListener('offline', handleOffline);

    connect();

    return () => {
      disposed = true;
      clearTimer();
      window.removeEventListener('online', handleOnline);
      window.removeEventListener('offline', handleOffline);
      if (ws) {
        try {
          ws.close();
        } catch {
          // ignore
        }
      }
    };
  }, [matchId]);

  return { status, syncLastSeq, lastSeqRef };
}
