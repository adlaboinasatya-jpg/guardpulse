import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { DatabaseSync } from 'node:sqlite';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
export const DATA_DIR = path.resolve(__dirname, '..', 'data');
export const SECURE_MEDIA_DIR = path.join(DATA_DIR, 'secure_media');
fs.mkdirSync(SECURE_MEDIA_DIR, { recursive: true });

export const db = new DatabaseSync(path.join(DATA_DIR, 'mobile_guardian.db'));
db.exec('PRAGMA journal_mode = WAL;');
db.exec('PRAGMA foreign_keys = ON;');

db.exec(`
  CREATE TABLE IF NOT EXISTS user_devices (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    full_name TEXT NOT NULL,
    mobile_number TEXT NOT NULL UNIQUE,
    email TEXT NOT NULL,
    device_manufacturer TEXT NOT NULL DEFAULT 'Android',
    device_model TEXT NOT NULL DEFAULT 'Smartphone',
    android_version TEXT NOT NULL DEFAULT 'Unknown',
    parent_mobile TEXT NOT NULL,
    parent_verified INTEGER NOT NULL DEFAULT 0,
    password_hash TEXT NOT NULL,
    password_salt TEXT NOT NULL,
    password_updated_at TEXT NOT NULL,
    protection_enabled INTEGER NOT NULL DEFAULT 1,
    pairing_code TEXT NOT NULL UNIQUE,
    last_seen_at TEXT,
    last_lat REAL,
    last_lng REAL,
    created_at TEXT NOT NULL
  );

  CREATE TABLE IF NOT EXISTS parent_accounts (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    full_name TEXT NOT NULL,
    mobile_number TEXT NOT NULL UNIQUE,
    email TEXT NOT NULL,
    password_hash TEXT NOT NULL,
    password_salt TEXT NOT NULL,
    created_at TEXT NOT NULL
  );

  CREATE TABLE IF NOT EXISTS parent_device_links (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    parent_id INTEGER NOT NULL,
    device_id INTEGER NOT NULL,
    linked_at TEXT NOT NULL,
    UNIQUE(parent_id, device_id),
    FOREIGN KEY (parent_id) REFERENCES parent_accounts(id) ON DELETE CASCADE,
    FOREIGN KEY (device_id) REFERENCES user_devices(id) ON DELETE CASCADE
  );

  CREATE TABLE IF NOT EXISTS sessions (
    token_hash TEXT PRIMARY KEY,
    role TEXT NOT NULL CHECK(role IN ('user', 'parent')),
    subject_id INTEGER NOT NULL,
    expires_at TEXT NOT NULL,
    created_at TEXT NOT NULL
  );

  CREATE TABLE IF NOT EXISTS otp_challenges (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    device_id INTEGER,
    destination_mobile TEXT NOT NULL,
    purpose TEXT NOT NULL CHECK(purpose IN ('parent_verify', 'forgot_password')),
    otp_hash TEXT NOT NULL,
    otp_salt TEXT NOT NULL,
    attempts INTEGER NOT NULL DEFAULT 0,
    max_attempts INTEGER NOT NULL DEFAULT 5,
    resend_count INTEGER NOT NULL DEFAULT 0,
    last_sent_at TEXT NOT NULL,
    expires_at TEXT NOT NULL,
    consumed INTEGER NOT NULL DEFAULT 0,
    created_at TEXT NOT NULL,
    FOREIGN KEY (device_id) REFERENCES user_devices(id) ON DELETE CASCADE
  );

  CREATE TABLE IF NOT EXISTS security_events (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    device_id INTEGER NOT NULL,
    event_type TEXT NOT NULL,
    title TEXT NOT NULL,
    message TEXT NOT NULL,
    latitude REAL,
    longitude REAL,
    accuracy_meters REAL,
    maps_url TEXT,
    front_image_file TEXT,
    rear_image_file TEXT,
    battery_pct INTEGER,
    created_at TEXT NOT NULL,
    FOREIGN KEY (device_id) REFERENCES user_devices(id) ON DELETE CASCADE
  );

  CREATE TABLE IF NOT EXISTS notifications (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    device_id INTEGER NOT NULL,
    event_id INTEGER,
    recipient_mobile TEXT NOT NULL,
    channel TEXT NOT NULL,
    title TEXT NOT NULL,
    body TEXT NOT NULL,
    delivery_status TEXT NOT NULL,
    read_by_parent INTEGER NOT NULL DEFAULT 0,
    created_at TEXT NOT NULL,
    FOREIGN KEY (device_id) REFERENCES user_devices(id) ON DELETE CASCADE,
    FOREIGN KEY (event_id) REFERENCES security_events(id) ON DELETE SET NULL
  );
`);

export function normalizeMobile(raw) {
  return String(raw || '').replace(/[^\d+]/g, '').trim();
}

export function hashSecret(secret) {
  const salt = crypto.randomBytes(16).toString('hex');
  const hash = crypto.scryptSync(String(secret), salt, 64).toString('hex');
  return { hash, salt };
}

export function verifySecret(secret, expectedHash, salt) {
  if (!expectedHash || !salt) return false;
  try {
    const derived = crypto.scryptSync(String(secret), salt, 64);
    const expected = Buffer.from(expectedHash, 'hex');
    return derived.length === expected.length && crypto.timingSafeEqual(derived, expected);
  } catch {
    return false;
  }
}

export function isStrongPassword(password) {
  const s = String(password || '');
  return s.length >= 8 && /[A-Za-z]/.test(s) && /\d/.test(s);
}

export function generatePairingCode() {
  const chars = 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789';
  let out = 'MG-';
  for (let i = 0; i < 6; i += 1) {
    out += chars[crypto.randomInt(0, chars.length)];
  }
  return out;
}

export function createSession(role, subjectId) {
  const rawToken = crypto.randomBytes(32).toString('hex');
  const tokenHash = crypto.createHash('sha256').update(rawToken).digest('hex');
  const hours = Number(process.env.SESSION_EXPIRY_HOURS || 168);
  const now = new Date();
  const expiresAt = new Date(now.getTime() + hours * 3600 * 1000).toISOString();

  db.prepare(
    `INSERT INTO sessions (token_hash, role, subject_id, expires_at, created_at) VALUES (?, ?, ?, ?, ?)`
  ).run(tokenHash, role, subjectId, expiresAt, now.toISOString());

  return { token: rawToken, expiresAt };
}

export function revokeAllSessions(role, subjectId) {
  db.prepare(`DELETE FROM sessions WHERE role = ? AND subject_id = ?`).run(role, subjectId);
}

export function resolveSession(rawToken) {
  if (!rawToken) return null;
  const tokenHash = crypto.createHash('sha256').update(String(rawToken)).digest('hex');
  const row = db.prepare(`SELECT * FROM sessions WHERE token_hash = ?`).get(tokenHash);
  if (!row) return null;
  if (new Date(row.expires_at) < new Date()) {
    db.prepare(`DELETE FROM sessions WHERE token_hash = ?`).run(tokenHash);
    return null;
  }
  return row;
}
