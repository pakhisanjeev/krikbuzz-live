package com.krikbuzz.live.integration;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.krikbuzz.live.config.AppProperties;
import com.krikbuzz.live.cricket.Teams;
import com.krikbuzz.live.model.BallRecord;
import com.krikbuzz.live.service.MatchService;
import com.krikbuzz.live.ws.MatchWebSocketHandler;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"krikbuzz.simulator.enabled=false"}
)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ContractsIntegrationTest {

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    @LocalServerPort
    private int port;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private MatchService matchService;

    @Autowired
    private MatchWebSocketHandler wsHub;

    @Autowired
    private AppProperties properties;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    private final long runId = System.currentTimeMillis();
    private final String testMatchId = "test-match-" + runId;
    private final String raceMatchId = "test-race-" + runId;
    private final String fanEmail = "fan-" + runId + "@example.com";
    private final String fanPassword = "FanPassword123!";

    private String baseUrl;
    private String wsBaseUrl;
    private String fanToken;
    private String adminToken;

    @BeforeAll
    void setupFixtures() {
        baseUrl = "http://127.0.0.1:" + port;
        wsBaseUrl = "ws://127.0.0.1:" + port;

        matchService.seedMatchIfAbsent(
                testMatchId,
                "Test Match A vs B",
                "MUM vs CHE",
                "T20",
                "Test Ground",
                "live",
                Teams.MUM,
                Teams.CHE,
                20
        );
        matchService.seedMatchIfAbsent(
                raceMatchId,
                "Race Replay Match",
                "IND vs AUS",
                "T20",
                "Test Ground",
                "live",
                Teams.IND,
                Teams.AUS,
                20
        );
    }

    @AfterAll
    void cleanupFixtures() {
        wsHub.resetSuppliers();
        jdbcTemplate.update("DELETE FROM matches WHERE id IN (?, ?)", testMatchId, raceMatchId);
        jdbcTemplate.update("DELETE FROM users WHERE email = ?", fanEmail);
    }

    @Test
    @Order(1)
    void servesFrontendAndHealthEndpoint() throws Exception {
        HttpResponse<String> htmlRes = get("/");
        assertEquals(200, htmlRes.statusCode());
        assertTrue(htmlRes.body().toLowerCase().contains("krikbuzz live"));
        assertTrue(htmlRes.body().contains("id=\"root\""), "Expected built React app root mount");

        HttpResponse<String> manifestRes = get("/manifest.webmanifest");
        assertEquals(200, manifestRes.statusCode());
        assertTrue(manifestRes.headers().firstValue("Content-Type").orElse("").contains("manifest+json"));
        assertTrue(manifestRes.body().contains("Krikbuzz Live"));

        HttpResponse<String> swRes = get("/sw.js");
        assertEquals(200, swRes.statusCode());
        assertFalse(swRes.body().trim().startsWith("<!doctype") || swRes.body().trim().startsWith("<!DOCTYPE"),
                "sw.js must not be trapped by SPA fallback");
        assertTrue(swRes.body().contains("self.addEventListener"));

        HttpResponse<String> healthRes = get("/api/health");
        assertEquals(200, healthRes.statusCode());
        Map<String, Object> body = parseJson(healthRes.body());
        assertEquals(Map.of("status", "ok"), body);
    }

    @Test
    @Order(2)
    @SuppressWarnings("unchecked")
    void handlesSignupAlwaysFanDuplicate409AndLoginForFanAndSeededAdmin() throws Exception {
        // Attempt privilege escalation with role="admin" -> MUST stay "fan"
        HttpResponse<String> signupRes = postJson(
                "/api/auth/signup",
                Map.of(
                        "email", fanEmail,
                        "password", fanPassword,
                        "name", "Test Fan",
                        "role", "admin"
                ),
                null
        );
        assertEquals(201, signupRes.statusCode());
        Map<String, Object> signupBody = parseJson(signupRes.body());
        assertInstanceOf(String.class, signupBody.get("token"));
        assertTrue(((String) signupBody.get("token")).length() > 10);
        Map<String, Object> signupUser = (Map<String, Object>) signupBody.get("user");
        assertEquals(fanEmail, signupUser.get("email"));
        assertEquals("Test Fan", signupUser.get("name"));
        assertEquals("fan", signupUser.get("role"));
        assertNotNull(signupUser.get("id"));
        assertFalse(signupUser.containsKey("password_hash"));

        // Duplicate email -> 409
        HttpResponse<String> dupRes = postJson(
                "/api/auth/signup",
                Map.of("email", fanEmail, "password", fanPassword, "name", "Dup"),
                null
        );
        assertEquals(409, dupRes.statusCode());

        // Fan login -> 200
        HttpResponse<String> fanLoginRes = postJson(
                "/api/auth/login",
                Map.of("email", fanEmail, "password", fanPassword),
                null
        );
        assertEquals(200, fanLoginRes.statusCode());
        Map<String, Object> fanLoginBody = parseJson(fanLoginRes.body());
        fanToken = (String) fanLoginBody.get("token");
        assertNotNull(fanToken);
        assertEquals("fan", ((Map<String, Object>) fanLoginBody.get("user")).get("role"));

        // Bad password -> 401
        HttpResponse<String> badLoginRes = postJson(
                "/api/auth/login",
                Map.of("email", fanEmail, "password", "WrongPassword!"),
                null
        );
        assertEquals(401, badLoginRes.statusCode());

        // Seeded admin login -> 200 with role="admin"
        HttpResponse<String> adminLoginRes = postJson(
                "/api/auth/login",
                Map.of(
                        "email", properties.getAdmin().getEmail(),
                        "password", properties.getAdmin().getPassword()
                ),
                null
        );
        assertEquals(200, adminLoginRes.statusCode());
        Map<String, Object> adminLoginBody = parseJson(adminLoginRes.body());
        adminToken = (String) adminLoginBody.get("token");
        assertNotNull(adminToken);
        assertEquals("admin", ((Map<String, Object>) adminLoginBody.get("user")).get("role"));
    }

    @Test
    @Order(3)
    @SuppressWarnings("unchecked")
    void returnsMatchesListIncludingLiveDemoMatch() throws Exception {
        HttpResponse<String> res = get("/api/matches");
        assertEquals(200, res.statusCode());
        Map<String, Object> body = parseJson(res.body());
        List<Map<String, Object>> matches = (List<Map<String, Object>>) body.get("matches");
        assertNotNull(matches);

        Map<String, Object> demo = matches.stream()
                .filter(m -> "demo".equals(m.get("id")))
                .findFirst()
                .orElse(null);
        assertNotNull(demo, "Expected 'demo' match in GET /api/matches");
        assertEquals("live", demo.get("status"));
        Map<String, Object> scoreboard = (Map<String, Object>) demo.get("scoreboard");
        assertNotNull(scoreboard);
        Map<String, Object> score = (Map<String, Object>) scoreboard.get("score");
        assertNotNull(score);
        assertInstanceOf(String.class, score.get("overs"));
    }

    @Test
    @Order(4)
    @SuppressWarnings("unchecked")
    void enforcesAdminOnlyRbacOnSimulate() throws Exception {
        // No auth -> 401
        HttpResponse<String> noAuth = postJson("/api/matches/" + testMatchId + "/simulate", null, null);
        assertEquals(401, noAuth.statusCode());

        // Invalid token -> 401
        HttpResponse<String> badAuth = postJson("/api/matches/" + testMatchId + "/simulate", null, "invalid.jwt.token");
        assertEquals(401, badAuth.statusCode());

        // Fan -> 403
        HttpResponse<String> fanAttempt = postJson("/api/matches/" + testMatchId + "/simulate", null, fanToken);
        assertEquals(403, fanAttempt.statusCode());

        // Admin -> 200 for balls 1..5
        for (int expectedSeq = 1; expectedSeq <= 5; expectedSeq++) {
            int runs = expectedSeq % 2 == 0 ? 4 : 1;
            HttpResponse<String> adminRes = postJson(
                    "/api/matches/" + testMatchId + "/simulate",
                    Map.of("outcome", Map.of("kind", "RUN", "runs", runs)),
                    adminToken
            );
            assertEquals(200, adminRes.statusCode());
            Map<String, Object> body = parseJson(adminRes.body());
            Map<String, Object> ball = (Map<String, Object>) body.get("ball");
            assertEquals(expectedSeq, ball.get("seq"));
            assertNotNull(body.get("scoreboard"));
            assertTrue(((Number) ((Map<String, Object>) ((Map<String, Object>) body.get("scoreboard")).get("score")).get("runs")).intValue() > 0);
        }

        // Missing match -> 404
        HttpResponse<String> missing = postJson("/api/matches/does-not-exist/simulate", null, adminToken);
        assertEquals(404, missing.statusCode());
    }

    @Test
    @Order(5)
    @SuppressWarnings("unchecked")
    void returnsExactBallsOrderedBySeqAscAnd400OnInvalidSince() throws Exception {
        HttpResponse<String> res = get("/api/matches/" + testMatchId + "/balls?since=2");
        assertEquals(200, res.statusCode());
        List<Map<String, Object>> balls = (List<Map<String, Object>>) parseJson(res.body()).get("balls");
        List<Integer> seqs = balls.stream().map(b -> ((Number) b.get("seq")).intValue()).toList();
        assertEquals(List.of(3, 4, 5), seqs);

        HttpResponse<String> badParam = get("/api/matches/" + testMatchId + "/balls?since=abc");
        assertEquals(400, badParam.statusCode());

        HttpResponse<String> missing = get("/api/matches/does-not-exist/balls?since=0");
        assertEquals(404, missing.statusCode());
    }

    @Test
    @Order(6)
    void replaysMissedBallsInStrictOrderBeforeLiveBallsWithZeroDuplicates() throws Exception {
        WsClient client = openWsClient(wsBaseUrl + "/ws?matchId=" + testMatchId + "&since=2");
        try {
            waitForMessages(client.messages, 3, 5000);
            assertEquals(List.of(3, 4, 5), extractSeqs(client.messages));

            for (Map<String, Object> msg : client.messages) {
                assertEquals("ball", msg.get("type"));
                assertInstanceOf(Integer.class, msg.get("seq"));
                assertNotNull(msg.get("ball"));
                assertNotNull(msg.get("scoreboard"));
            }

            for (int runs : List.of(6, 1)) {
                HttpResponse<String> sim = postJson(
                        "/api/matches/" + testMatchId + "/simulate",
                        Map.of("outcome", Map.of("kind", "RUN", "runs", runs)),
                        adminToken
                );
                assertEquals(200, sim.statusCode());
            }

            waitForMessages(client.messages, 5, 5000);
            List<Integer> seqs = extractSeqs(client.messages);
            assertEquals(List.of(3, 4, 5, 6, 7), seqs);
            assertEquals(seqs.size(), new HashSet<>(seqs).size());
        } finally {
            client.close();
        }
    }

    @Test
    @Order(7)
    void buffersLiveBallsMidReplayWithoutDropsOrDuplicates() throws Exception {
        // Seed 5 balls
        for (int i = 1; i <= 5; i++) {
            HttpResponse<String> res = postJson("/api/matches/" + raceMatchId + "/simulate", null, adminToken);
            assertEquals(200, res.statusCode());
        }

        CompletableFuture<Void> replayStarted = new CompletableFuture<>();
        wsHub.setReplaySupplier((matchId, sinceSeq) -> {
            List<BallRecord> snapshot = matchService.getBallsSince(matchId, sinceSeq);
            replayStarted.complete(null);
            try {
                Thread.sleep(250);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return snapshot;
        });

        WsClient client = openWsClient(wsBaseUrl + "/ws?matchId=" + raceMatchId + "&since=2");
        try {
            // Wait until replay DB query is actively in flight (socket MUST be in BUFFERING state)
            replayStarted.get(5, TimeUnit.SECONDS);

            // Fire balls 6 and 7 while socket is still BUFFERING
            for (int i = 6; i <= 7; i++) {
                HttpResponse<String> res = postJson("/api/matches/" + raceMatchId + "/simulate", null, adminToken);
                assertEquals(200, res.statusCode());
            }

            waitForMessages(client.messages, 5, 5000);
            assertEquals(List.of(3, 4, 5, 6, 7), extractSeqs(client.messages));

            // Fire ball 8 while socket is LIVE
            HttpResponse<String> res8 = postJson("/api/matches/" + raceMatchId + "/simulate", null, adminToken);
            assertEquals(200, res8.statusCode());

            waitForMessages(client.messages, 6, 5000);
            assertEquals(List.of(3, 4, 5, 6, 7, 8), extractSeqs(client.messages));
        } finally {
            wsHub.resetSuppliers();
            client.close();
        }
    }

    @Test
    @Order(8)
    @SuppressWarnings("unchecked")
    void fansOutLiveBallTo55ConcurrentClientsUnderOneSecond() throws Exception {
        int clientCount = 55;
        CountDownLatch allReceived = new CountDownLatch(clientCount);
        AtomicLong firstReceivedAt = new AtomicLong(0);
        AtomicLong lastReceivedAt = new AtomicLong(0);

        List<WsClient> clients = new ArrayList<>(clientCount);
        for (int i = 0; i < clientCount; i++) {
            clients.add(openWsClient(wsBaseUrl + "/ws?matchId=" + testMatchId, () -> {
                long now = System.currentTimeMillis();
                firstReceivedAt.compareAndSet(0, now);
                lastReceivedAt.accumulateAndGet(now, Math::max);
                allReceived.countDown();
            }));
        }

        try {
            // Wait for all 55 sockets to complete their latestSeq lookup against Neon and enter LIVE
            Thread.sleep(2000);

            HttpResponse<String> sim = postJson("/api/matches/" + testMatchId + "/simulate", null, adminToken);
            assertEquals(200, sim.statusCode());
            int expectedSeq = ((Number) ((Map<String, Object>) parseJson(sim.body()).get("ball")).get("seq")).intValue();

            assertTrue(allReceived.await(5, TimeUnit.SECONDS), "Not all 55 WS clients received the ball");
            long spreadMs = lastReceivedAt.get() - firstReceivedAt.get();
            assertTrue(spreadMs < 1000, "Expected 55-client fan-out spread < 1000ms, got " + spreadMs + "ms");

            for (WsClient c : clients) {
                assertEquals(1, c.messages.size());
                assertEquals("ball", c.messages.get(0).get("type"));
                assertEquals(expectedSeq, ((Number) c.messages.get(0).get("seq")).intValue());
            }
        } finally {
            for (WsClient c : clients) {
                c.close();
            }
        }
    }

    @Test
    @Order(9)
    @SuppressWarnings("unchecked")
    void serializesSimultaneousSimulateCallsWithoutSeqCollisions() throws Exception {
        int beforeSeq = matchService.getMatchLastSeq(raceMatchId);
        int parallelCalls = 6;
        ExecutorService pool = Executors.newFixedThreadPool(parallelCalls);
        List<Integer> returnedSeqs = Collections.synchronizedList(new ArrayList<>());
        try {
            CountDownLatch startGate = new CountDownLatch(1);
            List<CompletableFuture<Void>> futures = new ArrayList<>();
            for (int i = 0; i < parallelCalls; i++) {
                futures.add(CompletableFuture.runAsync(() -> {
                    try {
                        startGate.await();
                        HttpResponse<String> res = postJson("/api/matches/" + raceMatchId + "/simulate", null, adminToken);
                        assertEquals(200, res.statusCode());
                        int seq = ((Number) ((Map<String, Object>) parseJson(res.body()).get("ball")).get("seq")).intValue();
                        returnedSeqs.add(seq);
                    } catch (Exception ex) {
                        throw new RuntimeException(ex);
                    }
                }, pool));
            }
            startGate.countDown();
            CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).get(30, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }

        Collections.sort(returnedSeqs);
        List<Integer> expected = new ArrayList<>();
        for (int i = 1; i <= parallelCalls; i++) {
            expected.add(beforeSeq + i);
        }
        assertEquals(expected, returnedSeqs);
    }

    private HttpResponse<String> get(String path) throws Exception {
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + path))
                .GET()
                .build();
        return httpClient.send(req, HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> postJson(String path, Map<String, Object> body, String bearerToken) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + path));
        if (bearerToken != null) {
            builder.header("Authorization", "Bearer " + bearerToken);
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

    private List<Integer> extractSeqs(List<Map<String, Object>> messages) {
        return messages.stream().map(m -> ((Number) m.get("seq")).intValue()).toList();
    }

    private void waitForMessages(List<Map<String, Object>> messages, int count, long timeoutMs) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (messages.size() < count) {
            if (System.currentTimeMillis() > deadline) {
                fail("Timed out waiting for " + count + " WS messages (got " + messages.size() + ")");
            }
            Thread.sleep(20);
        }
    }

    private WsClient openWsClient(String url) throws Exception {
        return openWsClient(url, null);
    }

    private WsClient openWsClient(String url, Runnable onMessage) throws Exception {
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
                                Map<String, Object> parsed = objectMapper.readValue(buffer.toString(), MAP_TYPE);
                                if ("ball".equals(parsed.get("type"))) {
                                    messages.add(parsed);
                                    if (onMessage != null) {
                                        onMessage.run();
                                    }
                                }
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
