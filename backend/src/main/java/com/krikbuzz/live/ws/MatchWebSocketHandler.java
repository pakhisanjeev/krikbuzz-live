package com.krikbuzz.live.ws;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.krikbuzz.live.model.BallRecord;
import com.krikbuzz.live.model.ChatMessageRecord;
import com.krikbuzz.live.model.LeaderboardEntry;
import com.krikbuzz.live.service.MatchService;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;
import org.springframework.web.socket.handler.TextWebSocketHandler;

/**
 * Native WebSocket hub at /ws (no STOMP, no SockJS) implementing a strict per-socket
 * BUFFERING -> LIVE reconnect replay state machine with thread-safe ConcurrentWebSocketSessionDecorator
 * and single pre-serialized JSON fan-out.
 */
@Component
public class MatchWebSocketHandler extends TextWebSocketHandler {

    private static final Logger log = LoggerFactory.getLogger(MatchWebSocketHandler.class);
    private static final Pattern NON_NEG_INT = Pattern.compile("^\\d+$");
    private static final int SEND_TIME_LIMIT_MS = 5_000;
    private static final int BUFFER_SIZE_LIMIT_BYTES = 512 * 1024;

    private enum ClientState {
        BUFFERING,
        LIVE
    }

    private record PendingBall(int seq, TextMessage message) {}

    private static final class ClientEntry {
        final WebSocketSession session;
        final String matchId;
        final Object stateLock = new Object();
        final List<PendingBall> pendingQueue = new ArrayList<>();
        ClientState state = ClientState.BUFFERING;
        int lastSentSeq;
        volatile boolean closed = false;

        ClientEntry(WebSocketSession session, String matchId, int initialLastSentSeq) {
            this.session = session;
            this.matchId = matchId;
            this.lastSentSeq = initialLastSentSeq;
        }
    }

    private final MatchService matchService;
    private final ObjectMapper objectMapper;
    private final MatchEventBus eventBus;
    private final ConcurrentHashMap<String, Set<ClientEntry>> rooms = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, ClientEntry> sessionIndex = new ConcurrentHashMap<>();
    private final ExecutorService replayExecutor = Executors.newVirtualThreadPerTaskExecutor();

    // Test hooks allow injecting artificial DB replay delay without touching production behavior
    private volatile BiFunction<String, Integer, List<BallRecord>> replaySupplier;
    private volatile Function<String, Integer> lastSeqSupplier;

    public MatchWebSocketHandler(MatchService matchService, ObjectMapper objectMapper, MatchEventBus eventBus) {
        this.matchService = matchService;
        this.objectMapper = objectMapper;
        this.eventBus = eventBus;
        this.replaySupplier = matchService::getBallsSince;
        this.lastSeqSupplier = matchService::getMatchLastSeq;
        this.eventBus.setRemoteEventHandler(this::handleRemoteEvent);
    }

    public void setReplaySupplier(BiFunction<String, Integer, List<BallRecord>> replaySupplier) {
        this.replaySupplier = replaySupplier != null ? replaySupplier : matchService::getBallsSince;
    }

    public void setLastSeqSupplier(Function<String, Integer> lastSeqSupplier) {
        this.lastSeqSupplier = lastSeqSupplier != null ? lastSeqSupplier : matchService::getMatchLastSeq;
    }

    public void resetSuppliers() {
        this.replaySupplier = matchService::getBallsSince;
        this.lastSeqSupplier = matchService::getMatchLastSeq;
    }

    public static Map<String, Object> formatBallWsMessage(BallRecord ball) {
        Map<String, Object> msg = new LinkedHashMap<>();
        msg.put("type", "ball");
        msg.put("seq", ball.seq());
        msg.put("matchId", ball.matchId());
        msg.put("cycleId", ball.cycleId());
        msg.put("ball", ball);
        msg.put("scoreboard", ball.scoreboard());
        return msg;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession rawSession) throws Exception {
        WebSocketSession session = new ConcurrentWebSocketSessionDecorator(
                rawSession,
                SEND_TIME_LIMIT_MS,
                BUFFER_SIZE_LIMIT_BYTES,
                ConcurrentWebSocketSessionDecorator.OverflowStrategy.TERMINATE
        );

        URI uri = rawSession.getUri();
        Map<String, String> params = parseQueryParams(uri != null ? uri.getRawQuery() : null);

        String matchId = params.getOrDefault("matchId", "demo").trim();
        if (matchId.isEmpty()) {
            safeClose(session, new CloseStatus(4400, "matchId is required"));
            return;
        }

        String rawSince = params.get("since");
        boolean hasSince = rawSince != null && !rawSince.isBlank();
        int sinceSeq = 0;
        if (hasSince) {
            String trimmed = rawSince.trim();
            if (!NON_NEG_INT.matcher(trimmed).matches()) {
                safeClose(session, new CloseStatus(4400, "since must be a non-negative integer"));
                return;
            }
            sinceSeq = Integer.parseInt(trimmed);
        }

        // Step 1: Register socket immediately in BUFFERING state BEFORE any DB query
        ClientEntry entry = new ClientEntry(session, matchId, sinceSeq);
        sessionIndex.put(rawSession.getId(), entry);
        rooms.computeIfAbsent(matchId, k -> ConcurrentHashMap.newKeySet()).add(entry);

        final int requestedSince = sinceSeq;
        replayExecutor.submit(() -> runReplayAndTransition(entry, hasSince, requestedSince));
    }

