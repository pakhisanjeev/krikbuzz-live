# Krikbuzz Live (Phase 1)

Real-time, mobile-first live cricket match centre powered by Node.js, Express, PostgreSQL (Neon), and native WebSockets (`ws`).

## Phase 1 Scope
- **Project Foundation**: Single-origin Express server hosting `/api/*`, `/ws`, and built frontend (`frontend/dist`).
- **PostgreSQL Layer**: Schema migrations and idempotent seeding via `pg` with Neon SSL support.
- **M1 — Auth & Roles**: `bcryptjs` password hashing, JWT Bearer authentication, public signup forced to `role: "fan"`, seeded admin account from `.env`.
- **M2 — Live Feed & Always-Live Demo Simulator**: Accurate T20 scoring engine (`formatOvers`, run rate, wides/no-balls/byes/leg-byes, strike rotation, wickets, FOW, innings transition, looping `cycle_id`, monotonic `seq`). Automatically delivers 1 ball every 2.5 seconds for match `"demo"`.
- **M3 — Native WebSocket Hub with Reconnect Replay**: `ws` server at `/ws?matchId=<id>&since=<seq>` implementing a per-socket `BUFFERING -> LIVE` state machine with strict `seq` ordering, zero duplicates, and single pre-serialized fan-out in `LIVE` state.

## Quick Start

1. Copy `.env.example` to `.env` and fill in your PostgreSQL, JWT, and admin credentials (do **not** commit `.env`).
2. Install dependencies:
   ```bash
   npm install
   ```
3. Build the placeholder frontend into `frontend/dist`:
   ```bash
   npm run build
   ```
4. Start the server:
   ```bash
   npm start
   ```
5. Run automated tests:
   ```bash
   npm test
   ```

## Environment Variables
See [`.env.example`](.env.example).

| Variable | Description | Default |
|---|---|---|
| `PORT` | HTTP/WS listening port | `3000` |
| `DATABASE_URL` | PostgreSQL connection string (SSL enabled for Neon) | required |
| `JWT_SECRET` | Secret key for signing Bearer JWTs | required |
| `ADMIN_EMAIL` | Seeded admin login email | `admin@krikbuzz.live` |
| `ADMIN_PASSWORD` | Seeded admin login password | required |
| `SIMULATOR_INTERVAL_MS` | Demo simulator ball interval (ms) | `2500` |
| `PG_SSL` | Force SSL `true`/`false` (auto-enabled for remote hosts) | auto |
| `CORS_ORIGIN` | Optional comma-separated allowed dev origins | empty (same-origin) |

## API Contracts
- `GET /api/health` -> `200 { "status": "ok" }`
- `POST /api/auth/signup` `{ email, password, name }` -> `201 { "token", "user": { id, email, name, role: "fan" } }`
- `POST /api/auth/login` `{ email, password }` -> `200 { "token", "user": { id, email, name, role } }`
- `GET /api/matches` -> `200 { "matches": [...] }` (includes `"demo"` with live scoreboard summary)
- `GET /api/matches/:id/balls?since=<seq>` -> `200 { "balls": [...] }` (every ball with `seq > since`, `ORDER BY seq ASC`)
- `POST /api/matches/:id/simulate` -> Admin-only (`401` unauthenticated, `403` non-admin, `200` `{ ball, scoreboard, match }`)
- `WS /ws?matchId=<id>&since=<seq>` -> JSON messages `{ "type": "ball", "seq": <int>, "matchId", "cycleId", "ball", "scoreboard" }`
