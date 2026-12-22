import { pool } from './pool.js';

const SCHEMA_SQL = `
CREATE TABLE IF NOT EXISTS users (
  id UUID PRIMARY KEY,
  email TEXT UNIQUE NOT NULL,
  password_hash TEXT NOT NULL,
  name TEXT NOT NULL,
  role TEXT NOT NULL DEFAULT 'fan' CHECK (role IN ('fan', 'admin')),
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS matches (
  id TEXT PRIMARY KEY,
  title TEXT NOT NULL,
  short_title TEXT NOT NULL,
  format TEXT NOT NULL DEFAULT 'T20',
  venue TEXT NOT NULL,
  status TEXT NOT NULL DEFAULT 'live' CHECK (status IN ('scheduled', 'live', 'completed')),
  team_a_code TEXT NOT NULL,
  team_a_name TEXT NOT NULL,
  team_b_code TEXT NOT NULL,
  team_b_name TEXT NOT NULL,
  overs_limit INTEGER NOT NULL DEFAULT 20,
  cycle_id INTEGER NOT NULL DEFAULT 1,
  last_seq INTEGER NOT NULL DEFAULT 0,
  state JSONB NOT NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE IF NOT EXISTS balls (
  id BIGSERIAL PRIMARY KEY,
  match_id TEXT NOT NULL REFERENCES matches(id) ON DELETE CASCADE,
  seq INTEGER NOT NULL,
  cycle_id INTEGER NOT NULL,
  innings INTEGER NOT NULL CHECK (innings IN (1, 2)),
  over_number INTEGER NOT NULL,
  ball_in_over INTEGER NOT NULL,
  over_display TEXT NOT NULL,
  is_legal BOOLEAN NOT NULL,
  runs_bat INTEGER NOT NULL DEFAULT 0,
  runs_extra INTEGER NOT NULL DEFAULT 0,
  runs_total INTEGER NOT NULL,
  extra_type TEXT CHECK (extra_type IN ('WD', 'NB', 'BYE', 'LB') OR extra_type IS NULL),
  is_wicket BOOLEAN NOT NULL DEFAULT FALSE,
  wicket_type TEXT,
  batter_out TEXT,
  batter TEXT NOT NULL,
  non_striker TEXT NOT NULL,
  bowler TEXT NOT NULL,
  event_tag TEXT NOT NULL,
  commentary TEXT NOT NULL,
  scoreboard JSONB NOT NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
  UNIQUE (match_id, seq)
);

CREATE INDEX IF NOT EXISTS idx_balls_match_seq ON balls (match_id, seq ASC);
`;

export async function runMigrations() {
  await pool.query(SCHEMA_SQL);
}