    private void runReplayAndTransition(ClientEntry entry, boolean hasSince, int sinceSeq) {
        try {
            Integer latestSeq = lastSeqSupplier.apply(entry.matchId);
            if (entry.closed || !entry.session.isOpen()) {
                removeClient(entry);
                return;
            }
            if (latestSeq == null) {
                safeClose(entry.session, new CloseStatus(4404, "Match \"" + entry.matchId + "\" not found"));
                removeClient(entry);
                return;
            }

            if (!hasSince) {
                synchronized (entry.stateLock) {
                    entry.lastSentSeq = latestSeq;
                }
            } else {
                List<BallRecord> missedBalls = replaySupplier.apply(entry.matchId, sinceSeq);
                if (entry.closed || !entry.session.isOpen()) {
                    removeClient(entry);
                    return;
                }

                // Step 2: Send replayed balls from DB in strict ascending seq order
                for (BallRecord ball : missedBalls) {
                    int seq = ball.seq();
                    TextMessage msg = serializeBall(ball);
                    synchronized (entry.stateLock) {
                        if (entry.closed) {
                            return;
                        }
                        if (seq > entry.lastSentSeq) {
                            entry.lastSentSeq = seq;
                            if (!sendMessageSafely(entry, msg)) {
                                return;
                            }
                        }
                    }
                }
            }

            // Step 3: Drain pendingQueue synchronously and transition BUFFERING -> LIVE with zero gap/dup
            while (true) {
                synchronized (entry.stateLock) {
                    if (entry.closed || !entry.session.isOpen()) {
                        removeClient(entry);
                        return;
                    }
                    if (entry.pendingQueue.isEmpty()) {
                        entry.state = ClientState.LIVE;
                        return;
                    }
                    List<PendingBall> batch = new ArrayList<>(entry.pendingQueue);
                    entry.pendingQueue.clear();
                    batch.sort(Comparator.comparingInt(PendingBall::seq));
                    for (PendingBall item : batch) {
                        if (item.seq() > entry.lastSentSeq) {
                            entry.lastSentSeq = item.seq();
                            if (!sendMessageSafely(entry, item.message())) {
                                return;
                            }
                        }
                    }
                    if (entry.pendingQueue.isEmpty()) {
                        entry.state = ClientState.LIVE;
                        return;
                    }
                }
            }
        } catch (Exception ex) {
            log.error("[ws] Replay failed for match {}: {}", entry.matchId, ex.getMessage());
            safeClose(entry.session, CloseStatus.SERVER_ERROR.withReason("Replay failed"));
            removeClient(entry);
        }
    }

    /**
     * Pre-serializes the JSON payload ONCE per ball, fans out immediately to local sessions,
     * and publishes asynchronously to Redis Pub/Sub (when configured) so peer instances fan out too.
     */
    public int broadcastBall(BallRecord ball) {
        String rawJson = toJsonString(formatBallWsMessage(ball));
        int sentCount = fanOutLocalBall(ball.matchId(), ball.seq(), new TextMessage(rawJson));
        eventBus.publishAsync(ball.matchId(), rawJson);
        return sentCount;
    }

    /**
     * Fans out a remote event received from Redis Pub/Sub strictly to local sessions
     * (never re-publishes to Redis). Ball events flow through the BUFFERING -> LIVE state machine.
     */
    public int handleRemoteEvent(String matchId, String rawPayloadJson) {
        if (matchId == null || rawPayloadJson == null || rawPayloadJson.isBlank()) {
            return 0;
        }
        try {
            JsonNode root = objectMapper.readTree(rawPayloadJson);
            String type = root.path("type").asText("");
            if ("ball".equals(type) && root.hasNonNull("seq") && root.get("seq").isNumber()) {
                int seq = root.get("seq").asInt();
                return fanOutLocalBall(matchId, seq, new TextMessage(rawPayloadJson));
            }
            return fanOutLocalEvent(matchId, new TextMessage(rawPayloadJson));
        } catch (Exception ex) {
            log.warn("[ws] Failed to dispatch remote event for match={}: {}", matchId, ex.getMessage());
            return 0;
        }
    }

    private int fanOutLocalBall(String matchId, int seq, TextMessage message) {
        Set<ClientEntry> room = rooms.get(matchId);
        if (room == null || room.isEmpty()) {
            return 0;
        }

        int sentCount = 0;
        for (ClientEntry entry : room) {
            synchronized (entry.stateLock) {
                if (entry.closed) {
                    continue;
                }
                if (entry.state == ClientState.BUFFERING) {
                    entry.pendingQueue.add(new PendingBall(seq, message));
                    continue;
                }
                if (seq > entry.lastSentSeq) {
                    entry.lastSentSeq = seq;
                    if (sendMessageSafely(entry, message)) {
                        sentCount++;
                    }
                }
            }
        }
        return sentCount;
    }

