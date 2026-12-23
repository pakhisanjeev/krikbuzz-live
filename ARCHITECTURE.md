# Krikbuzz Live — Architecture (Spring Boot 3)

## Single-Origin Topology
```text
                  ┌──────────────────────────────────────────┐
  Browser/Mobile  │     Single Spring Boot 3 Process (21)    │
  ───────────────►│  Embedded Tomcat (REST + /ws + SPA)      │
                  │  • /*          -> frontend/dist (SPA)    │
                  │  • /api/*      -> REST controllers       │
                  │  • /ws         -> Native TextWS Handler  │
                  └───────────────────┬──────────────────────┘
                                      │ HikariCP (SSL for Neon)
                                      ▼
                             ┌─────────────────┐
                             │   PostgreSQL    │
                             │  • users        │
                             │  • matches      │
                             │  • balls        │
                             └─────────────────┘
```

## Backend Package Layout (`backend/src/main/java/com/krikbuzz/live`)
- `config/`
  - `DotEnvEnvironmentPostProcessor` — Automatically loads root `.env` in local dev without overriding OS env vars.
  - `DataSourceConfig` — Parses Neon `DATABASE_URL` (`postgresql://...`) into a `HikariDataSource` (`jdbc:postgresql://...`), mapping `channel_binding` to `channelBinding` and enforcing SSL for remote hosts.
  - `SecurityConfig` — Stateless Spring Security with BCrypt, JWT Bearer filter, and JSON 401/403 handlers (`POST /api/matches/*/simulate` requires `ROLE_ADMIN`).
  - `WebConfig` — Optional CORS and single-origin `frontend/dist` static resource + SPA fallback resolver.
  - `WebSocketConfig` — Registers raw `MatchWebSocketHandler` at `/ws`.
- `cricket/`
  - `Teams` — T20 rosters and bowling attacks (`MUM`, `CHE`, `IND`, `AUS`).
  - `CricketEngine` — Pure, unit-testable T20 scoring engine operating on JSONB-compatible maps.
- `service/`
  - `JwtService` / `JwtAuthenticationFilter` — Standard RFC 7519 HS256 JWT signing & verification.
  - `AuthService` — Public signup (always `role: "fan"`, `409` on duplicates) and login.
  - `MatchService` — Per-match `ReentrantLock` + PostgreSQL `SELECT ... FOR UPDATE` inside `TransactionTemplate`, committing strictly before WebSocket fan-out.
  - `DatabaseSeeder` — Idempotent startup seeding of admin user and default matches (`"demo"`, `"ind-aus-t20"`).
  - `DemoSimulator` — `SmartLifecycle` background scheduler delivering 1 ball every `SIMULATOR_INTERVAL_MS` for `"demo"`.
- `ws/`
  - `MatchWebSocketHandler` — Native WebSocket hub with `ConcurrentWebSocketSessionDecorator`, per-socket `BUFFERING -> LIVE` replay state machine, and single pre-serialized JSON fan-out.
- `controller/` — `HealthController`, `AuthController`, `MatchController`, `SpaFallbackController`, `GlobalExceptionHandler`.

## Database Schema (`db/migration/V1__init.sql`)
Compatible with the existing Neon PostgreSQL tables (`users`, `matches`, `balls`) and composite index `idx_balls_match_seq ON balls (match_id, seq ASC)`. Flyway runs with `baseline-on-migrate: true` and `baseline-version: 0` so both existing and fresh databases migrate cleanly.

## Reconnect Replay State Machine (`BUFFERING -> LIVE`)
1. On `/ws?matchId=<id>&since=<seq>` connect, wrap the session in `ConcurrentWebSocketSessionDecorator` and immediately register in the match room with `state = BUFFERING`, `pendingQueue = []`, and `lastSentSeq = since`.
2. Execute DB lookup/replay asynchronously on a virtual thread so WS handshakes never block. Any live ball committed mid-replay is appended to `pendingQueue`.
3. Send replayed balls in strict `seq ASC` order, updating `lastSentSeq`.
4. Under the per-client `stateLock`, drain `pendingQueue` sorted by `seq ASC` (sending only `seq > lastSentSeq`) and transition to `LIVE` once empty.
5. In `LIVE` state, `broadcastBall` serializes the ball JSON once and fans it out to all `LIVE` sessions where `seq > lastSentSeq`.
