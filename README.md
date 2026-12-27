# Krikbuzz Live

Real-time, mobile-first cricket match centre built with **Java 21 / Spring Boot 3.5.16**, **React 19 + Vite + Tailwind CSS v4**, **PostgreSQL (Neon)** with **Flyway**, **Native Spring WebSockets (`/ws`)**, and **Google Gemini AI**.

- **Live Deployment:** https://krikbuzz-live-hdig.onrender.com
- **24/7 Health Check:** https://krikbuzz-live-hdig.onrender.com/api/health (`200 {"status":"ok"}`)

---

## Feature Matrix

| Capability | Description | Key Endpoints / Tech |
| --- | --- | --- |
| **Core T20 Scoring Engine** | Pure, deterministic engine handling legal balls, wides/no-balls/byes/leg-byes, strike & bowler rotation, maidens, wickets (no bowler credit on run-outs), FOW, innings switch, and looping match cycles with strictly monotonic `seq`. | `CricketEngine.java`, `GET /api/matches`, `GET /api/matches/{id}` |
| **Live Native WebSockets + Replay** | Raw Spring `TextWebSocketHandler` at `/ws` (no STOMP, no SockJS) with per-socket `BUFFERING -> LIVE` reconnect replay (`since=<lastSeq>`), `ConcurrentWebSocketSessionDecorator`, and single pre-serialized JSON fan-out. | `WS /ws?matchId=<id>&since=<seq>`, `GET /api/matches/{id}/balls?since={seq}` |
| **Auth & RBAC** | Stateless RFC 7519 HS256 JWT Bearer auth with BCrypt password hashing. Public signup strictly forces `role: "fan"`. Admin simulator routes enforce `ROLE_ADMIN`. | `POST /api/auth/signup`, `POST /api/auth/login`, `POST /api/matches/{id}/simulate` |
| **Over Predictions & Leaderboard (M4)** | 0-indexed over predictions (`0-5`, `6-10`, `11+`, shown 1-indexed in UI). Locks started/past overs (`409`) and prevents duplicates (`409`). Atomically scores on over completion (`10` exact / `3` adjacent / `0` opposite) and broadcasts live rankings over `/ws`. | `POST /api/matches/{id}/predictions`, `GET /api/matches/{id}/predictions/me`, `GET /api/matches/{id}/leaderboard` |
| **AI-Moderated Fan Chat (M5)** | Realtime chat with a thread-safe sliding-window rate limiter (**5 msg / 10s -> `429`**) and 2-tier abuse moderation (English + Hindi/Hinglish/threat regex + Gemini check -> **`422`**, never saved or broadcast). | `POST /api/matches/{id}/chat`, `GET /api/matches/{id}/chat?limit=50` |
| **Grounded AI Assistant & Commentary (M6 & G2)** | Deterministic PostgreSQL Fact Sheet JSON passed to Gemini (`gemini-3.5-flash-lite`) for grounded **Ask the Match** Q&A (refuses off-match/unanswerable questions). Async `@Async("aiExecutor")` commentary (12s cooldown on high-impact balls) and 3-bullet **AI Innings Summaries** never block ball broadcasts. | `POST /api/matches/{id}/ask`, `GET /api/matches/{id}/summaries`, `type: "commentary"`, `type: "innings_summary"` |
| **Mobile-First Single-Origin UI (M7)** | Dark broadcast theme (375px mobile bottom nav, desktop split dashboard), sticky scoreboard, "This Over" pills, skeleton loaders, zero-CLS guards, optimistic chat/prediction pending states, and native `<dialog>` Auth modal served from Spring Boot on one origin. | React 19, Vite 6, Tailwind CSS v4, `frontend/dist` |
| **Bonus: Voice "Ask the Match"** | **Implemented** — Browser Web Speech API (`SpeechRecognition` / `webkitSpeechRecognition`) mobile-safe microphone input with listening pulse, live transcript fill, auto-submit on speech end, and optional `speechSynthesis` Read Aloud toggle. | `frontend/src/components/AskAiTab.jsx` |
| **Bonus: Wicket Push Notifications** | **Implemented** — Accessible **Wicket Alerts** toggle (`krikbuzz_wicket_alerts`) triggering PWA `ServiceWorker.showNotification` (fallback `Notification`) + in-app alert toast on newly arriving live wickets only (deduped by `seq`, never on replay). | `frontend/src/lib/wicketAlerts.js`, `frontend/public/sw.js` |
| **Bonus: Offline PWA Scorecard** | **Implemented** — Installable standalone PWA (`manifest.webmanifest` + App Shell `sw.js` bypassing `/api` & `/ws`) with per-match `localStorage` caching (latest 60 balls, scoreboard, leaderboard, summaries), persistent offline banner, and auto-resync on reconnect. | `frontend/public/manifest.webmanifest`, `frontend/public/sw.js` |
| **G1: Redis Pub/Sub Multi-Instance Scaling** | **Implemented** — Optional lightweight **Jedis 5.2.0** Pub/Sub event bus (`REDIS_URL`, blank defaults to local-only mode) syncing `ball`, `chat`, `leaderboard`, `commentary`, and `innings_summary` across multiple backend instances with `originInstanceId` dedupe, automatic fallback if Redis drops, and `DEMO_SIMULATOR_ENABLED` leader flag. | `MatchEventBus.java`, `docker-compose.scale.yml`, `scripts/verify-scale-pubsub.mjs` |

