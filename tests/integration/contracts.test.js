import { after, before, describe, it } from 'node:test';
import assert from 'node:assert/strict';
import WebSocket from 'ws';
import { config, assertRequiredConfig } from '../../backend/src/config.js';
import { runMigrations } from '../../backend/src/db/migrate.js';
import { seedDatabase, seedMatch } from '../../backend/src/db/seed.js';
import { closePool, pool } from '../../backend/src/db/pool.js';
import { TEAMS } from '../../backend/src/cricket/teams.js';
import { getBallsSince } from '../../backend/src/services/matchService.js';
import { createServerInstance } from '../../backend/src/server.js';

function delay(ms) {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

function openWsClient(url) {
  return new Promise((resolve, reject) => {
    const ws = new WebSocket(url);
    const messages = [];

    ws.on('message', (raw) => {
      messages.push(JSON.parse(raw.toString()));
    });

    ws.once('open', () => resolve({ ws, messages }));
    ws.once('error', reject);
  });
}

async function waitForMessages(messages, count, timeoutMs = 4000) {
  const start = Date.now();
  while (messages.length < count) {
    if (Date.now() - start > timeoutMs) {
      throw new Error(`Timed out waiting for ${count} WS messages (got ${messages.length})`);
    }
    await delay(15);
  }
}

describe('Phase 1 Integration & Contract Tests', () => {
  const testRunId = Date.now();
  const testMatchId = `test-match-${testRunId}`;
  const fanEmail = `fan-${testRunId}@example.com`;
  const fanPassword = 'FanPassword123!';
  const raceMatchId = `test-race-${testRunId}`;

  let mainInstance;
  let baseUrl;
  let wsBaseUrl;
  let fanToken;
  let adminToken;

  before(async () => {
    assertRequiredConfig();
    await runMigrations();
    await seedDatabase();

    await seedMatch({
      id: testMatchId,
      title: 'Test Match A vs B',
      shortTitle: 'MUM vs CHE',
      format: 'T20',
      venue: 'Test Ground',
      status: 'live',
      teamA: TEAMS.MUM,
      teamB: TEAMS.CHE,
      oversLimit: 20,
    });

    await seedMatch({
      id: raceMatchId,
      title: 'Race Replay Match',
      shortTitle: 'IND vs AUS',
      format: 'T20',
      venue: 'Test Ground',
      status: 'live',
      teamA: TEAMS.IND,
      teamB: TEAMS.AUS,
      oversLimit: 20,
    });

    mainInstance = await createServerInstance({ startSimulator: false });
    await new Promise((resolve) => mainInstance.server.listen(0, resolve));
    const { port } = mainInstance.server.address();
    baseUrl = `http://127.0.0.1:${port}`;
    wsBaseUrl = `ws://127.0.0.1:${port}`;
  });

  after(async () => {
    if (mainInstance) {
      mainInstance.simulator.stop();
      await mainInstance.wsHub.close();
      await new Promise((resolve) => mainInstance.server.close(resolve));
    }

    await pool.query('DELETE FROM matches WHERE id = ANY($1::text[])', [[testMatchId, raceMatchId]]);
    await pool.query('DELETE FROM users WHERE email = $1', [fanEmail]);
    await closePool();
  });

  it('serves single-origin placeholder frontend and GET /api/health', async () => {
    const htmlRes = await fetch(`${baseUrl}/`);
    assert.equal(htmlRes.status, 200);
    const html = await htmlRes.text();
    assert.match(html, /Krikbuzz Live/i);

    const res = await fetch(`${baseUrl}/api/health`);
    assert.equal(res.status, 200);
    const body = await res.json();
    assert.deepEqual(body, { status: 'ok' });
  });

  it('handles signup (always role=fan), duplicate check, and login for fan & seeded admin', async () => {
    // Public signup attempts privilege escalation -> MUST still be role: "fan"
    const signupRes = await fetch(`${baseUrl}/api/auth/signup`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        email: fanEmail,
        password: fanPassword,
        name: 'Test Fan',
        role: 'admin',
      }),
    });
    assert.equal(signupRes.status, 201);
    const signupBody = await signupRes.json();
    assert.ok(typeof signupBody.token === 'string' && signupBody.token.length > 10);
    assert.equal(signupBody.user.email, fanEmail);
    assert.equal(signupBody.user.name, 'Test Fan');
    assert.equal(signupBody.user.role, 'fan');
    assert.ok(signupBody.user.id);
    assert.equal(signupBody.user.password_hash, undefined);

    // Duplicate email -> 409
    const dupRes = await fetch(`${baseUrl}/api/auth/signup`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ email: fanEmail, password: fanPassword, name: 'Dup' }),
    });
    assert.equal(dupRes.status, 409);

    // Fan login -> 200
    const fanLoginRes = await fetch(`${baseUrl}/api/auth/login`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ email: fanEmail, password: fanPassword }),
    });
    assert.equal(fanLoginRes.status, 200);
    const fanLoginBody = await fanLoginRes.json();
    assert.ok(fanLoginBody.token);
    assert.equal(fanLoginBody.user.role, 'fan');
    fanToken = fanLoginBody.token;

    // Invalid password -> 401
    const badLoginRes = await fetch(`${baseUrl}/api/auth/login`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ email: fanEmail, password: 'WrongPassword!' }),
    });
    assert.equal(badLoginRes.status, 401);

    // Seeded admin login -> 200 with role: "admin"
    const adminLoginRes = await fetch(`${baseUrl}/api/auth/login`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ email: config.adminEmail, password: config.adminPassword }),
    });
    assert.equal(adminLoginRes.status, 200);
    const adminLoginBody = await adminLoginRes.json();
    assert.ok(adminLoginBody.token);
    assert.equal(adminLoginBody.user.role, 'admin');
    adminToken = adminLoginBody.token;
  });

  it('returns matches list including always-live "demo" match with scoreboard summary', async () => {
    const res = await fetch(`${baseUrl}/api/matches`);
    assert.equal(res.status, 200);
    const body = await res.json();
    assert.ok(Array.isArray(body.matches));

    const demoMatch = body.matches.find((m) => m.id === 'demo');
    assert.ok(demoMatch, 'Expected "demo" match in GET /api/matches');
    assert.equal(demoMatch.status, 'live');
    assert.ok(demoMatch.scoreboard);
    assert.ok(demoMatch.scoreboard.score);
    assert.equal(typeof demoMatch.scoreboard.score.overs, 'string');
  });

  it('enforces admin-only RBAC on POST /api/matches/:id/simulate (401 / 403 / 200)', async () => {
    // Unauthenticated -> 401
    const noAuth = await fetch(`${baseUrl}/api/matches/${testMatchId}/simulate`, { method: 'POST' });
    assert.equal(noAuth.status, 401);

    // Fan -> 403
    const fanAttempt = await fetch(`${baseUrl}/api/matches/${testMatchId}/simulate`, {
      method: 'POST',
      headers: { Authorization: `Bearer ${fanToken}` },
    });
    assert.equal(fanAttempt.status, 403);

    // Admin -> 200
    for (let expectedSeq = 1; expectedSeq <= 5; expectedSeq += 1) {
      const adminRes = await fetch(`${baseUrl}/api/matches/${testMatchId}/simulate`, {
        method: 'POST',
        headers: {
          Authorization: `Bearer ${adminToken}`,
          'Content-Type': 'application/json',
        },
        body: JSON.stringify({ outcome: { kind: 'RUN', runs: expectedSeq % 2 === 0 ? 4 : 1 } }),
      });
      assert.equal(adminRes.status, 200);
      const body = await adminRes.json();
      assert.equal(body.ball.seq, expectedSeq);
      assert.ok(body.scoreboard);
      assert.ok(body.scoreboard.score.runs > 0);
    }

    // Nonexistent match -> 404
    const missingRes = await fetch(`${baseUrl}/api/matches/does-not-exist/simulate`, {
      method: 'POST',
      headers: { Authorization: `Bearer ${adminToken}` },
    });
    assert.equal(missingRes.status, 404);
  });

  it('returns exact missed balls ordered by seq ASC on GET /api/matches/:id/balls?since=N', async () => {
    const res = await fetch(`${baseUrl}/api/matches/${testMatchId}/balls?since=2`);
    assert.equal(res.status, 200);
    const body = await res.json();
    assert.ok(Array.isArray(body.balls));
    assert.deepEqual(
      body.balls.map((b) => b.seq),
      [3, 4, 5]
    );

    const badParam = await fetch(`${baseUrl}/api/matches/${testMatchId}/balls?since=abc`);
    assert.equal(badParam.status, 400);
  });

  it('replays missed balls in strict order before live balls with zero duplicates on WS reconnect', async () => {
    const client = await openWsClient(`${wsBaseUrl}/ws?matchId=${testMatchId}&since=2`);
    try {
      await waitForMessages(client.messages, 3);
      assert.deepEqual(
        client.messages.map((m) => m.seq),
        [3, 4, 5]
      );

      for (const msg of client.messages) {
        assert.equal(msg.type, 'ball');
        assert.ok(Number.isInteger(msg.seq));
        assert.ok(msg.ball);
        assert.ok(msg.scoreboard);
      }

      // Now trigger 2 live balls
      for (const runs of [6, 1]) {
        const res = await fetch(`${baseUrl}/api/matches/${testMatchId}/simulate`, {
          method: 'POST',
          headers: {
            Authorization: `Bearer ${adminToken}`,
            'Content-Type': 'application/json',
          },
          body: JSON.stringify({ outcome: { kind: 'RUN', runs } }),
        });
        assert.equal(res.status, 200);
      }

      await waitForMessages(client.messages, 5);
      const seqs = client.messages.map((m) => m.seq);
      assert.deepEqual(seqs, [3, 4, 5, 6, 7]);
      assert.equal(new Set(seqs).size, seqs.length);
    } finally {
      client.ws.close();
    }
  });

  it('buffers live balls arriving mid-replay (BUFFERING -> LIVE) without drops or duplicates', async () => {
    let signalReplayStarted;
    const replayStarted = new Promise((resolve) => {
      signalReplayStarted = resolve;
    });

    const raceInstance = await createServerInstance({
      startSimulator: false,
      getBallsSinceFn: async (matchId, sinceSeq) => {
        // Snapshot the rows BEFORE waiting so live balls simulated mid-delay are NOT in this DB snapshot
        const rows = await getBallsSince(matchId, sinceSeq);
        signalReplayStarted();
        await delay(200);
        return rows;
      },
    });

    await new Promise((resolve) => raceInstance.server.listen(0, resolve));
    const { port } = raceInstance.server.address();
    const raceBaseUrl = `http://127.0.0.1:${port}`;
    const raceWsBaseUrl = `ws://127.0.0.1:${port}`;

    try {
      // Seed 5 balls via API
      for (let i = 1; i <= 5; i += 1) {
        const res = await fetch(`${raceBaseUrl}/api/matches/${raceMatchId}/simulate`, {
          method: 'POST',
          headers: { Authorization: `Bearer ${adminToken}` },
        });
        assert.equal(res.status, 200);
      }

      // Connect WS asking for replay since=2
      const client = await openWsClient(`${raceWsBaseUrl}/ws?matchId=${raceMatchId}&since=2`);
      try {
        // Wait until replay DB query is actively in flight (socket MUST be in BUFFERING state)
        await replayStarted;

        // Fire balls 6 and 7 while socket is still BUFFERING
        for (let i = 6; i <= 7; i += 1) {
          const res = await fetch(`${raceBaseUrl}/api/matches/${raceMatchId}/simulate`, {
            method: 'POST',
            headers: { Authorization: `Bearer ${adminToken}` },
          });
          assert.equal(res.status, 200);
        }

        await waitForMessages(client.messages, 5);
        assert.deepEqual(
          client.messages.map((m) => m.seq),
          [3, 4, 5, 6, 7]
        );

        // Now send ball 8 while socket is LIVE
        const res8 = await fetch(`${raceBaseUrl}/api/matches/${raceMatchId}/simulate`, {
          method: 'POST',
          headers: { Authorization: `Bearer ${adminToken}` },
        });
        assert.equal(res8.status, 200);

        await waitForMessages(client.messages, 6);
        assert.deepEqual(
          client.messages.map((m) => m.seq),
          [3, 4, 5, 6, 7, 8]
        );
      } finally {
        client.ws.close();
      }
    } finally {
      await raceInstance.wsHub.close();
      await new Promise((resolve) => raceInstance.server.close(resolve));
    }
  });

  it('fans out a live ball to 55 concurrent LIVE WebSocket clients in under 1 second', async () => {
    const clientCount = 55;
    const clients = await Promise.all(
      Array.from({ length: clientCount }, () =>
        openWsClient(`${wsBaseUrl}/ws?matchId=${testMatchId}`)
      )
    );

    try {
      // Allow all 55 sockets to finish their latestSeq lookup against Neon and enter LIVE state
      await delay(1200);

      const originalBroadcast = mainInstance.wsHub.broadcastBall;
      let broadcastStartedAt = null;
      let receivedCount = 0;
      const allReceived = new Promise((resolve) => {
        for (const c of clients) {
          c.ws.once('message', () => {
            receivedCount += 1;
            if (receivedCount === clientCount) {
              resolve(Date.now());
            }
          });
        }
      });

      mainInstance.wsHub.broadcastBall = (ball) => {
        broadcastStartedAt = Date.now();
        return originalBroadcast(ball);
      };

      let ball;
      try {
        const simRes = await fetch(`${baseUrl}/api/matches/${testMatchId}/simulate`, {
          method: 'POST',
          headers: { Authorization: `Bearer ${adminToken}` },
        });
        assert.equal(simRes.status, 200);
        ({ ball } = await simRes.json());
      } finally {
        mainInstance.wsHub.broadcastBall = originalBroadcast;
      }

      const finishedAt = await allReceived;
      assert.ok(broadcastStartedAt !== null, 'Expected broadcastBall to be invoked');
      const fanOutMs = finishedAt - broadcastStartedAt;

      assert.ok(fanOutMs < 1000, `Expected WS fan-out < 1000ms, took ${fanOutMs}ms`);
      for (const c of clients) {
        assert.equal(c.messages.length, 1);
        assert.equal(c.messages[0].type, 'ball');
        assert.equal(c.messages[0].seq, ball.seq);
      }
    } finally {
      for (const c of clients) {
        c.ws.close();
      }
    }
  });
});
