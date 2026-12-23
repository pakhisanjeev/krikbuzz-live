# Krikbuzz Live (Phase 1 — Spring Boot 3)

Real-time, mobile-first live cricket match centre powered by Java 21, Spring Boot 3, PostgreSQL (Neon), Flyway, and native Spring WebSockets (`/ws`).

## Architecture Highlights
- **Single-Origin Server**: Spring Boot 3 serves `/api/*`, native WebSocket `/ws`, and built frontend assets (`frontend/dist`) from a single port.
- **PostgreSQL & Flyway**: Auto-parses Neon `DATABASE_URL` (`postgresql://...`) into a HikariCP `DataSource` (including `sslmode` and `channel_binding` mapping). Flyway applies idempotent migrations (`V1__init.sql`) and seeds the admin user and matches (`"demo"`, `"ind-aus-t20"`).
- **M1 — Auth & Roles**: BCrypt password hashing, RFC 7519 HS256 JWT Bearer authentication, public signup forced to `role: "fan"`, seeded admin account from root `.env`.
- **M2 — Live Feed & Always-Live Demo Simulator**: Pure `CricketEngine` (overs formatting, run rate, wides/no-balls/byes/leg-byes, strike rotation, bowler rotation, wickets, FOW, innings switch, looping `cycle_id`, monotonic `seq`). Per-match `ReentrantLock` + PostgreSQL `SELECT ... FOR UPDATE` guarantee zero `seq` collisions.
- **M3 — Native WebSocket Hub with Reconnect Replay**: Raw `WebSocketConfigurer` + `TextWebSocketHandler` at `/ws?matchId=<id>&since=<seq>` (no STOMP, no SockJS) with `ConcurrentWebSocketSessionDecorator`, per-socket `BUFFERING -> LIVE` replay state machine, and single pre-serialized JSON fan-out.

## Quick Start

1. Keep your root `.env` file populated with `DATABASE_URL`, `JWT_SECRET`, `ADMIN_EMAIL`, and `ADMIN_PASSWORD` (see [`.env.example`](.env.example); never commit `.env`).
2. Build the frontend:
   ```bash
   node frontend/build.js
   ```
3. Run the Spring Boot backend:
   ```bash
   cd backend
   ./mvnw spring-boot:run
   ```
   (On Windows: `mvnw.cmd spring-boot:run`)
4. Run unit & integration tests:
   ```bash
   cd backend
   ./mvnw test
   ```

## Docker Build & Run
```bash
docker build -t krikbuzz-live .
docker run --rm -p 3000:3000 --env-file .env krikbuzz-live
```

## API Contracts
- `GET /api/health` -> `200 { "status": "ok" }`
- `POST /api/auth/signup` `{ email, password, name }` -> `201 { "token", "user": { id, email, name, role: "fan" } }`
- `POST /api/auth/login` `{ email, password }` -> `200 { "token", "user": { id, email, name, role } }`
- `GET /api/matches` -> `200 { "matches": [...] }` (includes `"demo"` with live scoreboard summary)
- `GET /api/matches/{id}/balls?since={seq}` -> `200 { "balls": [...] }` (`seq > since`, `ORDER BY seq ASC`)
- `POST /api/matches/{id}/simulate` -> Admin-only (`401` unauthenticated, `403` non-admin, `404` missing, `200` `{ ball, scoreboard, match }`)
- `WS /ws?matchId=<id>&since=<seq>` -> Raw JSON `{ "type": "ball", "seq": <int>, "matchId", "cycleId", "ball", "scoreboard" }`
