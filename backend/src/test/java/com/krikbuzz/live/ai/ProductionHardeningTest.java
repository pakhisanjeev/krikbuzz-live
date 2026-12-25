package com.krikbuzz.live.ai;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.krikbuzz.live.config.AppProperties;
import com.krikbuzz.live.service.DemoSimulator;
import com.krikbuzz.live.service.MatchService;
import com.krikbuzz.live.ws.MatchWebSocketHandler;
import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class ProductionHardeningTest {

    @Test
    void demoSimulatorSkipsTicksWhenIdleAndRunsOnlyWithWsOrRecentActivity() {
        MatchService matchService = mock(MatchService.class);
        MatchWebSocketHandler wsHub = mock(MatchWebSocketHandler.class);
        AppProperties props = new AppProperties();
        props.getSimulator().setEnabled(true);
        props.getSimulator().setMatchId("demo");

        AtomicLong clock = new AtomicLong(1_000_000L);
        DemoSimulator simulator = new DemoSimulator(matchService, wsHub, props);
        simulator.setClockMs(clock::get);

        // Idle: no WS clients and no /api/matches/** activity yet
        when(wsHub.getClientCount("demo")).thenReturn(0);
        assertFalse(simulator.shouldTick());

        // /api/matches/** activity activates simulator for 3 minutes
        simulator.recordMatchActivity();
        assertTrue(simulator.shouldTick());

        // Just before 3-minute boundary -> still active
        clock.addAndGet(DemoSimulator.IDLE_TIMEOUT_MS);
        assertTrue(simulator.shouldTick());

        // 1ms past 3 minutes -> idle again
        clock.addAndGet(1L);
        assertFalse(simulator.shouldTick());

        // Active WS client on demo keeps simulator ticking even long after HTTP activity expired
        when(wsHub.getClientCount("demo")).thenReturn(1);
        assertTrue(simulator.shouldTick());
    }

    @Test
    void geminiClientUsesFlashLiteDefaultOmitsPenaltiesAndTripsCircuitBreaker() throws Exception {
        AppProperties props = new AppProperties();
        assertEquals("gemini-3.5-flash-lite", props.getAi().getModel());
        props.getAi().setApiKey("  test-secret-key  ");
        props.getAi().setModel("  gemini-3.5-flash-lite  ");
        assertEquals("test-secret-key", props.getAi().getApiKey());
        assertEquals("gemini-3.5-flash-lite", props.getAi().getModel());

        AtomicInteger httpHits = new AtomicInteger(0);
        AtomicInteger responseStatus = new AtomicInteger(500);
        AtomicReference<String> lastBody = new AtomicReference<>("");

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            httpHits.incrementAndGet();
            lastBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            int status = responseStatus.get();
            byte[] resp = status == 200
                    ? "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"Crisp boundary shot!\"}]}}]}"
                            .getBytes(StandardCharsets.UTF_8)
                    : "{\"error\":\"upstream overload\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, resp.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(resp);
            }
        });
        server.start();

        try {
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort() + "/";
            AtomicLong clock = new AtomicLong(5_000_000L);
            GeminiAiClient client = new GeminiAiClient(props, new ObjectMapper(), baseUrl, clock::get);

            Map<String, Object> ctx = Map.of(
                    "batter", "R. Sharma",
                    "bowler", "D. Chahar",
                    "overDisplay", "0.1",
                    "eventTag", "FOUR",
                    "runsTotal", 4
            );

            // 3 consecutive upstream 500s -> open circuit for 30s
            for (int i = 0; i < 3; i++) {
                String out = client.generateCommentary(ctx);
                assertTrue(out.contains("FOUR"));
            }
            assertEquals(3, httpHits.get());
            assertTrue(client.isCircuitOpen());

            // Verify unsupported penalty fields are NOT present in request payload
            assertFalse(lastBody.get().contains("frequencyPenalty"));
            assertFalse(lastBody.get().contains("presencePenalty"));

            // 4th call while circuit is open MUST NOT hit HTTP upstream
            String duringOpen = client.generateCommentary(ctx);
            assertTrue(duringOpen.contains("FOUR"));
            assertEquals(3, httpHits.get());

            // Advance clock past 30s -> half-open probe succeeds and closes circuit
            clock.addAndGet(GeminiAiClient.CIRCUIT_OPEN_DURATION_MS);
            assertFalse(client.isCircuitOpen());
            responseStatus.set(200);

            String recovered = client.generateCommentary(ctx);
            assertEquals("Crisp boundary shot!", recovered);
            assertEquals(4, httpHits.get());
            assertEquals(0, client.getConsecutiveFailures());
            assertFalse(client.isCircuitOpen());
        } finally {
            server.stop(0);
        }
    }
}
