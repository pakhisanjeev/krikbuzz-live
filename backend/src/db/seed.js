import crypto from 'node:crypto';
import bcrypt from 'bcryptjs';
import { config } from '../config.js';
import { pool } from './pool.js';
import { TEAMS } from '../cricket/teams.js';
import { createInitialMatchState } from '../cricket/engine.js';

export async function seedDatabase() {
  await seedAdminUser();
  await seedMatch({
    id: 'demo',
    title: 'Mumbai Strikers vs Chennai Royals',
    shortTitle: 'MUM vs CHE',
    format: 'T20',
    venue: 'Wankhede Stadium, Mumbai',
    status: 'live',
    teamA: TEAMS.MUM,
    teamB: TEAMS.CHE,
    oversLimit: 20,
  });
  await seedMatch({
    id: 'ind-aus-t20',
    title: 'India XI vs Australia XI',
    shortTitle: 'IND vs AUS',
    format: 'T20',
    venue: 'MCG, Melbourne',
    status: 'scheduled',
    teamA: TEAMS.IND,
    teamB: TEAMS.AUS,
    oversLimit: 20,
  });
}

async function seedAdminUser() {
  const existing = await pool.query('SELECT id, role FROM users WHERE email = $1', [config.adminEmail]);
  if (existing.rowCount === 0) {
    const id = crypto.randomUUID();
    const passwordHash = await bcrypt.hash(config.adminPassword, 10);
    await pool.query(
      `INSERT INTO users (id, email, password_hash, name, role)
       VALUES ($1, $2, $3, $4, 'admin')
       ON CONFLICT (email) DO NOTHING`,
      [id, config.adminEmail, passwordHash, 'Match Admin']
    );
    return;
  }

  // Ensure the seeded admin account retains admin privileges without overwriting custom passwords
  if (existing.rows[0].role !== 'admin') {
    await pool.query("UPDATE users SET role = 'admin' WHERE id = $1", [existing.rows[0].id]);
  }
}

export async function seedMatch({ id, title, shortTitle, format, venue, status, teamA, teamB, oversLimit = 20 }) {
  const initialState = createInitialMatchState({ teamA, teamB, oversLimit, cycleId: 1 });
  await pool.query(
    `INSERT INTO matches (
       id, title, short_title, format, venue, status,
       team_a_code, team_a_name, team_b_code, team_b_name,
       overs_limit, cycle_id, last_seq, state
     ) VALUES ($1,$2,$3,$4,$5,$6,$7,$8,$9,$10,$11,1,0,$12::jsonb)
     ON CONFLICT (id) DO NOTHING`,
    [
      id,
      title,
      shortTitle,
      format,
      venue,
      status,
      teamA.code,
      teamA.name,
      teamB.code,
      teamB.name,
      oversLimit,
      JSON.stringify(initialState),
    ]
  );
}
