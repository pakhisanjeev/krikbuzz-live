# Krikbuzz Live — Architecture (Phase 1)

## Single-Origin Topology
```text
                  ┌──────────────────────────────────────────┐
  Browser/Mobile  │          Single Node.js Process          │
  ───────────────►│  http.Server (Express + ws on one port)  │
                  │  • /*          -> frontend/dist (SPA)    │
                  │  • /api/*      -> REST controllers       │
                  │  • /ws         -> Native ws Hub          │
                  └───────────────────┬──────────────────────┘
                                      │ pg Pool (SSL for Neon)
                                      ▼
                             ┌─────────────────┐
                             │   PostgreSQL    │
                             │  • users        │
                             │  • matches      │
                             │  • balls        │
                             └─────────────────┘
```

## Module Layout
- `backend/src/config.js` — Environment configuration and Neon SSL detection.
- `backend/src/db/`
  - `pool.js` — Shared `pg.Pool`.
  - `migrate.js` — Idempotent DDL for `users`, `matches`, and `balls` (`idx_balls_match_seq`).
  - `seed.js` — Seeds admin user from `ADMIN_EMAIL`/`ADMIN_PASSWORD` and default matches (`"demo"`, `"ind-aus-t20"`).
- `backend/src/cricket/`
  - `teams.js` — Realistic T20 11-player rosters and bowling attacks.
  - `engine.js` — Pure, deterministic T20 scoring engine (legal balls vs extras, overs formatting, run rate, strike rotation, maiden overs, FOW, innings transition, cycle rollover).
- `backend/src/services/`
  - `authService.js` — Signup (`role: "fan"`), login, bcrypt verification, JWT signing, `requireAuth` and `requireRole` middlewares.
  - `matchService.js` — Per-match mutex + PostgreSQL `SELECT ... FOR UPDATE` atomic delivery transactions guaranteeing monotonic `seq` and commit-before-broadcast ordering.
  - `simulator.js` — Background loop delivering 1 ball every 2.5s for `"demo"`.
- `backend/src/ws/hub.js` — Native `ws` hub with per-socket `BUFFERING -> LIVE` reconnect replay state machine and single pre-serialized fan-out.
- `backend/src/routes/` — Express routers for `/api/health`, `/api/auth`, `/api/matches`.
- `backend/src/app.js` / `server.js` — Express app factory and HTTP/WS bootstrap with graceful shutdown.
- `frontend/` — Minimal placeholder with `frontend/build.js` outputting `frontend/dist/index.html`.
- `tests/` — Unit tests (`tests/unit/`) and end-to-end contract/replay tests (`tests/integration/`).

## Reconnect Replay State Machine (`BUFFERING -> LIVE`)
1. On `/ws?matchId=<id>&since=<seq>` connect, the socket is immediately registered in its match room with:
   - `state = "BUFFERING"`
   - `pendingQueue = []`
   - `lastSentSeq = since`
2. While awaiting `SELECT * FROM balls WHERE match_id = $1 AND seq > $2 ORDER BY seq ASC`, any newly committed live balls are serialized once and pushed to `entry.pendingQueue`.
3. Replayed DB rows are sent in strict `seq ASC` order, updating `entry.lastSentSeq` on every send.
4. `entry.pendingQueue` is drained in a loop, discarding any entry with `seq <= entry.lastSentSeq` and updating `entry.lastSentSeq` on every send.
5. Socket transitions synchronously to `state = "LIVE"`.
6. In `LIVE` state, `broadcastBall` serializes the ball JSON once and fans it out to all `LIVE` sockets in the match room where `seq > entry.lastSentSeq`.

## Monotonic `seq` Across Infinite Cycles
- `matches.cycle_id` tracks the active simulated match cycle (starts at `1`).
- `matches.last_seq` tracks the highest persisted ball sequence number for that match.
- Every delivery acquires a per-match in-process mutex and a PostgreSQL `FOR UPDATE` row lock on `matches`.
- When a 2-innings match reaches `phase = "COMPLETED"`, the next delivery increments `cycle_id`, resets innings/overs/scoreboard cleanly, and writes `seq = last_seq + 1`. `seq` never resets.
