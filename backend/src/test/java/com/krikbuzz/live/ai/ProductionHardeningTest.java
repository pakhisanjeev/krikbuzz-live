package com.krikbuzz.live.ai;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.krikbuzz.live.config.AppProperties;
import com.krikbuzz.live.model.BallRecord;
import com.krikbuzz.live.service.AiCommentaryService;
import com.krikbuzz.live.service.DemoSimulator;
import com.krikbuzz.live.service.MatchService;
import com.krikbuzz.live.ws.MatchWebSocketHandler;
import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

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

    @Test
    void asyncCommentaryCallsGeminiOnlyOnHighImpactBallsWith12sCooldown() {
        AiClient aiClient = mock(AiClient.class);
        MatchFactSheetService factSheetService = mock(MatchFactSheetService.class);
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        MatchWebSocketHandler wsHub = mock(MatchWebSocketHandler.class);

        when(wsHub.getClientCount("demo")).thenReturn(2);
        when(aiClient.generateCommentary(any())).thenReturn("BIG_AI_MOMENT");
        when(factSheetService.buildFactSheet("demo")).thenReturn(Map.of(
                "battingTeam", Map.of("name", "Mumbai Strikers"),
                "score", Map.of("runs", 40, "wickets", 1, "overs", "2.0", "runRate", 20.0)
        ));
        when(aiClient.generateInningsSummary(any(), anyInt()))
                .thenReturn(List.of("H1", "H2", "H3"));

        AtomicLong clock = new AtomicLong(100_000L);
        AiCommentaryService service = new AiCommentaryService(
                aiClient, factSheetService, jdbcTemplate, new ObjectMapper(), wsHub
        );
        service.setClockMs(clock::get);

        // Routine balls (0, 1, 2, 3 mid-over) MUST skip Gemini completely
        for (int runs : List.of(0, 1, 2, 3)) {
            BallRecord routine = ballRecord(runs, runs, false, true, runs, runs == 0 ? "DOT" : "RUN");
            service.generateAndPublishCommentary(routine, true);
        }
        verify(aiClient, never()).generateCommentary(any());

        // High-impact ball (FOUR) calls Gemini
        service.generateAndPublishCommentary(ballRecord(5, 1, false, true, 4, "FOUR"), true);
        verify(aiClient, times(1)).generateCommentary(any());

        // Rapid consecutive wicket within 12s cooldown MUST skip Gemini
        clock.addAndGet(5_000L);
        service.generateAndPublishCommentary(ballRecord(6, 2, true, true, 0, "WICKET"), true);
        verify(aiClient, times(1)).generateCommentary(any());

        // End of over still within 12s cooldown MUST skip Gemini
        clock.addAndGet(6_999L);
        service.generateAndPublishCommentary(ballRecord(7, 6, false, true, 0, "DOT"), true);
        verify(aiClient, times(1)).generateCommentary(any());

        // generateInningsSummary MUST stay completely unthrottled by commentary cooldown
        service.generateAndPublishInningsSummary("demo", 1, 1);
        verify(aiClient, times(1)).generateInningsSummary(any(), eq(1));

        // Exactly 12_000ms after first AI commentary call -> next high-impact ball (end of over) invokes Gemini
        clock.addAndGet(1L);
        service.generateAndPublishCommentary(ballRecord(8, 6, false, true, 1, "RUN"), true);
        verify(aiClient, times(2)).generateCommentary(any());
    }

    private static BallRecord ballRecord(
            int seq, int ballInOver, boolean isWicket, boolean isLegal, int runsTotal, String eventTag
    ) {
        return new BallRecord(
                seq, "demo", 1, 1, 0, ballInOver, "0." + ballInOver,
                isLegal, runsTotal, 0, runsTotal, null,
                isWicket, isWicket ? "bowled" : null, isWicket ? "R. Sharma" : null,
                "R. Sharma", "I. Kishan", "D. Chahar",
                eventTag, "default", Map.of(), OffsetDateTime.now()
        );
    }
}
