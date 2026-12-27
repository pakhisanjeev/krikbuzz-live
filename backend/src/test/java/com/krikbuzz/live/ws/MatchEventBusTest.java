package com.krikbuzz.live.ws;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.krikbuzz.live.config.AppProperties;
import com.krikbuzz.live.model.BallRecord;
import com.krikbuzz.live.service.MatchService;
import java.net.URI;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

class MatchEventBusTest {

    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();

    @Test
    void ignoresSelfOriginAndMalformedEnvelopes() throws Exception {
        AppProperties props = new AppProperties();
        MatchEventBus bus = new MatchEventBus(props, objectMapper, "instance-self");
        AtomicInteger dispatched = new AtomicInteger(0);
        bus.setRemoteEventHandler((matchId, payload) -> dispatched.incrementAndGet());

        String selfEnvelope = bus.buildEnvelope("demo", "{\"type\":\"ball\",\"seq\":12}");
        assertFalse(bus.handleIncomingEnvelope(selfEnvelope));
        assertFalse(bus.handleIncomingEnvelope(""));
        assertFalse(bus.handleIncomingEnvelope("{not-json"));
        assertFalse(bus.handleIncomingEnvelope("{\"originInstanceId\":\"other\",\"matchId\":\"demo\"}"));
        assertEquals(0, dispatched.get());
    }

    @Test
    void dispatchesRemoteEventsToLocalSessionsWithoutRepublishingAndDedupesBallSeq() throws Exception {
        AppProperties props = new AppProperties();
        MatchEventBus bus = new MatchEventBus(props, objectMapper, "instance-b");
        AtomicInteger publishCount = new AtomicInteger(0);
        bus.setCustomPublisher((channel, envelope) -> publishCount.incrementAndGet());

        MatchService matchService = mock(MatchService.class);
        when(matchService.getMatchLastSeq("demo")).thenReturn(10);

        MatchWebSocketHandler handler = new MatchWebSocketHandler(matchService, objectMapper, bus);
        List<String> received = Collections.synchronizedList(new ArrayList<>());
        WebSocketSession session = createMockSession("sess-1", "/ws?matchId=demo", received);

        handler.afterConnectionEstablished(session);
        waitUntilLive(handler, "demo", 1);

        // Give the virtual-thread replay transition a brief moment to flip BUFFERING -> LIVE
        Thread.sleep(60L);

        String remoteBallEnvelope = objectMapper.writeValueAsString(Map.of(
                "originInstanceId", "instance-a",
                "matchId", "demo",
                "payload", "{\"type\":\"ball\",\"seq\":11,\"matchId\":\"demo\"}"
        ));
        String remoteChatEnvelope = objectMapper.writeValueAsString(Map.of(
                "originInstanceId", "instance-a",
                "matchId", "demo",
                "payload", "{\"type\":\"chat\",\"matchId\":\"demo\",\"message\":{\"id\":7,\"text\":\"Six!\"}}"
        ));

        assertTrue(bus.handleIncomingEnvelope(remoteBallEnvelope));
        // Duplicate ball seq from remote must be deduplicated by the WS handler
        assertTrue(bus.handleIncomingEnvelope(remoteBallEnvelope));
        assertTrue(bus.handleIncomingEnvelope(remoteChatEnvelope));

        assertEquals(2, received.size(), "Expected 1 deduplicated ball frame + 1 chat frame");
        JsonNode first = objectMapper.readTree(received.get(0));
        JsonNode second = objectMapper.readTree(received.get(1));
        assertEquals("ball", first.get("type").asText());
        assertEquals(11, first.get("seq").asInt());
        assertEquals("chat", second.get("type").asText());
        assertEquals(0, publishCount.get(), "Remote events must never be re-published to Redis");

        handler.shutdown();
    }

    @Test
    void fallsBackGracefullyWhenRedisPublisherFails() throws Exception {
        AppProperties props = new AppProperties();
        MatchEventBus bus = new MatchEventBus(props, objectMapper, "instance-local-fallback");
        bus.setCustomPublisher((channel, envelope) -> {
            throw new RuntimeException("Redis connection refused");
        });

        MatchService matchService = mock(MatchService.class);
        when(matchService.getMatchLastSeq("demo")).thenReturn(5);

        MatchWebSocketHandler handler = new MatchWebSocketHandler(matchService, objectMapper, bus);
        List<String> received = Collections.synchronizedList(new ArrayList<>());
        WebSocketSession session = createMockSession("sess-2", "/ws?matchId=demo", received);

        handler.afterConnectionEstablished(session);
        waitUntilLive(handler, "demo", 1);
        Thread.sleep(60L);

        BallRecord ball = new BallRecord(
                6,
                "demo",
                1,
                1,
                0,
                1,
                "0.1",
                true,
                4,
                0,
                4,
                null,
                false,
                null,
                null,
                "Batter",
                "NonStriker",
                "Bowler",
                "4",
                "Cracked through covers for four",
                Map.of("runs", 4, "wickets", 0),
                OffsetDateTime.now()
        );

        int sent = assertDoesNotThrow(() -> handler.broadcastBall(ball));
        assertEquals(1, sent, "Local WS broadcast must succeed even when Redis publish fails");
        assertEquals(1, received.size());
        assertEquals(6, objectMapper.readTree(received.get(0)).get("seq").asInt());

        handler.shutdown();
    }

    @Test
    void blankAndMalformedRedisUrlStayOperationalInLocalFallback() {
        AppProperties blankProps = new AppProperties();
        MatchEventBus localBus = new MatchEventBus(blankProps, objectMapper, "inst-local");
        assertEquals(MatchEventBus.MODE_LOCAL, localBus.getMode());
        assertDoesNotThrow(() -> localBus.start());
        assertDoesNotThrow(() -> localBus.publishAsync("demo", "{\"type\":\"ball\",\"seq\":1}"));
        assertFalse(localBus.isSubscriberConnected());
        assertDoesNotThrow(() -> localBus.stop());

        AppProperties badProps = new AppProperties();
        badProps.getRedis().setUrl("redis://[invalid-host");
        MatchEventBus badBus = new MatchEventBus(badProps, objectMapper, "inst-bad");
        assertDoesNotThrow(() -> badBus.start());
        assertDoesNotThrow(() -> badBus.publishAsync("demo", "{\"type\":\"ball\",\"seq\":2}"));
        assertDoesNotThrow(() -> badBus.stop());
    }

    private static WebSocketSession createMockSession(String id, String uriPath, List<String> received) throws Exception {
        WebSocketSession session = mock(WebSocketSession.class);
        when(session.getId()).thenReturn(id);
        when(session.getUri()).thenReturn(URI.create("ws://localhost:8080" + uriPath));
        when(session.isOpen()).thenReturn(true);
        org.mockito.Mockito.doAnswer(inv -> {
            TextMessage msg = inv.getArgument(0);
            received.add(msg.getPayload());
            return null;
        }).when(session).sendMessage(org.mockito.ArgumentMatchers.any(TextMessage.class));
        return session;
    }

    private static void waitUntilLive(MatchWebSocketHandler handler, String matchId, int expected)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + 2_000L;
        while (System.currentTimeMillis() < deadline && handler.getClientCount(matchId) < expected) {
            Thread.sleep(10L);
        }
    }
}
