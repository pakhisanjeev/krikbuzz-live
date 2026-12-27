package com.krikbuzz.live.ws;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.krikbuzz.live.config.AppProperties;
import java.net.URI;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;
import redis.clients.jedis.DefaultJedisClientConfig;
import redis.clients.jedis.HostAndPort;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.JedisClientConfig;
import redis.clients.jedis.JedisPool;
import redis.clients.jedis.JedisPoolConfig;
import redis.clients.jedis.JedisPubSub;

/**
 * Lightweight optional Redis Pub/Sub event bus built on Jedis (no Netty/Lettuce off-heap overhead).
 * - If REDIS_URL is blank, operates transparently in "local" mode.
 * - If REDIS_URL is set (redis:// or rediss://), publishes match event envelopes asynchronously
 *   on a bounded executor and listens on a single daemon subscriber thread with reconnect backoff.
 * - Drops self-origin envelopes using a per-JVM instanceId UUID to prevent duplicate local delivery.
 * - Gracefully degrades to local-only delivery if Redis is temporarily unreachable.
 */
@Component
public class MatchEventBus implements SmartLifecycle {

    public static final String MODE_LOCAL = "local";
    public static final String MODE_REDIS = "redis-pubsub";

    private static final Logger log = LoggerFactory.getLogger(MatchEventBus.class);
    private static final int PUBLISH_TIMEOUT_MS = 1_500;
    private static final int PUB_QUEUE_CAPACITY = 64;
    private static final long INITIAL_BACKOFF_MS = 1_000L;
    private static final long MAX_BACKOFF_MS = 15_000L;

    @FunctionalInterface
    public interface RawPublisher {
        void publish(String channel, String envelopeJson);
    }

    private final AppProperties properties;
    private final ObjectMapper objectMapper;
    private final String instanceId;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean subscriberConnected = new AtomicBoolean(false);

    private volatile BiConsumer<String, String> remoteEventHandler = (matchId, payload) -> {};
    private volatile RawPublisher customPublisher;
    private volatile JedisPool publishPool;
    private volatile JedisPubSub activePubSub;
    private volatile ExecutorService publishExecutor;
    private volatile Thread subscriberThread;

    @Autowired
    public MatchEventBus(AppProperties properties, ObjectMapper objectMapper) {
        this(properties, objectMapper, UUID.randomUUID().toString());
    }

