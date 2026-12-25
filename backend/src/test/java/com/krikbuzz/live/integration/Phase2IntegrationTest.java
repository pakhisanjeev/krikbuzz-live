package com.krikbuzz.live.integration;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.krikbuzz.live.ai.AiClient;
import com.krikbuzz.live.ai.MatchFactSheetService;
import com.krikbuzz.live.config.AppProperties;
import com.krikbuzz.live.cricket.Teams;
import com.krikbuzz.live.model.ModerationResult;
import com.krikbuzz.live.service.AiCommentaryService;
import com.krikbuzz.live.service.ChatRateLimiter;
import com.krikbuzz.live.service.ChatService;
import com.krikbuzz.live.service.MatchService;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"krikbuzz.simulator.enabled=false"}
)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class Phase2IntegrationTest {

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    @LocalServerPort
    private int port;

    @MockitoBean
    private AiClient aiClient;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private MatchService matchService;

    @Autowired
    private ChatRateLimiter chatRateLimiter;

    @Autowired
    private AiCommentaryService aiCommentaryService;

    @Autowired
    private AppProperties properties;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    private final long runId = System.currentTimeMillis();
    private final String matchId = "p2-match-" + runId;
    private final String summaryMatchId = "p2-sum-" + runId;
    private final String fanAEmail = "p2-fana-" + runId + "@example.com";
    private final String fanBEmail = "p2-fanb-" + runId + "@example.com";
    private final String fanCEmail = "p2-fanc-" + runId + "@example.com";
    private final String password = "FanPassword123!";

    private String baseUrl;
    private String wsBaseUrl;
    private String adminToken;
    private String fanAToken;
    private String fanBToken;
    private String fanCToken;

    @BeforeAll
    void setupFixtures() throws Exception {
        baseUrl = "http://127.0.0.1:" + port;
        wsBaseUrl = "ws://127.0.0.1:" + port;

        matchService.seedMatchIfAbsent(
                matchId, "Phase 2 Test Match", "MUM vs CHE", "T20",
                "Wankhede Stadium, Mumbai", "live", Teams.MUM, Teams.CHE, 20
        );
        matchService.seedMatchIfAbsent(
                summaryMatchId, "Phase 2 Summary Match", "IND vs AUS", "T20",
                "MCG, Melbourne", "live", Teams.IND, Teams.AUS, 1
        );

        fanAToken = signupAndGetToken(fanAEmail, "Fan Alpha");
        fanBToken = signupAndGetToken(fanBEmail, "Fan Bravo");
        fanCToken = signupAndGetToken(fanCEmail, "Fan Charlie");

        HttpResponse<String> adminLogin = postJson(
                "/api/auth/login",
                Map.of(
                        "email", properties.getAdmin().getEmail(),
                        "password", properties.getAdmin().getPassword()
                ),
                null
        );
        assertEquals(200, adminLogin.statusCode());
        adminToken = (String) parseJson(adminLogin.body()).get("token");
    }

    @BeforeEach
    @SuppressWarnings("unchecked")
    void resetAiStubs() {
        chatRateLimiter.reset();
        aiCommentaryService.resetCommentaryCooldown();
        doReturn(ModerationResult.allow()).when(aiClient).moderateMessage(anyString());
        doAnswer(inv -> {
            Map<String, Object> ctx = (Map<String, Object>) inv.getArgument(0);
            return "MOCK_AI_COMMENTARY seq=" + ctx.get("seq");
        }).when(aiClient).generateCommentary(any());
        doAnswer(inv -> {
            Map<String, Object> sheet = (Map<String, Object>) inv.getArgument(0);
            int inn = inv.getArgument(1);
            return MatchFactSheetService.buildFallbackSummary(sheet, inn);
        }).when(aiClient).generateInningsSummary(any(), anyInt());
        doAnswer(inv -> {
            Map<String, Object> sheet = (Map<String, Object>) inv.getArgument(0);
            String q = inv.getArgument(1);
            return MatchFactSheetService.buildFallbackAnswer(sheet, q);
        }).when(aiClient).askMatch(any(), anyString());
    }

    @AfterAll
    void cleanupFixtures() {
        jdbcTemplate.update("DELETE FROM matches WHERE id IN (?, ?)", matchId, summaryMatchId);
        jdbcTemplate.update("DELETE FROM users WHERE email IN (?, ?, ?)", fanAEmail, fanBEmail, fanCEmail);
    }

    @Test
    @Order(1)
    @SuppressWarnings("unchecked")
    void predictionsLockingDuplicateExactAdjacentOppositeScoringAndWsBroadcast() throws Exception {
        // Unauthenticated -> 401
        HttpResponse<String> noAuth = postJson(
                "/api/matches/" + matchId + "/predictions",
                Map.of("innings", 1, "over", 0, "bucket", "0-5"),
                null
        );
        assertEquals(401, noAuth.statusCode());

        // Invalid bucket -> 400
        HttpResponse<String> badBucket = postJson(
                "/api/matches/" + matchId + "/predictions",
                Map.of("innings", 1, "over", 0, "bucket", "100+"),
                fanAToken
        );
        assertEquals(400, badBucket.statusCode());

        // Submit predictions BEFORE over 0 begins
        assertEquals(201, postJson("/api/matches/" + matchId + "/predictions",
                Map.of("innings", 1, "over", 0, "bucket", "0-5"), fanAToken).statusCode());
        assertEquals(201, postJson("/api/matches/" + matchId + "/predictions",
                Map.of("innings", 1, "over", 0, "bucket", "6-10"), fanBToken).statusCode());
        assertEquals(201, postJson("/api/matches/" + matchId + "/predictions",
                Map.of("innings", 1, "over", 0, "bucket", "11+"), fanCToken).statusCode());

        // Duplicate prediction -> 409
        assertEquals(409, postJson("/api/matches/" + matchId + "/predictions",
                Map.of("innings", 1, "over", 0, "bucket", "6-10"), fanAToken).statusCode());

        // Also predict over 1 ("0-5" for Fan C -> will test opposite 0 pts when over 1 scores 12 runs)
        assertEquals(201, postJson("/api/matches/" + matchId + "/predictions",
                Map.of("innings", 1, "over", 1, "bucket", "0-5"), fanCToken).statusCode());

        WsClient ws = openWsClient(wsBaseUrl + "/ws?matchId=" + matchId);
        try {
            Thread.sleep(500);

            // Ball 1 of over 0 (1 run) -> over 0 is now STARTED
            assertEquals(200, postJson("/api/matches/" + matchId + "/simulate",
                    Map.of("outcome", Map.of("kind", "RUN", "runs", 1)), adminToken).statusCode());

            // Predicting started over 0 MUST return 409 (locked)
            assertEquals(409, postJson("/api/matches/" + matchId + "/predictions",
                    Map.of("innings", 1, "over", 0, "bucket", "0-5"), fanAToken).statusCode());

            // Finish over 0 with total 8 runs (1 + 2 + 1 + 4 + 0 + 0 = 8 -> bucket "6-10")
            for (int r : List.of(2, 1, 4, 0, 0)) {
                assertEquals(200, postJson("/api/matches/" + matchId + "/simulate",
                        Map.of("outcome", Map.of("kind", "RUN", "runs", r)), adminToken).statusCode());
            }

            // Wait for WS leaderboard event
            Map<String, Object> lbEvent = waitForEventType(ws.messages, "leaderboard", 5000);
            assertNotNull(lbEvent);
            List<Map<String, Object>> wsLeaderboard = (List<Map<String, Object>>) lbEvent.get("leaderboard");
            assertEquals(3, wsLeaderboard.size());
            assertEquals("Fan Bravo", wsLeaderboard.get(0).get("name"));
            assertEquals(10, ((Number) wsLeaderboard.get(0).get("points")).intValue());
            assertEquals(1, ((Number) wsLeaderboard.get(0).get("exactHits")).intValue());

            // Finish over 1 with 12 runs (six 2s -> bucket "11+"): Fan C predicted "0-5" -> opposite = 0 pts
            for (int i = 0; i < 6; i++) {
                assertEquals(200, postJson("/api/matches/" + matchId + "/simulate",
                        Map.of("outcome", Map.of("kind", "RUN", "runs", 2)), adminToken).statusCode());
            }

            HttpResponse<String> lbRes = get("/api/matches/" + matchId + "/leaderboard");
            assertEquals(200, lbRes.statusCode());
            List<Map<String, Object>> lb = (List<Map<String, Object>>) parseJson(lbRes.body()).get("leaderboard");
            assertEquals("Fan Bravo", lb.get(0).get("name"));
            assertEquals(10, ((Number) lb.get(0).get("points")).intValue());

            // Check GET /predictions/me for Fan C (3 pts for over 0 adjacent + 0 pts for over 1 opposite)
            HttpResponse<String> myPredsRes = getWithAuth("/api/matches/" + matchId + "/predictions/me", fanCToken);
            assertEquals(200, myPredsRes.statusCode());
            List<Map<String, Object>> myPreds = (List<Map<String, Object>>) parseJson(myPredsRes.body()).get("predictions");
            assertEquals(2, myPreds.size());
            assertTrue(myPreds.stream().anyMatch(p -> ((Number) p.get("overNumber")).intValue() == 1
                    && "SCORED".equals(p.get("status"))
                    && ((Number) p.get("actualRuns")).intValue() == 12
                    && ((Number) p.get("points")).intValue() == 0));
            assertTrue(myPreds.stream().anyMatch(p -> ((Number) p.get("overNumber")).intValue() == 0
                    && "SCORED".equals(p.get("status"))
                    && ((Number) p.get("actualRuns")).intValue() == 8
                    && ((Number) p.get("points")).intValue() == 3));
        } finally {
            ws.close();
        }
    }

    @Test
    @Order(2)
    @SuppressWarnings("unchecked")
    void chatRealtimeWsBroadcastModeration422AndRateLimit429() throws Exception {
        // Unauthenticated -> 401
        assertEquals(401, postJson("/api/matches/" + matchId + "/chat", Map.of("text", "Hi"), null).statusCode());

        WsClient ws = openWsClient(wsBaseUrl + "/ws?matchId=" + matchId);
        try {
            Thread.sleep(400);

            // Tier 1 abuse moderation -> 422, not saved, not broadcast
            HttpResponse<String> tier1Res = postJson(
                    "/api/matches/" + matchId + "/chat",
                    Map.of("text", "you fucking cheater"),
                    fanAToken
            );
            assertEquals(422, tier1Res.statusCode());
            Map<String, Object> tier1Body = parseJson(tier1Res.body());
            assertEquals(ChatService.MODERATION_ERROR, tier1Body.get("error"));
            assertEquals("moderation", tier1Body.get("reason"));

            // Tier 2 AI moderation -> 422, not saved, not broadcast
            doReturn(ModerationResult.block("moderation")).when(aiClient).moderateMessage("subtle harassment");
            HttpResponse<String> tier2Res = postJson(
                    "/api/matches/" + matchId + "/chat",
                    Map.of("text", "subtle harassment"),
                    fanAToken
            );
            assertEquals(422, tier2Res.statusCode());

            // Verify zero chat messages saved so far
            HttpResponse<String> emptyChat = get("/api/matches/" + matchId + "/chat?limit=50");
            assertEquals(200, emptyChat.statusCode());
            assertEquals(0, ((List<?>) parseJson(emptyChat.body()).get("messages")).size());
            assertTrue(ws.messages.stream().noneMatch(m -> "chat".equals(m.get("type"))));

            // Use fresh user (Fan B) to test 5 msg / 10s rate limit cleanly
            for (int i = 1; i <= 5; i++) {
                HttpResponse<String> ok = postJson(
                        "/api/matches/" + matchId + "/chat",
                        Map.of("text", "Go Mumbai! #" + i),
                        fanBToken
                );
                assertEquals(201, ok.statusCode(), "Expected message " + i + " to succeed");
            }

            // 6th message within 10s -> 429
            HttpResponse<String> rateLimited = postJson(
                    "/api/matches/" + matchId + "/chat",
                    Map.of("text", "Spam #6"),
                    fanBToken
            );
            assertEquals(429, rateLimited.statusCode());
            assertEquals(ChatService.RATE_LIMIT_ERROR, parseJson(rateLimited.body()).get("error"));

            // Wait for WS chat broadcast
            Map<String, Object> chatEvent = waitForEventType(ws.messages, "chat", 5000);
            assertNotNull(chatEvent);
            Map<String, Object> msg = (Map<String, Object>) chatEvent.get("message");
            assertEquals("Fan Bravo", msg.get("userName"));
            assertTrue(String.valueOf(msg.get("text")).startsWith("Go Mumbai!"));

            // Verify chronological ordering on GET /chat?limit=50
            HttpResponse<String> listRes = get("/api/matches/" + matchId + "/chat?limit=50");
            List<Map<String, Object>> msgs = (List<Map<String, Object>>) parseJson(listRes.body()).get("messages");
            assertEquals(5, msgs.size());
            assertEquals("Go Mumbai! #1", msgs.get(0).get("text"));
            assertEquals("Go Mumbai! #5", msgs.get(4).get("text"));
        } finally {
            ws.close();
        }
    }

    @Test
    @Order(3)
    @SuppressWarnings("unchecked")
    void ballBroadcastIsNonBlockingWhileAiCommentaryIsDelayed600ms() throws Exception {
        doAnswer(inv -> {
            Thread.sleep(600);
            Map<String, Object> ctx = (Map<String, Object>) inv.getArgument(0);
            return "ASYNC_DELAYED_COMMENTARY seq=" + ctx.get("seq");
        }).when(aiClient).generateCommentary(any());

        WsClient ws = openWsClient(wsBaseUrl + "/ws?matchId=" + matchId);
        try {
            Thread.sleep(400);
            AtomicLong startNs = new AtomicLong(System.nanoTime());

            HttpResponse<String> sim = postJson(
                    "/api/matches/" + matchId + "/simulate",
                    Map.of("outcome", Map.of("kind", "RUN", "runs", 6)),
                    adminToken
            );
            assertEquals(200, sim.statusCode());
            int ballSeq = ((Number) ((Map<String, Object>) parseJson(sim.body()).get("ball")).get("seq")).intValue();

            Map<String, Object> ballEvent = waitForEventType(ws.messages, "ball", 2000);
            long ballElapsedMs = (System.nanoTime() - startNs.get()) / 1_000_000L;
            assertNotNull(ballEvent);
            assertEquals(ballSeq, ((Number) ballEvent.get("seq")).intValue());
            assertTrue(ballElapsedMs < 550, "Expected raw ball frame before 600ms AI delay, took " + ballElapsedMs + "ms");

            Map<String, Object> commEvent = waitForEventMatching(
                    ws.messages,
                    m -> "commentary".equals(m.get("type")) && ((Number) m.get("seq")).intValue() == ballSeq,
                    4000
            );
            assertNotNull(commEvent);
            assertEquals("ASYNC_DELAYED_COMMENTARY seq=" + ballSeq, commEvent.get("commentary"));

            // Verify persisted in GET /api/matches/{id}/balls
            HttpResponse<String> ballsRes = get("/api/matches/" + matchId + "/balls?since=" + (ballSeq - 1));
            List<Map<String, Object>> balls = (List<Map<String, Object>>) parseJson(ballsRes.body()).get("balls");
            assertEquals(1, balls.size());
            assertEquals("ASYNC_DELAYED_COMMENTARY seq=" + ballSeq, balls.get(0).get("commentary"));
        } finally {
            ws.close();
        }
    }

    @Test
    @Order(4)
    @SuppressWarnings("unchecked")
    void generatesAndBroadcastsInningsSummaryWith3HighlightsWhenInningsEnds() throws Exception {
        WsClient ws = openWsClient(wsBaseUrl + "/ws?matchId=" + summaryMatchId);
        try {
            Thread.sleep(400);

            for (int i = 0; i < 6; i++) {
                assertEquals(200, postJson(
                        "/api/matches/" + summaryMatchId + "/simulate",
                        Map.of("outcome", Map.of("kind", "RUN", "runs", 4)),
                        adminToken
                ).statusCode());
            }

            Map<String, Object> summaryEvent = waitForEventType(ws.messages, "innings_summary", 5000);
            assertNotNull(summaryEvent);
            assertEquals(1, ((Number) summaryEvent.get("innings")).intValue());
            List<String> highlights = (List<String>) summaryEvent.get("highlights");
            assertEquals(3, highlights.size());

            // Verify persisted in GET /api/matches/{id}/summaries and GET /api/matches/{id}
            HttpResponse<String> sumRes = get("/api/matches/" + summaryMatchId + "/summaries");
            assertEquals(200, sumRes.statusCode());
            List<Map<String, Object>> summaries = (List<Map<String, Object>>) parseJson(sumRes.body()).get("summaries");
            assertEquals(1, summaries.size());
            assertEquals(3, ((List<?>) summaries.get(0).get("highlights")).size());

            HttpResponse<String> matchRes = get("/api/matches/" + summaryMatchId);
            assertEquals(200, matchRes.statusCode());
            assertEquals(1, ((List<?>) parseJson(matchRes.body()).get("summaries")).size());
        } finally {
            ws.close();
        }
    }

    @Test
    @Order(5)
    void askTheMatchReturnsGroundedFactsAndRefusesOffMatchQuestions() throws Exception {
        // Empty question -> 400
        assertEquals(400, postJson("/api/matches/" + summaryMatchId + "/ask", Map.of("question", "   "), null).statusCode());

        // Grounded score question (summaryMatchId has 6 fours = 24/0 in 1.0 overs)
        HttpResponse<String> scoreRes = postJson(
                "/api/matches/" + summaryMatchId + "/ask",
                Map.of("question", "What is the current score?"),
                null
        );
        assertEquals(200, scoreRes.statusCode());
        String scoreAns = String.valueOf(parseJson(scoreRes.body()).get("answer"));
        assertTrue(scoreAns.contains("24/0"), "Expected grounded score 24/0 in: " + scoreAns);

        // Grounded top scorer question
        HttpResponse<String> scorerRes = postJson(
                "/api/matches/" + summaryMatchId + "/ask",
                Map.of("question", "Who is the top scorer?"),
                null
        );
        assertEquals(200, scorerRes.statusCode());
        String scorerAns = String.valueOf(parseJson(scorerRes.body()).get("answer"));
        assertTrue(scorerAns.contains("Y. Jaiswal"), "Expected top scorer Y. Jaiswal in: " + scorerAns);

        // Off-match refusals
        HttpResponse<String> weatherRes = postJson(
                "/api/matches/" + summaryMatchId + "/ask",
                Map.of("question", "What is the weather in Mumbai?"),
                null
        );
        assertEquals(200, weatherRes.statusCode());
        assertEquals(MatchFactSheetService.REFUSAL_MESSAGE, parseJson(weatherRes.body()).get("answer"));

        HttpResponse<String> wcRes = postJson(
                "/api/matches/" + summaryMatchId + "/ask",
                Map.of("question", "Who won the 2011 World Cup?"),
                null
        );
        assertEquals(200, wcRes.statusCode());
        assertEquals(MatchFactSheetService.REFUSAL_MESSAGE, parseJson(wcRes.body()).get("answer"));
    }

    private String signupAndGetToken(String email, String name) throws Exception {
        HttpResponse<String> res = postJson(
                "/api/auth/signup",
                Map.of("email", email, "password", password, "name", name),
                null
        );
        assertEquals(201, res.statusCode());
        return (String) parseJson(res.body()).get("token");
    }

    private HttpResponse<String> get(String path) throws Exception {
        return httpClient.send(
                HttpRequest.newBuilder().uri(URI.create(baseUrl + path)).GET().build(),
                HttpResponse.BodyHandlers.ofString()
        );
    }

    private HttpResponse<String> getWithAuth(String path, String token) throws Exception {
        return httpClient.send(
                HttpRequest.newBuilder()
                        .uri(URI.create(baseUrl + path))
                        .header("Authorization", "Bearer " + token)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
    }

    private HttpResponse<String> postJson(String path, Map<String, Object> body, String token) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder().uri(URI.create(baseUrl + path));
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        if (body != null) {
            builder.header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)));
        } else {
            builder.POST(HttpRequest.BodyPublishers.noBody());
        }
        return httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private Map<String, Object> parseJson(String json) throws Exception {
        return objectMapper.readValue(json, MAP_TYPE);
    }

    private Map<String, Object> waitForEventType(
            List<Map<String, Object>> messages, String type, long timeoutMs
    ) throws Exception {
        return waitForEventMatching(messages, m -> type.equals(m.get("type")), timeoutMs);
    }

    private Map<String, Object> waitForEventMatching(
            List<Map<String, Object>> messages,
            java.util.function.Predicate<Map<String, Object>> predicate,
            long timeoutMs
    ) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            for (Map<String, Object> m : messages) {
                if (predicate.test(m)) {
                    return m;
                }
            }
            Thread.sleep(20);
        }
        fail("Timed out waiting for matching WS event; received types=" +
                messages.stream().map(m -> String.valueOf(m.get("type"))).toList());
        return null;
    }

    private WsClient openWsClient(String url) throws Exception {
        List<Map<String, Object>> messages = new CopyOnWriteArrayList<>();
        WebSocket ws = httpClient.newWebSocketBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .buildAsync(URI.create(url), new WebSocket.Listener() {
                    private final StringBuilder buffer = new StringBuilder();

                    @Override
                    public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
                        buffer.append(data);
                        if (last) {
                            try {
                                messages.add(objectMapper.readValue(buffer.toString(), MAP_TYPE));
                            } catch (Exception ex) {
                                throw new RuntimeException(ex);
                            } finally {
                                buffer.setLength(0);
                            }
                        }
                        webSocket.request(1);
                        return CompletableFuture.completedFuture(null);
                    }
                })
                .get(10, TimeUnit.SECONDS);
        return new WsClient(ws, messages);
    }

    private record WsClient(WebSocket ws, List<Map<String, Object>> messages) {
        void close() {
            try {
                ws.sendClose(WebSocket.NORMAL_CLOSURE, "done").get(2, TimeUnit.SECONDS);
            } catch (Exception ignored) {
                ws.abort();
            }
        }
    }
}
