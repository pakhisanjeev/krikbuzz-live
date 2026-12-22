import path from 'node:path';
import { fileURLToPath } from 'node:url';
import dotenv from 'dotenv';

const __filename = fileURLToPath(import.meta.url);
const __dirname = path.dirname(__filename);

export const ROOT_DIR = path.resolve(__dirname, '../..');
export const FRONTEND_DIST_DIR = path.join(ROOT_DIR, 'frontend', 'dist');

// Load .env from project root without overriding already-set process env vars
dotenv.config({ path: path.join(ROOT_DIR, '.env') });

function parsePositiveInt(value, fallback) {
  const parsed = Number.parseInt(value, 10);
  return Number.isFinite(parsed) && parsed > 0 ? parsed : fallback;
}

function shouldUseSsl(connectionString) {
  if (process.env.PG_SSL === 'false') return false;
  if (process.env.PG_SSL === 'true') return true;
  if (!connectionString) return false;
  try {
    const parsed = new URL(connectionString);
    const host = parsed.hostname.toLowerCase();
    const isLocal = host === 'localhost' || host === '127.0.0.1' || host === '::1';
    if (isLocal && parsed.searchParams.get('sslmode') !== 'require') {
      return false;
    }
    return true;
  } catch {
    return true;
  }
}

export const config = {
  env: process.env.NODE_ENV || 'development',
  port: parsePositiveInt(process.env.PORT, 3000),
  databaseUrl: process.env.DATABASE_URL || '',
  pgSsl: shouldUseSsl(process.env.DATABASE_URL || ''),
  jwtSecret: process.env.JWT_SECRET || '',
  jwtExpiresIn: process.env.JWT_EXPIRES_IN || '7d',
  adminEmail: (process.env.ADMIN_EMAIL || 'admin@krikbuzz.live').trim().toLowerCase(),
  adminPassword: process.env.ADMIN_PASSWORD || '',
  simulatorIntervalMs: parsePositiveInt(process.env.SIMULATOR_INTERVAL_MS, 2500),
  corsOrigins: (process.env.CORS_ORIGIN || '')
    .split(',')
    .map((origin) => origin.trim())
    .filter(Boolean),
};

export function assertRequiredConfig() {
  const missing = [];
  if (!config.databaseUrl) missing.push('DATABASE_URL');
  if (!config.jwtSecret) missing.push('JWT_SECRET');
  if (!config.adminPassword) missing.push('ADMIN_PASSWORD');
  if (missing.length > 0) {
    throw new Error(`Missing required environment variables: ${missing.join(', ')}`);
  }
}
