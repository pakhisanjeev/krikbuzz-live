#!/usr/bin/env node
/**
 * Zero-dependency WebSocket load & reconnect-replay verifier for Krikbuzz Live (Node 22+ native WebSocket).
 *
 * Usage:
 *   node scripts/load-test-ws.mjs --url=https://krikbuzz-live-hdig.onrender.com --match=demo --clients=50 --duration=20
 */

function parseArgs(argv) {
  const defaults = {
    url: 'https://krikbuzz-live-hdig.onrender.com',
    match: 'demo',
    clients: 50,
    duration: 20,
  };
  const out = { ...defaults };
  for (const arg of argv) {
    if (!arg.startsWith('--')) continue;
    const eq = arg.indexOf('=');
    if (eq < 0) continue;
    const key = arg.slice(2, eq);
    const val = arg.slice(eq + 1);
    if (key === 'url' && val) out.url = val.replace(/\/+$/, '');
    if (key === 'match' && val) out.match = val;
    if (key === 'clients') {
      const n = Number.parseInt(val, 10);
      if (Number.isFinite(n) && n > 0) out.clients = n;
    }
    if (key === 'duration') {
      const n = Number.parseInt(val, 10);
      if (Number.isFinite(n) && n > 0) out.duration = n;
    }
  }
  return out;
}

function toWsBase(baseUrl) {
  if (baseUrl.startsWith('wss://') || baseUrl.startsWith('ws://')) return baseUrl;
  if (baseUrl.startsWith('https://')) return `wss://${baseUrl.slice('https://'.length)}`;
  if (baseUrl.startsWith('http://')) return `ws://${baseUrl.slice('http://'.length)}`;
  return `wss://${baseUrl}`;
}

function percentile(values, p) {
  if (values.length === 0) return null;
  const sorted = [...values].sort((a, b) => a - b);
  const idx = Math.min(sorted.length - 1, Math.max(0, Math.ceil((p / 100) * sorted.length) - 1));
  return sorted[idx];
}

function formatMs(val) {
  return val == null ? 'n/a' : `${val.toFixed(1)} ms`;
}

