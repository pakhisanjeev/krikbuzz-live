# Krikbuzz Live — Architecture & Production Engineering

## High-Level Design (Single-Origin Production Topology)

```text
                       ┌──────────────────────┐
                       │  Better Stack Uptime │──► GET /api/health (keep-alive; ignored by simulator)
                       └──────────────────────┘

  Browser / Mobile PWA ┌────────────────────────────────────────────────────┐
  ────────────────────►│   Single-Origin Docker Container (Render 512 MB)   │
  HTTP / WSS           │   Java 21 • Spring Boot 3.5.16 • Embedded Tomcat   │
                       │   • /*      -> frontend/dist (React SPA + PWA)     │
                       │   • /api/*  -> REST controllers + RequestLogFilter │
                       │   • /ws     -> Native TextWebSocketHandler         │
                       └──────────┬─────────────────────────┬───────────────┘
                                  │                         │
                 HikariCP (SSL)   │                         │ @Async("aiExecutor")
               SELECT FOR UPDATE  │                         │ (3s connect / 5s read, CB)
                                  ▼                         ▼
                       ┌─────────────────────┐   ┌──────────────────────────┐
                       │  Neon PostgreSQL    │   │   Google Gemini API      │
                       │  • users            │   │   gemini-3.5-flash-lite  │
                       │  • matches          │   │   • Commentary (12s CD)  │
                       │  • balls            │   │   • Innings Summary (G2) │
                       │  • predictions      │   │   • Chat Moderation (M5) │
                       │  • chat_messages    │   │   • Grounded Ask AI (M6) │
                       │  • innings_summaries│   └──────────────────────────┘
                       └─────────────────────┘
```

---

## Core Package Layout (`backend/src/main/java/com/krikbuzz/live`)

- **`config/`**: `DotEnvEnvironmentPostProcessor` (root `.env` loader without overriding OS vars), `DataSourceConfig` (parses Neon `DATABASE_URL` into HikariCP, mapping `channel_binding` → `channelBinding` and SSL mode), `SecurityConfig` (stateless JWT + BCrypt + JSON 401/403 handlers), `AsyncConfig` (bounded `aiExecutor`), `WebConfig` (MIME mappings for `webmanifest`/`js`/`svg`, `no-cache` for `sw.js`, SPA fallback), `WebSocketConfig` (raw `/ws`), and `RequestLoggingFilter` (structured `/api/**` timing logs + match-activity tracking).
- **`cricket/`**: `Teams` (T20 rosters) and pure, side-effect-free `CricketEngine` (legal vs extra deliveries, strike/bowler rotation, maidens, FOW, innings transition, cycle rollover).
- **`ai/`**: `AiClient` interface, hardened `GeminiAiClient` (timeouts, sanitized error snippets, circuit breaker), and deterministic `MatchFactSheetService` (computes grounded Fact Sheet JSON + fallback answers/summaries directly from PostgreSQL).
- **`service/`**: `JwtService`, `AuthService`, `MatchService`, `PredictionService`, `ChatRateLimiter`, `ChatModerationService`, `ChatService`, `AiCommentaryService`, `BallCommittedEvent`, `MatchEventListener`, `DatabaseSeeder`, `DemoSimulator`.
- **`ws/`**: `MatchWebSocketHandler` (thread-safe `ConcurrentWebSocketSessionDecorator` + per-socket `BUFFERING -> LIVE` replay hub + single pre-serialized JSON fan-out) and `MatchEventBus` (optional lightweight Jedis 5.2.0 Redis Pub/Sub fan-out bus with per-JVM `instanceId` dedupe and automatic local fallback).
- **`controller/`**: `HealthController`, `AuthController`, `MatchController`, `PredictionController`, `ChatController`, `SpaFallbackController`, `GlobalExceptionHandler`.

---

## Database Schema & Migrations

Managed by **Flyway** (`baseline-on-migrate: true`, `baseline-version: 0`) against Neon PostgreSQL:
- **`V1__init.sql`**: `users`, `matches` (`cycle_id`, `last_seq`, `state JSONB`), and `balls` (`UNIQUE (match_id, seq)`, composite index `idx_balls_match_seq ON balls (match_id, seq ASC)`).
- **`V2__phase2_predictions_chat_ai.sql`**: idempotently ensures `balls.commentary`, creates `predictions` (`UNIQUE (match_id, cycle_id, user_id, innings, over_number)`, scoring & leaderboard indexes), `chat_messages` (`(match_id, id DESC)` index), and `innings_summaries` (`UNIQUE (match_id, cycle_id, innings)`).

---

## Data & Concurrency Invariants

1. **Strict Monotonic `seq` & Commit-Before-Broadcast (`MatchService`)**
   - Every ball delivery acquires a per-match `ReentrantLock` AND executes a PostgreSQL row-level `SELECT ... FOR UPDATE` on `matches` inside a `TransactionTemplate`.
   - Over-end prediction scoring (`scoreCompletedOver`) commits inside the **same** transaction as the ball insert.
   - Only **after** commit does `MatchService` broadcast the raw `{ "type": "ball", "seq": ... }` frame and publish `BallCommittedEvent` (while holding the per-match lock so DB commit order strictly equals WebSocket broadcast order).
   - Across looping match cycles (`phase = COMPLETED -> LIVE`), `cycle_id` increments and scoreboard state resets while `seq` increases forever.

