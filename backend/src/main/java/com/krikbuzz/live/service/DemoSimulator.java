package com.krikbuzz.live.service;

import com.krikbuzz.live.config.AppProperties;
import com.krikbuzz.live.ws.MatchWebSocketHandler;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/**
 * Always-live background simulator for the "demo" match.
 * Delivers one ball every SIMULATOR_INTERVAL_MS (default 2500ms) and loops indefinitely across cycles.
 * Can be disabled cleanly in automated tests via krikbuzz.simulator.enabled=false.
 */
@Component
public class DemoSimulator implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(DemoSimulator.class);

    private final MatchService matchService;
    private final MatchWebSocketHandler wsHub;
    private final AppProperties properties;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean inFlight = new AtomicBoolean(false);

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
        log.info("[simulator:{}] Started with interval {}ms", matchId, intervalMs);
    }

    public void tick() {
        if (!running.get() || !inFlight.compareAndSet(false, true)) {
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
