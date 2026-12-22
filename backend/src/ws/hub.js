import { WebSocket, WebSocketServer } from 'ws';
import { getBallsSince, getMatchLastSeq } from '../services/matchService.js';

const HEARTBEAT_INTERVAL_MS = 30000;

export function formatBallWsMessage(ball) {
  return {
    type: 'ball',
    seq: Number(ball.seq),
    matchId: ball.matchId,
    cycleId: Number(ball.cycleId),
    ball,
    scoreboard: ball.scoreboard,
  };
}

/**
 * Native `ws` WebSocket hub with per-socket BUFFERING -> LIVE reconnect replay state machine.
 */
export function createWsHub({
  server,
  path = '/ws',
  getBallsSinceFn = getBallsSince,
  getMatchLastSeqFn = getMatchLastSeq,
} = {}) {
  const wss = new WebSocketServer({ server, path });
  // Map<matchId, Set<ClientEntry>>
  const rooms = new Map();

  function getRoom(matchId) {
    let room = rooms.get(matchId);
    if (!room) {
      room = new Set();
      rooms.set(matchId, room);
    }
    return room;
  }

  function removeClient(entry) {
    entry.closed = true;
    entry.pendingQueue.length = 0;
    const room = rooms.get(entry.matchId);
    if (room) {
      room.delete(entry);
      if (room.size === 0) {
        rooms.delete(entry.matchId);
      }
    }
  }

  function safeSend(entry, payload) {
    if (entry.closed || entry.ws.readyState !== WebSocket.OPEN) return false;
    try {
      entry.ws.send(payload);
      return true;
    } catch {
      removeClient(entry);
      return false;
    }
  }

  /**
   * Broadcasts a committed ball to every socket subscribed to matchId.
   * Pre-serializes the JSON string ONCE per ball for fast O(N) fan-out.
   */
  function broadcastBall(ball) {
    const room = rooms.get(ball.matchId);
    if (!room || room.size === 0) return 0;

    const message = formatBallWsMessage(ball);
    const seq = message.seq;
    const serialized = JSON.stringify(message);
    let sentCount = 0;

    for (const entry of room) {
      if (entry.closed || entry.ws.readyState !== WebSocket.OPEN) continue;

      if (entry.state === 'BUFFERING') {
        entry.pendingQueue.push({ seq, serialized });
        continue;
      }

      if (seq > entry.lastSentSeq) {
        entry.lastSentSeq = seq;
        if (safeSend(entry, serialized)) {
          sentCount += 1;
        }
      }
    }

    return sentCount;
  }

  function getStats() {
    const perMatch = {};
    let total = 0;
    for (const [matchId, room] of rooms.entries()) {
      perMatch[matchId] = room.size;
      total += room.size;
    }
    return { totalClients: total, rooms: perMatch };
  }

  wss.on('connection', (ws, req) => {
    let url;
    try {
      url = new URL(req.url || '/ws', 'http://localhost');
    } catch {
      ws.close(4400, 'Invalid WebSocket URL');
      return;
    }

    const matchId = (url.searchParams.get('matchId') || 'demo').trim();
    if (!matchId) {
      ws.close(4400, 'matchId is required');
      return;
    }

    const rawSince = url.searchParams.get('since');
    const hasSinceParam = rawSince !== null && rawSince !== '';
    let sinceSeq = 0;

    if (hasSinceParam) {
      if (!/^\d+$/.test(rawSince.trim())) {
        ws.close(4400, 'since must be a non-negative integer');
        return;
      }
      sinceSeq = Number.parseInt(rawSince.trim(), 10);
    }

    // Immediately register socket in BUFFERING state before any async DB I/O.
    const entry = {
      ws,
      matchId,
      state: 'BUFFERING',
      pendingQueue: [],
      lastSentSeq: sinceSeq,
      isAlive: true,
      closed: false,
    };

    getRoom(matchId).add(entry);

    ws.on('pong', () => {
      entry.isAlive = true;
    });

    ws.on('close', () => {
      removeClient(entry);
    });

    ws.on('error', () => {
      removeClient(entry);
    });

    // Execute async replay & BUFFERING -> LIVE handoff
    (async () => {
      try {
        if (!hasSinceParam) {
          const latestSeq = await getMatchLastSeqFn(matchId);
          if (entry.closed || ws.readyState !== WebSocket.OPEN) return;
          if (latestSeq === null) {
            ws.close(4404, `Match "${matchId}" not found`);
            removeClient(entry);
            return;
          }
          entry.lastSentSeq = latestSeq;
        } else {
          const latestSeq = await getMatchLastSeqFn(matchId);
          if (entry.closed || ws.readyState !== WebSocket.OPEN) return;
          if (latestSeq === null) {
            ws.close(4404, `Match "${matchId}" not found`);
            removeClient(entry);
            return;
          }

          const missedBalls = await getBallsSinceFn(matchId, sinceSeq);
          if (entry.closed || ws.readyState !== WebSocket.OPEN) return;

          // Step 1: Send all replayed balls from DB in strict ascending seq order
          for (const ball of missedBalls) {
            const seq = Number(ball.seq);
            if (seq > entry.lastSentSeq) {
              const serialized = JSON.stringify(formatBallWsMessage(ball));
              entry.lastSentSeq = seq;
              if (!safeSend(entry, serialized)) return;
            }
          }
        }

        // Step 2: Drain any live balls buffered while the DB query was in flight
        while (entry.pendingQueue.length > 0) {
          const batch = entry.pendingQueue.splice(0, entry.pendingQueue.length);
          batch.sort((a, b) => a.seq - b.seq);
          for (const item of batch) {
            if (item.seq > entry.lastSentSeq) {
              entry.lastSentSeq = item.seq;
              if (!safeSend(entry, item.serialized)) return;
            }
          }
        }

        // Step 3: Transition atomically (synchronous in single-threaded JS) to LIVE
        if (!entry.closed && ws.readyState === WebSocket.OPEN) {
          entry.state = 'LIVE';
        }
      } catch (err) {
        console.error('[ws] Replay failed:', err.message);
        if (!entry.closed && ws.readyState === WebSocket.OPEN) {
          ws.close(1011, 'Replay failed');
        }
        removeClient(entry);
      }
    })();
  });

  const heartbeat = setInterval(() => {
    for (const room of rooms.values()) {
      for (const entry of room) {
        if (!entry.isAlive) {
          removeClient(entry);
          entry.ws.terminate();
          continue;
        }
        entry.isAlive = false;
        if (entry.ws.readyState === WebSocket.OPEN) {
          entry.ws.ping();
        }
      }
    }
  }, HEARTBEAT_INTERVAL_MS);

  heartbeat.unref?.();

  function close() {
    clearInterval(heartbeat);
    for (const room of rooms.values()) {
      for (const entry of room) {
        entry.closed = true;
        entry.ws.terminate();
      }
    }
    rooms.clear();
    return new Promise((resolve) => wss.close(resolve));
  }

  return {
    wss,
    broadcastBall,
    getStats,
    close,
  };
}