    public int broadcastLeaderboard(String matchId, List<LeaderboardEntry> leaderboard) {
        Map<String, Object> msg = new LinkedHashMap<>();
        msg.put("type", "leaderboard");
        msg.put("matchId", matchId);
        msg.put("leaderboard", leaderboard);
        return broadcastEvent(matchId, msg);
    }

    public int broadcastChat(String matchId, ChatMessageRecord chatMessage) {
        Map<String, Object> msg = new LinkedHashMap<>();
        msg.put("type", "chat");
        msg.put("matchId", matchId);
        msg.put("message", chatMessage);
        return broadcastEvent(matchId, msg);
    }

    public int broadcastCommentary(String matchId, int seq, String commentary) {
        Map<String, Object> msg = new LinkedHashMap<>();
        msg.put("type", "commentary");
        msg.put("matchId", matchId);
        msg.put("seq", seq);
        msg.put("commentary", commentary);
        return broadcastEvent(matchId, msg);
    }

    public int broadcastInningsSummary(String matchId, int cycleId, int innings, List<String> highlights) {
        Map<String, Object> msg = new LinkedHashMap<>();
        msg.put("type", "innings_summary");
        msg.put("matchId", matchId);
        msg.put("cycleId", cycleId);
        msg.put("innings", innings);
        msg.put("highlights", highlights);
        return broadcastEvent(matchId, msg);
    }

    private int broadcastEvent(String matchId, Map<String, Object> payload) {
        String rawJson = toJsonString(payload);
        int sentCount = fanOutLocalEvent(matchId, new TextMessage(rawJson));
        eventBus.publishAsync(matchId, rawJson);
        return sentCount;
    }

    private int fanOutLocalEvent(String matchId, TextMessage message) {
        Set<ClientEntry> room = rooms.get(matchId);
        if (room == null || room.isEmpty()) {
            return 0;
        }
        int sentCount = 0;
        for (ClientEntry entry : room) {
            synchronized (entry.stateLock) {
                if (entry.closed) {
                    continue;
                }
                if (sendMessageSafely(entry, message)) {
                    sentCount++;
                }
            }
        }
        return sentCount;
    }

    public int getClientCount(String matchId) {
        Set<ClientEntry> room = rooms.get(matchId);
        return room == null ? 0 : room.size();
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        ClientEntry entry = sessionIndex.remove(session.getId());
        if (entry != null) {
            removeClient(entry);
        }
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        ClientEntry entry = sessionIndex.remove(session.getId());
        if (entry != null) {
            removeClient(entry);
        }
    }

    private TextMessage serializeBall(BallRecord ball) {
        return new TextMessage(toJsonString(formatBallWsMessage(ball)));
    }

    private String toJsonString(Map<String, Object> payload) {
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize WebSocket message.", ex);
        }
    }

    private boolean sendMessageSafely(ClientEntry entry, TextMessage message) {
        if (entry.closed || !entry.session.isOpen()) {
            removeClient(entry);
            return false;
        }
        try {
            entry.session.sendMessage(message);
            return true;
        } catch (Exception ex) {
            removeClient(entry);
            safeClose(entry.session, CloseStatus.SERVER_ERROR);
            return false;
        }
    }

    private void removeClient(ClientEntry entry) {
        synchronized (entry.stateLock) {
            entry.closed = true;
            entry.pendingQueue.clear();
        }
        sessionIndex.remove(entry.session.getId());
        Set<ClientEntry> room = rooms.get(entry.matchId);
        if (room != null) {
            room.remove(entry);
            if (room.isEmpty()) {
                rooms.remove(entry.matchId, room);
            }
        }
    }

    private static void safeClose(WebSocketSession session, CloseStatus status) {
        try {
            if (session.isOpen()) {
                session.close(status);
            }
        } catch (IOException ignored) {
            // Session already closing or closed
        }
    }

    private static Map<String, String> parseQueryParams(String rawQuery) {
        Map<String, String> params = new LinkedHashMap<>();
        if (rawQuery == null || rawQuery.isBlank()) {
            return params;
        }
        for (String pair : rawQuery.split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int eq = pair.indexOf('=');
            if (eq >= 0) {
                String k = URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8);
                String v = URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8);
                params.put(k, v);
            } else {
                params.put(URLDecoder.decode(pair, StandardCharsets.UTF_8), "");
            }
        }
        return params;
    }

    @PreDestroy
    public void shutdown() {
        replayExecutor.shutdownNow();
        for (Set<ClientEntry> room : rooms.values()) {
            for (ClientEntry entry : room) {
                safeClose(entry.session, CloseStatus.GOING_AWAY);
            }
        }
        rooms.clear();
        sessionIndex.clear();
    }
}
