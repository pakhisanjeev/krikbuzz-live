import { deliverNextBall } from './matchService.js';

/**
 * Always-live background simulator for the demo match.
 * Delivers one ball every `intervalMs` (default 2500ms) and loops indefinitely across cycles.
 */
export function createMatchSimulator({ matchId = 'demo', intervalMs = 2500, onBall }) {
  let timer = null;
  let running = false;
  let inFlight = false;

  async function tick() {
    if (!running || inFlight) return;
    inFlight = true;
    try {
      await deliverNextBall(matchId, {
        onCommitted: (ball, match) => {
          if (typeof onBall === 'function') {
            onBall(ball, match);
          }
        },
      });
    } catch (err) {
      console.error(`[simulator:${matchId}] Tick failed:`, err.message);
    } finally {
      inFlight = false;
    }
  }

  function start() {
    if (running) return;
    running = true;
    timer = setInterval(() => {
      void tick();
    }, intervalMs);
    timer.unref?.();
    // Kick off first simulated ball immediately on startup without blocking listen()
    void tick();
  }

  function stop() {
    running = false;
    if (timer) {
      clearInterval(timer);
      timer = null;
    }
  }

  return {
    start,
    stop,
    tick,
    isRunning: () => running,
  };
}