2. **WebSocket Reconnect Replay State Machine (`BUFFERING -> LIVE`)**
   - On `/ws?matchId=<id>&since=<seq>` connect, the raw session is wrapped in `ConcurrentWebSocketSessionDecorator` and immediately registered in the match room in `BUFFERING` state with a `pendingQueue` and `lastSentSeq = since` **before** any DB I/O.
   - Replay queries execute off the handshake thread on Java 21 virtual threads. Live balls committed mid-replay are appended to `pendingQueue`.
   - Replayed balls are sent in strict `seq ASC` order, then under the per-client `stateLock`, `pendingQueue` is drained sorted by `seq ASC` (sending only `seq > lastSentSeq`) before atomically flipping to `LIVE`.
   - Every `broadcastBall` / event frame pre-serializes JSON **once** per message before fanning out to subscribed sessions.

3. **Async AI Isolation (`@Async("aiExecutor")` + Post-Commit)**
   - Gemini is never called inside a DB transaction and never blocks ball delivery or WebSocket fan-out.
   - `MatchEventListener` dispatches `AiCommentaryService.generateAndPublishCommentary` and `generateAndPublishInningsSummary` onto `aiExecutor` strictly after commit and raw `ball` broadcast.
   - The frontend patches `{ "type": "commentary", "seq": ... }` onto the exact ball in-place while preserving already-patched AI commentary across replays.

4. **Grounded Anti-Hallucination Design (`POST /api/matches/{id}/ask`)**
   - `MatchFactSheetService` computes the complete Fact Sheet JSON deterministically from PostgreSQL (`score`, `battingTable`, `topScorer`, `bowlingTable`, `topWicketTaker`, `extras`, `fallOfWickets`, `overByOver`, `last12Balls`).
   - Gemini receives only this JSON plus a strict system prompt forbidding extrapolation and mandating explicit refusal (`"That information is not available in the stored match data."`) for off-match questions (weather, pitch, past tournaments, predictions).

---

## Production Hardening & Free-Tier Trade-offs

### 512 MB RAM OOM Prevention (Render Free Tier)
- **JVM Memory Sizing:** Runtime deployments on Render's 512 MB Free Tier are tuned with constrained heap/metaspace/code-cache flags (`-Xmx220m -XX:MaxMetaspaceSize=96m -XX:ReservedCodeCacheSize=48m -XX:+UseSerialGC`) to prevent cgroup OOM kills and 502 restarts.
- **Bounded Async Executor:** `aiExecutor` uses `corePoolSize=2`, `maxPoolSize=4`, `queueCapacity=32` with a non-blocking drop-and-warn rejection handler so bursts of background AI tasks never balloon heap or block HTTP threads.
- **Response Compression & Lightweight Observability:** HTTP Gzip compression is enabled (`min-response-size: 1024`, MIME types `application/json,text/html,text/css,application/javascript,image/svg+xml`). `RequestLoggingFilter` emits one concise line per `/api/**` request (`req method=... path=... status=... durationMs=...`) while skipping `/api/health`.
- **Intentional Deferrals:** Memory-heavy components such as **Argon2id** and the **OpenTelemetry Java agent** were intentionally deferred on the 512 MB tier in favor of **BCrypt** and lightweight structured logging.

### Activity-Aware `DemoSimulator`
- Tracks active WebSocket client count on `demo` plus `lastMatchActivityEpochMs` updated strictly by `/api/matches` and `/api/matches/**` traffic.
- Executes the 2.5s tick **only** when `activeDemoWsSessions > 0` or `(now - lastMatchActivityEpochMs) <= 180_000` (3 minutes).
- Better Stack pings against `/api/health` do **not** update activity, eliminating 24/7 idle Neon DB writes and Gemini quota burn. `POST /api/matches/{id}/simulate` remains unconditional.

### Gemini Quota Isolation & Circuit Breaker
- **Model & Payload Hygiene:** Defaults to `gemini-3.5-flash-lite` (overridable via `GEMINI_MODEL`), trims whitespace on env values, omits unsupported `frequencyPenalty` / `presencePenalty` fields, and logs sanitized non-2xx body snippets (API key redacted).
- **Timeouts & Circuit Breaker:** Enforces a strict `3s` connect timeout and max `5s` request timeout. After **3 consecutive failures/timeouts**, an in-memory circuit breaker opens for **30s**, immediately serving deterministic fallbacks before auto-closing on the next successful probe.
- **Lock-Free 12s Commentary Cooldown:** `AiCommentaryService` uses a CAS `AtomicLong` (`lastCommentaryAiCallMs`, `12_000ms` cooldown) and triggers Gemini only on high-impact balls (`isWicket`, `runsTotal >= 4`, or end of over -> `<= 5 RPM`). Routine balls (`0`, `1`, `2`, `3` mid-over) and cooldown skips use deterministic commentary without touching Gemini or tripping the circuit breaker. Interactive **`Ask the Match`**, **`Chat Moderation`**, and **`Innings Summary`** remain completely unthrottled by this cooldown.

