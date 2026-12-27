#!/usr/bin/env node
/**
 * Zero-dependency Redis Pub/Sub multi-instance verifier for Krikbuzz Live (Node 22+ native WebSocket).
 * Connects client A to backend-1 (leader simulator) and client B to backend-2 (follower via Redis Pub/Sub)
 * and verifies both receive identical strictly increasing seq balls within < 1000ms with 0 gaps/duplicates.
 *
 * Usage:
 *   node scripts/verify-scale-pubsub.mjs
 *   node scripts/verify-scale-pubsub.mjs --url1=ws://localhost:8081 --url2=ws://localhost:8082 --match=demo --balls=4 --timeout=25
 */

function parseArgs(argv) {
  const out = {
    url1: 'ws://localhost:8081',
    url2: 'ws://localhost:8082',
    match: 'demo',
    balls: 4,
    timeout: 25,
    maxDeltaMs: 1000,
  };
  for (const arg of argv) {
    if (!arg.startsWith('--')) continue;
    const eq = arg.indexOf('=');
    if (eq < 0) continue;
    const key = arg.slice(2, eq);
    const val = arg.slice(eq + 1);
    if (key === 'url1' && val) out.url1 = val.replace(/\/+$/, '');
    if (key === 'url2' && val) out.url2 = val.replace(/\/+$/, '');
    if (key === 'match' && val) out.match = val;
    if (key === 'balls') {
      const n = Number.parseInt(val, 10);
      if (Number.isFinite(n) && n > 0) out.balls = n;
    }
    if (key === 'timeout') {
      const n = Number.parseInt(val, 10);
      if (Number.isFinite(n) && n > 0) out.timeout = n;
    }
    if (key === 'max-delta-ms') {
      const n = Number.parseInt(val, 10);
      if (Number.isFinite(n) && n > 0) out.maxDeltaMs = n;
    }
  }
  return out;
}

function toWsBase(baseUrl) {
  if (baseUrl.startsWith('wss://') || baseUrl.startsWith('ws://')) return baseUrl;
  if (baseUrl.startsWith('https://')) return `wss://${baseUrl.slice('https://'.length)}`;
  if (baseUrl.startsWith('http://')) return `ws://${baseUrl.slice('http://'.length)}`;
  return `ws://${baseUrl}`;
}

function createTracker(label) {
  return {
    label,
    ws: null,
    connected: false,
    seqs: [],
    times: new Map(), // seq -> perf timestamp (ms)
    seen: new Set(),
    gaps: 0,
    duplicates: 0,
    errors: 0,
    lastSeq: null,
  };
}

function connectTracker(tracker, wsUrl) {
  return new Promise((resolve, reject) => {
    const ws = new WebSocket(wsUrl);
    tracker.ws = ws;
    let settled = false;

    const timer = setTimeout(() => {
      if (settled) return;
      settled = true;
      try {
        ws.close();
      } catch {
        // ignore
      }
      reject(new Error(`${tracker.label} connection timeout (${wsUrl})`));
    }, 10_000);

    ws.addEventListener('open', () => {
      if (settled) return;
      settled = true;
      clearTimeout(timer);
      tracker.connected = true;
      resolve();
    });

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

      if (tracker.seen.has(seq)) {
        tracker.duplicates += 1;
        return;
      }
      if (tracker.lastSeq !== null && seq > tracker.lastSeq + 1) {
        tracker.gaps += seq - tracker.lastSeq - 1;
      }
      tracker.seen.add(seq);
      tracker.seqs.push(seq);
      tracker.times.set(seq, now);
      tracker.lastSeq = tracker.lastSeq === null ? seq : Math.max(tracker.lastSeq, seq);
    });

    ws.addEventListener('error', () => {
      tracker.errors += 1;
      if (!settled) {
        settled = true;
        clearTimeout(timer);
        reject(new Error(`${tracker.label} WebSocket error (${wsUrl})`));
      }
    });

    ws.addEventListener('close', () => {
      if (!settled) {
        settled = true;
        clearTimeout(timer);
        reject(new Error(`${tracker.label} closed before opening (${wsUrl})`));
      }
    });
  });
}

