import http from 'node:http';
import { config, assertRequiredConfig } from './config.js';
import { runMigrations } from './db/migrate.js';
import { seedDatabase } from './db/seed.js';
import { closePool } from './db/pool.js';
import { createApp } from './app.js';
import { createWsHub } from './ws/hub.js';
import { createMatchSimulator } from './services/simulator.js';

export async function createServerInstance({
  startSimulator = true,
  simulatorIntervalMs = config.simulatorIntervalMs,
  getBallsSinceFn,
  getMatchLastSeqFn,
} = {}) {
  let wsHub;
  const app = createApp({
    onBallCommitted: (ball) => {
      if (wsHub) {
        wsHub.broadcastBall(ball);
      }
    },
  });

  const server = http.createServer(app);
  wsHub = createWsHub({
    server,
    path: '/ws',
    ...(getBallsSinceFn ? { getBallsSinceFn } : {}),
    ...(getMatchLastSeqFn ? { getMatchLastSeqFn } : {}),
  });

  const simulator = createMatchSimulator({
    matchId: 'demo',
    intervalMs: simulatorIntervalMs,
    onBall: (ball) => {
      wsHub.broadcastBall(ball);
    },
  });

  if (startSimulator) {
    simulator.start();
  }

  return { app, server, wsHub, simulator };
}

async function main() {
  assertRequiredConfig();

  console.log('[boot] Running database migrations...');
  await runMigrations();

  console.log('[boot] Seeding admin user and default matches...');
  await seedDatabase();

  const { server, wsHub, simulator } = await createServerInstance({
    startSimulator: true,
    simulatorIntervalMs: config.simulatorIntervalMs,
  });

  await new Promise((resolve) => {
    server.listen(config.port, resolve);
  });

  console.log(`[boot] Krikbuzz Live listening on http://localhost:${config.port}`);
  console.log(`[boot] WebSocket endpoint ready at ws://localhost:${config.port}/ws`);
  console.log(`[boot] Demo simulator running every ${config.simulatorIntervalMs}ms`);

  let shuttingDown = false;
  async function shutdown(signal) {
    if (shuttingDown) return;
    shuttingDown = true;
    console.log(`[shutdown] Received ${signal}, closing cleanly...`);
    simulator.stop();
    await wsHub.close();
    await new Promise((resolve) => server.close(resolve));
    await closePool();
    process.exit(0);
  }

  process.on('SIGINT', () => void shutdown('SIGINT'));
  process.on('SIGTERM', () => void shutdown('SIGTERM'));
}

// Only start automatically when executed directly (not when imported by tests)
const isEntrypoint =
  process.argv[1] &&
  import.meta.url === new URL(`file:///${process.argv[1].replace(/\\/g, '/')}`).href;

if (isEntrypoint) {
  main().catch((err) => {
    console.error('[boot] Fatal startup error:', err.message);
    process.exit(1);
  });
}