---

## Demo Accounts & Seeded Matches

Verified directly from [`DatabaseSeeder.java`](backend/src/main/java/com/krikbuzz/live/service/DatabaseSeeder.java):

- **Fan Account (Self-Service):** Click **Sign in → Fan Signup** (`POST /api/auth/signup`) to create a fan account immediately. Public signup always assigns `role: "fan"`.
- **Seeded Admin Account:** Provisioned idempotently at startup from environment variables:
  - `ADMIN_EMAIL` (default: `admin@krikbuzz.live`)
  - `ADMIN_PASSWORD` (configured privately in `.env` locally and Render Environment secrets in production — never committed in source)
- **Seeded Matches:**
  - `demo` — **Mumbai Strikers vs Chennai Royals** (`MUM vs CHE`, T20, Wankhede Stadium, always-live activity-aware simulator)
  - `ind-aus-t20` — **India XI vs Australia XI** (`IND vs AUS`, T20, MCG, Melbourne)

---

## API Contracts

| Method & Path | Auth | Notes |
| --- | --- | --- |
| `GET /api/health` | Public | Returns `200 {"status":"ok"}` |
| `POST /api/auth/signup` | Public | `{ email, password, name }` -> `201 { token, user }` (forced `role: "fan"`, `409` duplicate) |
| `POST /api/auth/login` | Public | `{ email, password }` -> `200 { token, user }` (`401` invalid credentials) |
| `GET /api/matches` | Public | Returns `{ matches: [...] }` with live scoreboard summary |
| `GET /api/matches/{id}` | Public | Match summary + persisted `summaries` |
| `GET /api/matches/{id}/balls?since={seq}` | Public | Returns `{ balls: [...] }` where `seq > since` (`ORDER BY seq ASC`, `400` invalid `since`) |
| `GET /api/matches/{id}/summaries` | Public | Returns `{ summaries: [...] }` (3-bullet G2 innings highlights) |
| `POST /api/matches/{id}/simulate` | Admin | `401` unauth, `403` fan, `404` missing, `200 { ball, scoreboard, match }` |
| `POST /api/matches/{id}/predictions` | Bearer | `{ innings, over, bucket }` (0-indexed `over`; `409` locked/duplicate; `201` record) |
| `GET /api/matches/{id}/predictions/me` | Bearer | Returns `{ predictions: [...] }` for the logged-in user |
| `GET /api/matches/{id}/leaderboard` | Public | Returns `{ leaderboard: [{ userId, name, points, totalPredictions, exactHits }] }` |
| `POST /api/matches/{id}/chat` | Bearer | `{ text }` -> `201` message, `429` rate limit (5/10s), `422` moderation |
| `GET /api/matches/{id}/chat?limit=50` | Public | Returns `{ messages: [...] }` in chronological order |
| `POST /api/matches/{id}/ask` | Public | `{ question }` -> `200 { answer }` (strictly grounded in Fact Sheet JSON) |
| `WS /ws?matchId=<id>&since=<seq>` | Public | Emits JSON frames: `ball`, `commentary`, `leaderboard`, `chat`, `innings_summary` |