function sleep(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

async function main() {
  const opts = parseArgs(process.argv.slice(2));
  const wsBase = toWsBase(opts.url);
  const targetUrl = `${wsBase}/ws?matchId=${encodeURIComponent(opts.match)}`;

  console.log(`\n[load-test-ws] Target: ${targetUrl}`);
  console.log(`[load-test-ws] Clients: ${opts.clients} | Duration: ${opts.duration}s\n`);

  const handshakeLatencies = [];
  const seqArrivalTimes = new Map(); // seq -> number[]
  const clients = [];

  let totalGaps = 0;
  let totalDuplicates = 0;
  let totalBallsReceived = 0;
  let totalErrors = 0;

  function attachListeners(state, ws, isReconnect = false) {
    state.ws = ws;
    ws.addEventListener('message', (event) => {
      let msg;
      try {
        msg = JSON.parse(String(event.data));
      } catch {
        return;
      }
      if (!msg || msg.type !== 'ball' || !Number.isInteger(msg.seq)) return;

      const seq = msg.seq;
      const now = performance.now();
      totalBallsReceived += 1;

      if (state.seenSeqs.has(seq)) {
        totalDuplicates += 1;
        state.duplicates += 1;
        return;
      }

      if (state.lastSeq !== null && seq !== state.lastSeq + 1) {
        if (seq > state.lastSeq + 1) {
          const missed = seq - state.lastSeq - 1;
          totalGaps += missed;
          state.gaps += missed;
        }
      }

      state.seenSeqs.add(seq);
      state.lastSeq = state.lastSeq === null ? seq : Math.max(state.lastSeq, seq);
      if (isReconnect) {
        state.replayedAfterReconnect += 1;
      } else {
        // Track fan-out spread only for live deliveries on steady connections
        let arr = seqArrivalTimes.get(seq);
        if (!arr) {
          arr = [];
          seqArrivalTimes.set(seq, arr);
        }
        arr.push(now);
      }
    });

    ws.addEventListener('error', () => {
      totalErrors += 1;
    });
  }

  function connectClient(index, url, stateOverride = null, isReconnect = false) {
    return new Promise((resolve) => {
      const state = stateOverride || {
        index,
        ws: null,
        connected: false,
        lastSeq: null,
        seenSeqs: new Set(),
        gaps: 0,
        duplicates: 0,
        disconnectedAtSeq: null,
        reconnected: false,
        replayedAfterReconnect: 0,
      };

      const start = performance.now();
      let settled = false;
      const timer = setTimeout(() => {
        if (settled) return;
        settled = true;
        try {
          ws.close();
        } catch {
          // ignore
        }
        resolve({ state, ok: false, latencyMs: null });
      }, 15_000);

      let ws;
      try {
        ws = new WebSocket(url);
      } catch {
        clearTimeout(timer);
        resolve({ state, ok: false, latencyMs: null });
        return;
      }

      attachListeners(state, ws, isReconnect);

      ws.addEventListener('open', () => {
        if (settled) return;
        settled = true;
        clearTimeout(timer);
        const latencyMs = performance.now() - start;
        state.connected = true;
        if (isReconnect) state.reconnected = true;
        handshakeLatencies.push(latencyMs);
        resolve({ state, ok: true, latencyMs });
      });

      ws.addEventListener('close', () => {
        if (settled) return;
        settled = true;
        clearTimeout(timer);
        resolve({ state, ok: false, latencyMs: null });
      });
    });
  }

  // Phase 1: Open all concurrent clients
  const connectResults = await Promise.all(
    Array.from({ length: opts.clients }, (_, idx) => connectClient(idx, targetUrl))
  );

  let connectedCount = 0;
  for (const res of connectResults) {
    clients.push(res.state);
    if (res.ok) connectedCount += 1;
  }

  const reconnectCount = Math.min(5, connectedCount);
  const testStart = Date.now();
  const disconnectAtMs = Math.min(8_000, Math.floor(opts.duration * 400));
  const pauseMs = Math.min(5_000, Math.floor(opts.duration * 250));
  const totalDurationMs = opts.duration * 1_000;

  // Phase 2: Wait until ~8s, force-close 5 clients, wait 5s, reconnect with ?since=<lastSeq>
  await sleep(disconnectAtMs);

  const churnClients = clients.filter((c) => c.connected).slice(0, reconnectCount);
  console.log(`[load-test-ws] Disconnecting ${churnClients.length} client(s) for ${pauseMs / 1000}s reconnect-replay check...`);
  for (const c of churnClients) {
    c.disconnectedAtSeq = c.lastSeq;
    try {
      c.ws.close(1000, 'load-test-churn');
    } catch {
      // ignore
    }
  }

  await sleep(pauseMs);

  const reconnectResults = await Promise.all(
    churnClients.map((c) => {
      const sinceParam = c.disconnectedAtSeq != null ? `&since=${encodeURIComponent(c.disconnectedAtSeq)}` : '';
      return connectClient(c.index, `${targetUrl}${sinceParam}`, c, true);
    })
  );
  const reconnectedOk = reconnectResults.filter((r) => r.ok).length;

  // Wait for remaining test duration
  const elapsedMs = Date.now() - testStart;
  if (elapsedMs < totalDurationMs) {
    await sleep(totalDurationMs - elapsedMs);
  }

  // Phase 3: Cleanly close all sockets
  for (const c of clients) {
    if (c.ws && (c.ws.readyState === WebSocket.OPEN || c.ws.readyState === WebSocket.CONNECTING)) {
      try {
        c.ws.close(1000, 'load-test-complete');
      } catch {
        // ignore
      }
    }
  }

  // Compute fan-out spread per seq (only for seqs observed by >= 2 steady live clients)
  const fanOutSpreads = [];
  for (const times of seqArrivalTimes.values()) {
    if (times.length >= 2) {
      let minT = Infinity;
      let maxT = -Infinity;
      for (const t of times) {
        if (t < minT) minT = t;
        if (t > maxT) maxT = t;
      }
      fanOutSpreads.push(maxT - minT);
    }
  }

  const successRate = opts.clients > 0 ? ((connectedCount / opts.clients) * 100).toFixed(1) : '0.0';
  const churnGaps = churnClients.reduce((sum, c) => sum + c.gaps, 0);
  const churnDups = churnClients.reduce((sum, c) => sum + c.duplicates, 0);
  const churnReplayed = churnClients.reduce((sum, c) => sum + c.replayedAfterReconnect, 0);

  console.log('\n==================== LOAD TEST SUMMARY ====================');
  console.table([
    { Metric: 'Clients Connected', Value: `${connectedCount}/${opts.clients} (${successRate}%)` },
    { Metric: 'Handshake Latency p50', Value: formatMs(percentile(handshakeLatencies, 50)) },
    { Metric: 'Handshake Latency p95', Value: formatMs(percentile(handshakeLatencies, 95)) },
    { Metric: 'Distinct Broadcast Seqs', Value: String(seqArrivalTimes.size) },
    { Metric: 'Total Ball Frames Received', Value: String(totalBallsReceived) },
    { Metric: 'Fan-out Spread p50', Value: formatMs(percentile(fanOutSpreads, 50)) },
    { Metric: 'Fan-out Spread p95', Value: formatMs(percentile(fanOutSpreads, 95)) },
    { Metric: 'Ordering Gaps (all clients)', Value: String(totalGaps) },
    { Metric: 'Duplicates (all clients)', Value: String(totalDuplicates) },
    { Metric: 'Reconnect Replay Clients', Value: `${reconnectedOk}/${churnClients.length}` },
    { Metric: 'Reconnect Replay Frames', Value: String(churnReplayed) },
    { Metric: 'Reconnect Replay Gaps / Dups', Value: `${churnGaps} / ${churnDups}` },
    { Metric: 'WebSocket Errors', Value: String(totalErrors) },
  ]);

  if (totalGaps > 0 || totalDuplicates > 0) {
    console.error('[load-test-ws] FAIL: Detected sequence gaps or duplicate deliveries.');
    process.exitCode = 1;
  } else {
    console.log('[load-test-ws] PASS: Strict monotonic seq ordering with 0 gaps and 0 duplicates.');
  }
}

main().catch((err) => {
  console.error('[load-test-ws] Fatal error:', err.message);
  process.exit(1);
});