function closeQuietly(tracker) {
  if (tracker.ws && (tracker.ws.readyState === WebSocket.OPEN || tracker.ws.readyState === WebSocket.CONNECTING)) {
    try {
      tracker.ws.close(1000, 'verify-complete');
    } catch {
      // ignore
    }
  }
}

async function main() {
  const opts = parseArgs(process.argv.slice(2));
  const target1 = `${toWsBase(opts.url1)}/ws?matchId=${encodeURIComponent(opts.match)}`;
  const target2 = `${toWsBase(opts.url2)}/ws?matchId=${encodeURIComponent(opts.match)}`;

  const client1 = createTracker('backend-1');
  const client2 = createTracker('backend-2');

  console.log(`\n[verify-scale] Client A: ${target1}`);
  console.log(`[verify-scale] Client B: ${target2}`);
  console.log(`[verify-scale] Waiting for ${opts.balls} matching ball(s) (timeout ${opts.timeout}s, max delta ${opts.maxDeltaMs}ms)...\n`);

  await Promise.all([
    connectTracker(client1, target1),
    connectTracker(client2, target2),
  ]);

  const deadline = Date.now() + opts.timeout * 1000;
  let commonSeqs = [];

  while (Date.now() < deadline) {
    commonSeqs = client1.seqs.filter((seq) => client2.seen.has(seq));
    if (commonSeqs.length >= opts.balls) {
      break;
    }
    await new Promise((resolve) => setTimeout(resolve, 150));
  }

  closeQuietly(client1);
  closeQuietly(client2);

  commonSeqs = client1.seqs.filter((seq) => client2.seen.has(seq)).sort((a, b) => a - b);
  const deltas = commonSeqs.map((seq) => Math.abs(client2.times.get(seq) - client1.times.get(seq)));
  const maxDelta = deltas.length > 0 ? Math.max(...deltas) : null;
  const avgDelta = deltas.length > 0 ? deltas.reduce((a, b) => a + b, 0) / deltas.length : null;

  const totalGaps = client1.gaps + client2.gaps;
  const totalDups = client1.duplicates + client2.duplicates;
  const totalErrors = client1.errors + client2.errors;

  const checks = [
    { name: 'common_balls', ok: commonSeqs.length >= opts.balls, value: `${commonSeqs.length}/${opts.balls} (${commonSeqs.join(', ') || 'none'})` },
    { name: 'monotonic_no_gaps', ok: totalGaps === 0, value: `${totalGaps} gaps (A=${client1.gaps}, B=${client2.gaps})` },
    { name: 'no_duplicates', ok: totalDups === 0, value: `${totalDups} dups (A=${client1.duplicates}, B=${client2.duplicates})` },
    {
      name: 'latency_under_budget',
      ok: maxDelta !== null && maxDelta < opts.maxDeltaMs,
      value: maxDelta === null ? 'n/a' : `avg ${avgDelta.toFixed(1)} ms | max ${maxDelta.toFixed(1)} ms (limit ${opts.maxDeltaMs} ms)`,
    },
    { name: 'no_ws_errors', ok: totalErrors === 0, value: String(totalErrors) },
  ];

  console.log('================= REDIS PUB/SUB SCALE VERIFY =================');
  console.table(checks.map((c) => ({ Check: c.name, Status: c.ok ? 'PASS' : 'FAIL', Detail: c.value })));

  const failed = checks.filter((c) => !c.ok);
  if (failed.length > 0) {
    console.error(`[verify-scale] FAIL: ${failed.map((f) => f.name).join(', ')}`);
    process.exitCode = 1;
  } else {
    console.log('[verify-scale] PASS: backend-1 and backend-2 stayed in lockstep via Redis Pub/Sub.');
  }
}

main().catch((err) => {
  console.error('[verify-scale] Fatal error:', err.message);
  process.exit(1);
});