---

## Local Setup

### Prerequisites
- Java 21+ JDK (Maven Wrapper included in `backend/`)
- Node.js 20+ (Node 22 recommended for native `WebSocket` load test script)
- Existing root `.env` (see [`.env.example`](.env.example); never commit `.env`)

### Option A — Maven + Vite
```bash
# 1. Build React + Tailwind frontend into frontend/dist
cd frontend
npm ci && npm run build

# 2. Run single-origin Spring Boot server (serves UI, /api/*, and /ws)
cd ../backend
./mvnw spring-boot:run          # Windows: mvnw.cmd spring-boot:run
```
For frontend hot-reload during development, run `npm run dev` in `frontend/` (proxies `/api` and `/ws` to `http://localhost:4000`).

### Option B — Multi-Stage Docker
```bash
docker build -t krikbuzz-live .
docker run --rm -p 3000:3000 --env-file .env krikbuzz-live
```

### Option C — 2-Instance Scale Verification (Redis Pub/Sub — G1)
```bash
docker compose -f docker-compose.scale.yml up --build -d
node scripts/verify-scale-pubsub.mjs
docker compose -f docker-compose.scale.yml down
```
Runs `backend-1` (`:8081`, `DEMO_SIMULATOR_ENABLED=true`) and `backend-2` (`:8082`, `DEMO_SIMULATOR_ENABLED=false`) connected via `redis:7-alpine` (`REDIS_URL=redis://redis:6379`) and verifies both instances broadcast identical monotonic `seq` balls within `< 1000ms` with `0` gaps and `0` duplicates.

---

## Automated Tests

**47 passing automated tests** (**38 Backend JUnit/Integration** + **9 Frontend Vitest**):

```bash
# Backend (38 tests: unit + SpringBootTest integration against Neon PostgreSQL + Redis Pub/Sub bus unit tests)
cd backend
./mvnw -B test                  # Windows: mvnw.cmd -B test

# Frontend (9 unit tests: WS dedupe, commentary patch, 0-indexed over lock/map, offline cache, chase banner, wicket alerts)
cd ../frontend
npm test
```

---

## Live Load Test Verification

Zero-dependency Node 22 native `WebSocket` stress & reconnect-replay verification against the live Render deployment:

```bash
node scripts/load-test-ws.mjs --url=https://krikbuzz-live-hdig.onrender.com --clients=50 --duration=20
```

Headline result: **`50/50 clients connected (100.0%), 0 gaps, 0 duplicates, 5/5 reconnect replay pass, 216.3 ms p50 fan-out spread`**. Full benchmark metrics are in [`ARCHITECTURE.md`](ARCHITECTURE.md#live-production-load-test-benchmark).

---

## AI Usage Log

- **Where AI Tools Assisted:** Boilerplate Spring Boot/React scaffolding, Tailwind UI layout polish, drafting unit/integration test cases, and accelerating iterative debugging of Maven mirror settings and WebSocket test assertions.
- **Human Engineering Ownership:** System HLD/LLD architecture, single-origin migration strategy, concurrency invariants (`ReentrantLock` + PostgreSQL `SELECT ... FOR UPDATE`, commit-before-broadcast, `BUFFERING -> LIVE` reconnect replay state machine), deterministic Fact Sheet anti-hallucination design, Render 512 MB RAM hardening & JVM tuning trade-offs, Gemini quota isolation (activity-aware simulator + 12s high-impact cooldown + circuit breaker), and live production load test verification.
