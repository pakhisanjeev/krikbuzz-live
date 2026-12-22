import crypto from 'node:crypto';
import bcrypt from 'bcryptjs';
import jwt from 'jsonwebtoken';
import { config } from '../config.js';
import { pool } from '../db/pool.js';

function sanitizeUser(row) {
  return {
    id: row.id,
    email: row.email,
    name: row.name,
    role: row.role,
  };
}

function signToken(user) {
  return jwt.sign(
    { sub: user.id, email: user.email, name: user.name, role: user.role },
    config.jwtSecret,
    { expiresIn: config.jwtExpiresIn }
  );
}

function createHttpError(status, message) {
  const err = new Error(message);
  err.status = status;
  return err;
}

export async function signup({ email, password, name }) {
  const cleanEmail = typeof email === 'string' ? email.trim().toLowerCase() : '';
  const cleanName = typeof name === 'string' ? name.trim() : '';
  const rawPassword = typeof password === 'string' ? password : '';

  if (!cleanEmail || !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(cleanEmail)) {
    throw createHttpError(400, 'A valid email address is required.');
  }
  if (rawPassword.length < 6) {
    throw createHttpError(400, 'Password must be at least 6 characters long.');
  }
  if (!cleanName) {
    throw createHttpError(400, 'Name is required.');
  }

  const passwordHash = await bcrypt.hash(rawPassword, 10);
  const id = crypto.randomUUID();

  try {
    // Role is ALWAYS forced to 'fan' on public signup
    const result = await pool.query(
      `INSERT INTO users (id, email, password_hash, name, role)
       VALUES ($1, $2, $3, $4, 'fan')
       RETURNING id, email, name, role`,
      [id, cleanEmail, passwordHash, cleanName]
    );
    const user = sanitizeUser(result.rows[0]);
    const token = signToken(user);
    return { token, user };
  } catch (err) {
    if (err.code === '23505') {
      throw createHttpError(409, 'An account with this email already exists.');
    }
    throw err;
  }
}

export async function login({ email, password }) {
  const cleanEmail = typeof email === 'string' ? email.trim().toLowerCase() : '';
  const rawPassword = typeof password === 'string' ? password : '';

  if (!cleanEmail || !rawPassword) {
    throw createHttpError(400, 'Email and password are required.');
  }

  const result = await pool.query(
    'SELECT id, email, password_hash, name, role FROM users WHERE email = $1',
    [cleanEmail]
  );

  if (result.rowCount === 0) {
    throw createHttpError(401, 'Invalid email or password.');
  }

  const row = result.rows[0];
  const valid = await bcrypt.compare(rawPassword, row.password_hash);
  if (!valid) {
    throw createHttpError(401, 'Invalid email or password.');
  }

  const user = sanitizeUser(row);
  const token = signToken(user);
  return { token, user };
}

export function verifyToken(token) {
  return jwt.verify(token, config.jwtSecret);
}

export function requireAuth(req, res, next) {
  const header = req.headers.authorization || '';
  if (!header.startsWith('Bearer ')) {
    return res.status(401).json({ error: 'Authentication required.' });
  }
  const token = header.slice('Bearer '.length).trim();
  if (!token) {
    return res.status(401).json({ error: 'Authentication required.' });
  }
  try {
    const payload = verifyToken(token);
    req.user = {
      id: payload.sub,
      email: payload.email,
      name: payload.name,
      role: payload.role,
    };
    return next();
  } catch {
    return res.status(401).json({ error: 'Invalid or expired token.' });
  }
}

export function requireRole(expectedRole) {
  return (req, res, next) => {
    if (!req.user) {
      return res.status(401).json({ error: 'Authentication required.' });
    }
    if (req.user.role !== expectedRole) {
      return res.status(403).json({ error: `Forbidden: ${expectedRole} role required.` });
    }
    return next();
  };
}