    MatchEventBus(AppProperties properties, ObjectMapper objectMapper, String instanceId) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.instanceId = instanceId;
    }

    public String getInstanceId() {
        return instanceId;
    }

    public String getMode() {
        String redisUrl = properties.getRedis().getUrl();
        return (redisUrl != null && !redisUrl.isBlank()) || customPublisher != null ? MODE_REDIS : MODE_LOCAL;
    }

    public boolean isSubscriberConnected() {
        return subscriberConnected.get();
    }

    public void setRemoteEventHandler(BiConsumer<String, String> handler) {
        this.remoteEventHandler = handler != null ? handler : (matchId, payload) -> {};
    }

    void setCustomPublisher(RawPublisher publisher) {
        this.customPublisher = publisher;
    }

    @Override
    public void start() {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        String redisUrl = properties.getRedis().getUrl();
        String channel = properties.getRedis().getChannel();
        if (redisUrl.isEmpty()) {
            log.info("[event-bus] mode={} instanceId={} (REDIS_URL not configured)", MODE_LOCAL, shortId());
            return;
        }

        try {
            URI uri = URI.create(redisUrl);
            JedisPoolConfig poolConfig = new JedisPoolConfig();
            poolConfig.setMaxTotal(4);
            poolConfig.setMaxIdle(2);
            poolConfig.setMinIdle(0);
            poolConfig.setBlockWhenExhausted(true);
            poolConfig.setMaxWait(Duration.ofMillis(500));
            poolConfig.setTestOnBorrow(false);

            this.publishPool = new JedisPool(poolConfig, uri, PUBLISH_TIMEOUT_MS, PUBLISH_TIMEOUT_MS);
            this.publishExecutor = new ThreadPoolExecutor(
                    1,
                    1,
                    0L,
                    TimeUnit.MILLISECONDS,
                    new ArrayBlockingQueue<>(PUB_QUEUE_CAPACITY),
                    r -> {
                        Thread t = new Thread(r, "redis-pub");
                        t.setDaemon(true);
                        return t;
                    },
                    (r, exec) -> log.warn("[event-bus] redis-pub queue full (capacity={}); dropping outbound event",
                            PUB_QUEUE_CAPACITY)
            );

            this.subscriberThread = new Thread(() -> runSubscriberLoop(uri, channel), "redis-pubsub-sub");
            this.subscriberThread.setDaemon(true);
            this.subscriberThread.start();

            log.info("[event-bus] mode={} channel={} instanceId={}", MODE_REDIS, channel, shortId());
        } catch (Exception ex) {
            log.warn("[event-bus] Failed to initialize Redis Pub/Sub ({}); falling back to local-only delivery",
                    ex.getMessage());
            cleanupResources();
        }
    }

    /**
     * Publishes a compact JSON envelope asynchronously so Redis latency never blocks local WS fan-out.
     */
    public void publishAsync(String matchId, String rawPayloadJson) {
        if (matchId == null || rawPayloadJson == null) {
            return;
        }

        String channel = properties.getRedis().getChannel();
        RawPublisher publisher = this.customPublisher;
        if (publisher != null) {
            safePublishWith(publisher, channel, matchId, rawPayloadJson);
            return;
        }

        ExecutorService exec = this.publishExecutor;
        JedisPool pool = this.publishPool;
        if (exec == null || pool == null || exec.isShutdown()) {
            return;
        }

        exec.execute(() -> {
            try {
                String envelope = buildEnvelope(matchId, rawPayloadJson);
                try (Jedis jedis = pool.getResource()) {
                    jedis.publish(channel, envelope);
                }
            } catch (Exception ex) {
                log.warn("[event-bus] Redis publish failed for match={} (continuing local-only): {}",
                        matchId, ex.getMessage());
            }
        });
    }

    /**
     * Processes a raw JSON envelope received from Redis Pub/Sub.
     * Returns true if dispatched locally, false if ignored (self-origin or malformed).
     */
    public boolean handleIncomingEnvelope(String envelopeJson) {
        if (envelopeJson == null || envelopeJson.isBlank()) {
            return false;
        }
        try {
            JsonNode root = objectMapper.readTree(envelopeJson);
            String origin = root.path("originInstanceId").asText("");
            if (origin.isEmpty() || instanceId.equals(origin)) {
                return false;
            }
            String matchId = root.path("matchId").asText("");
            JsonNode payloadNode = root.get("payload");
            if (matchId.isEmpty() || payloadNode == null || payloadNode.isNull()) {
                return false;
            }
            String rawPayload = payloadNode.isTextual() ? payloadNode.asText() : payloadNode.toString();
            remoteEventHandler.accept(matchId, rawPayload);
            return true;
        } catch (Exception ex) {
            log.warn("[event-bus] Ignored malformed Redis envelope: {}", ex.getMessage());
            return false;
        }
    }

    String buildEnvelope(String matchId, String rawPayloadJson) throws Exception {
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("originInstanceId", instanceId);
        envelope.put("matchId", matchId);
        envelope.put("payload", rawPayloadJson);
        return objectMapper.writeValueAsString(envelope);
    }

    private void safePublishWith(RawPublisher publisher, String channel, String matchId, String rawPayloadJson) {
        try {
            String envelope = buildEnvelope(matchId, rawPayloadJson);
            publisher.publish(channel, envelope);
        } catch (Exception ex) {
            log.warn("[event-bus] Custom publish failed for match={} (continuing local-only): {}",
                    matchId, ex.getMessage());
        }
    }

    private void runSubscriberLoop(URI uri, String channel) {
        long backoffMs = INITIAL_BACKOFF_MS;
        while (running.get()) {
            JedisPubSub pubSub = new JedisPubSub() {
                @Override
                public void onSubscribe(String ch, int subscribedChannels) {
                    subscriberConnected.set(true);
                    log.info("[event-bus] Subscribed to Redis channel={} instanceId={}", ch, shortId());
                }

                @Override
                public void onMessage(String ch, String message) {
                    handleIncomingEnvelope(message);
                }
            };
            this.activePubSub = pubSub;

            try (Jedis subscriber = openSubscriberConnection(uri)) {
                backoffMs = INITIAL_BACKOFF_MS;
                subscriber.subscribe(pubSub, channel);
            } catch (Exception ex) {
                subscriberConnected.set(false);
                if (!running.get()) {
                    return;
                }
                log.warn("[event-bus] Redis subscriber disconnected ({}); retrying in {}ms",
                        ex.getMessage(), backoffMs);
            } finally {
                subscriberConnected.set(false);
                this.activePubSub = null;
            }

            if (!running.get()) {
                return;
            }
            try {
                Thread.sleep(backoffMs);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return;
            }
            backoffMs = Math.min(MAX_BACKOFF_MS, backoffMs * 2L);
        }
    }

    private static Jedis openSubscriberConnection(URI uri) {
        boolean ssl = "rediss".equalsIgnoreCase(uri.getScheme());
        String host = uri.getHost();
        int port = uri.getPort() > 0 ? uri.getPort() : 6379;

        DefaultJedisClientConfig.Builder builder = DefaultJedisClientConfig.builder()
                .connectionTimeoutMillis(2_000)
                .socketTimeoutMillis(0) // Blocking subscribe connection
                .ssl(ssl);

        String userInfo = uri.getUserInfo();
        if (userInfo != null && !userInfo.isEmpty()) {
            int colon = userInfo.indexOf(':');
            if (colon >= 0) {
                String user = userInfo.substring(0, colon);
                String pass = userInfo.substring(colon + 1);
                if (!user.isEmpty()) {
                    builder.user(user);
                }
                if (!pass.isEmpty()) {
                    builder.password(pass);
                }
            } else {
                builder.password(userInfo);
            }
        }

        String path = uri.getPath();
        if (path != null && path.length() > 1) {
            try {
                builder.database(Integer.parseInt(path.substring(1)));
            } catch (NumberFormatException ignored) {
                // default db 0
            }
        }

        JedisClientConfig clientConfig = builder.build();
        return new Jedis(new HostAndPort(host, port), clientConfig);
    }

    private void cleanupResources() {
        subscriberConnected.set(false);
        JedisPubSub ps = this.activePubSub;
        this.activePubSub = null;
        if (ps != null && ps.isSubscribed()) {
            try {
                ps.unsubscribe();
            } catch (Exception ignored) {
                // closing
            }
        }
        Thread t = this.subscriberThread;
        this.subscriberThread = null;
        if (t != null) {
            t.interrupt();
        }
        ExecutorService exec = this.publishExecutor;
        this.publishExecutor = null;
        if (exec != null) {
            exec.shutdownNow();
        }
        JedisPool pool = this.publishPool;
        this.publishPool = null;
        if (pool != null) {
            try {
                pool.close();
            } catch (Exception ignored) {
                // closing
            }
        }
    }

    private String shortId() {
        return instanceId.length() > 8 ? instanceId.substring(0, 8) : instanceId;
    }

    @Override
    public void stop() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        cleanupResources();
        log.info("[event-bus] Stopped instanceId={}", shortId());
    }

    @Override
    public boolean isRunning() {
        return running.get();
    }

    @Override
    public int getPhase() {
        return Integer.MAX_VALUE - 20;
    }
}
