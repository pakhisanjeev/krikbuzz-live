package com.krikbuzz.live.service;

import com.krikbuzz.live.config.AppProperties;
import com.krikbuzz.live.ws.MatchWebSocketHandler;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/**
 * Activity-aware background simulator for the "demo" match.
 * Delivers one ball every SIMULATOR_INTERVAL_MS (default 2500ms) ONLY when:
 *   - at least one WebSocket session is connected to the demo match, OR
 *   - a client hit /api/matches/** within the last 3 minutes (180_000ms).
 * Health check pings (/api/health) do NOT keep the simulator active.
 */
@Component
public class DemoSimulator implements SmartLifecycle {

    public static final long IDLE_TIMEOUT_MS = 180_000L;

    private static final Logger log = LoggerFactory.getLogger(DemoSimulator.class);

    private final MatchService matchService;
    private final MatchWebSocketHandler wsHub;
    private final AppProperties properties;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean inFlight = new AtomicBoolean(false);
    private final AtomicLong lastMatchActivityEpochMs = new AtomicLong(0L);
    private volatile LongSupplier clockMs = System::currentTimeMillis;

    private ScheduledExecutorService executor;

    public DemoSimulator(
            MatchService matchService,
            MatchWebSocketHandler wsHub,
            AppProperties properties
    ) {
        this.matchService = matchService;
        this.wsHub = wsHub;
        this.properties = properties;
    }

    public void recordMatchActivity() {
        lastMatchActivityEpochMs.set(clockMs.getAsLong());
    }

    public void setClockMs(LongSupplier clockMs) {
        this.clockMs = clockMs != null ? clockMs : System::currentTimeMillis;
    }

    public long getLastMatchActivityEpochMs() {
        return lastMatchActivityEpochMs.get();
    }

    public boolean shouldTick() {
        String matchId = properties.getSimulator().getMatchId();
        if (wsHub.getClientCount(matchId) > 0) {
            return true;
        }
        long lastActivity = lastMatchActivityEpochMs.get();
        if (lastActivity <= 0L) {
            return false;
        }
        return (clockMs.getAsLong() - lastActivity) <= IDLE_TIMEOUT_MS;
    }

    @Override
    public void start() {
        if (!properties.getSimulator().isEnabled()) {
            log.info("[simulator] Disabled by configuration.");
            return;
        }
        if (!running.compareAndSet(false, true)) {
            return;
        }

        long intervalMs = properties.getSimulator().getIntervalMs();
        String matchId = properties.getSimulator().getMatchId();

        executor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "demo-simulator");
            t.setDaemon(true);
            return t;
        });

        executor.scheduleAtFixedRate(this::tick, 250L, intervalMs, TimeUnit.MILLISECONDS);
        log.info("[simulator:{}] Started (activity-aware, interval={}ms, idleTimeout={}ms)",
                matchId, intervalMs, IDLE_TIMEOUT_MS);
    }

    public void tick() {
        if (!running.get() || !shouldTick() || !inFlight.compareAndSet(false, true)) {
            return;
        }
        String matchId = properties.getSimulator().getMatchId();
        try {
            matchService.deliverNextBall(matchId, null, true, (ball, match) -> wsHub.broadcastBall(ball));
        } catch (Exception ex) {
            log.error("[simulator:{}] Tick failed: {}", matchId, ex.getMessage());
        } finally {
            inFlight.set(false);
        }
    }

    @Override
    public void stop() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
        log.info("[simulator] Stopped.");
    }

    @Override
    public boolean isRunning() {
        return running.get();
    }

    @Override
    public int getPhase() {
        // Start after DatabaseSeeder (ApplicationRunner) has verified the "demo" match exists
        return Integer.MAX_VALUE - 10;
    }
}