### Build Resilience
- [`backend/maven-settings.xml`](backend/maven-settings.xml) mirrors Maven Central through Google's official mirror (`https://maven-central.storage-download.googleapis.com/maven2`) and is copied into `/root/.m2/settings.xml` in [`Dockerfile`](Dockerfile) to avoid HTTP `429 Too Many Requests` rate limits on shared Render builder IPs.

---

## Live Production Load Test Benchmark

Executed against production using `node scripts/load-test-ws.mjs --url=https://krikbuzz-live-hdig.onrender.com --match=demo --clients=50 --duration=20`:

| Metric | Result | Notes |
| --- | --- | --- |
| **Clients Connected** | `50/50 (100.0%)` | Zero connection drops during initial burst |
| **Handshake Latency** | `p50: 1418.7 ms` \| `p95: 2515.8 ms` | 50-way simultaneous TLS thundering herd on single shared vCPU |
| **Distinct Broadcast Seqs** | `9` | Steady 2.5s simulator ticks |
| **Total Ball Frames Received** | `432` | Across steady + reconnected clients |
| **Fan-out Spread** | `p50: 216.3 ms` \| `p95: 505.2 ms` | Single pre-serialized JSON frame per ball |
| **Ordering Gaps / Duplicates** | `0 / 0` | Strict monotonic `seq` across all 50 clients |
| **Mid-Test Reconnect Replay** | `5/5 passed` | 5s forced disconnect; `25` frames replayed via `since=<lastSeq>`, `0` gaps / `0` dups |
| **WebSocket Errors** | `0` | Clean close on completion |

---

## Multi-Instance WebSocket Scaling (G1 — Implemented)

To scale beyond a single backend instance without sacrificing the 512 MB RAM budget on single-node Render Free Tier deployments:

- **Lightweight Jedis Pub/Sub (`MatchEventBus.java`):** Built on `redis.clients:jedis:5.2.0` (avoiding Lettuce/Netty off-heap overhead). `REDIS_URL` is strictly optional — when blank or unreachable, the server logs `mode=local` and operates purely in-memory with zero startup failures or blocked ball deliveries.
- **Non-Blocking Publish & Self-Origin Deduplication:** When `REDIS_URL` (`redis://` or `rediss://`) is set, each JVM generates a UUID `instanceId`. Local events (`ball`, `chat`, `leaderboard`, `commentary`, `innings_summary`) fan out immediately to local WebSocket sessions and then enqueue an envelope `{ "originInstanceId", "matchId", "payload" }` onto a bounded single-thread executor (`redis-pub`, queue capacity `64`) backed by a small Jedis pool (`maxTotal=4`, `1.5s` timeout). A single daemon subscriber thread (`redis-pubsub-sub`) listens on `krikbuzz:match:events` with `1s -> 15s` exponential reconnect backoff, drops envelopes matching its own `instanceId`, and dispatches remote `ball` events through `MatchWebSocketHandler.handleRemoteEvent` so the `BUFFERING -> LIVE` deduplication state machine remains intact.
- **Leader Election Flag (`DEMO_SIMULATOR_ENABLED`):** Defaults to `true`. In a 2-instance setup (`docker-compose.scale.yml`), `backend-1` runs on `:8081` with `DEMO_SIMULATOR_ENABLED=true` and `backend-2` runs on `:8082` with `DEMO_SIMULATOR_ENABLED=false`, verified end-to-end by `scripts/verify-scale-pubsub.mjs`.

---

## Scaling to 100k Concurrent Viewers

1. **Horizontal Stateless Compute:** Run multiple Spring Boot pods behind an L7 WebSocket-aware load balancer (ALB / Envoy / Cloudflare) terminating TLS at the edge.
2. **Distributed Fan-Out Bus:** **Redis Pub/Sub (`MatchEventBus`, implemented for G1)** already synchronizes match events across instances; at 100k+ scale, graduate to sharded Redis Cluster channels or **Apache Kafka** partitioned by `matchId` for durable fan-out.
3. **Read Scaling & Caching:** Cache hot scoreboard snapshots, recent 60 balls, and leaderboards in **Redis**; offload `GET /api/matches/{id}/balls?since=...` replay reads and Fact Sheet queries to **PostgreSQL read replicas**.
4. **Dedicated AI Worker Pool:** Decouple commentary, moderation, and innings summary generation behind a dedicated queue/worker service so LLM latency and quota limits never share threads or memory with live match serving.
5. **Full Observability & Stronger Hashing:** On 2 GB+ nodes, enable OpenTelemetry tracing/metrics (Prometheus + Grafana) and upgrade password hashing to **Argon2id**.
