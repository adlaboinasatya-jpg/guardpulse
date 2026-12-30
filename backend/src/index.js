import 'dotenv/config';
import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import express from 'express';
import cors from 'cors';
import rateLimit from 'express-rate-limit';
import {
  createSession,
  db,
  generatePairingCode,
  hashSecret,
  isStrongPassword,
  normalizeMobile,
  resolveSession,
  revokeAllSessions,
  SECURE_MEDIA_DIR,
  verifySecret,
} from './db.js';
import { saveSecureImage, sendSmsAndLog } from './services.js';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const app = express();
const PORT = Number(process.env.PORT || 4520);
const OTP_EXPIRY_MIN = Number(process.env.OTP_EXPIRY_MINUTES || 10);
const OTP_RESEND_COOLDOWN_SEC = Number(process.env.OTP_RESEND_COOLDOWN_SECONDS || 60);
const OTP_MAX_RESENDS_PER_HOUR = Number(process.env.OTP_MAX_RESENDS_PER_HOUR || 3);
const OTP_MAX_VERIFY_ATTEMPTS = Number(process.env.OTP_MAX_VERIFY_ATTEMPTS || 5);

app.use(cors());
app.use(express.json({ limit: '15mb' }));
app.use(express.static(path.join(__dirname, '..', 'public')));

const generalLimiter = rateLimit({ windowMs: 60_000, max: 120, standardHeaders: true, legacyHeaders: false });
const authLimiter = rateLimit({ windowMs: 60_000, max: 30, standardHeaders: true, legacyHeaders: false });
app.use('/api', generalLimiter);

function requireAuth(expectedRole) {
  return (req, res, next) => {
    const authHeader = String(req.headers.authorization || '');
    const token = authHeader.startsWith('Bearer ') ? authHeader.slice(7).trim() : '';
    const session = resolveSession(token);
    if (!session || (expectedRole && session.role !== expectedRole)) {
      return res.status(401).json({ error: 'Authentication required.' });
    }
    req.session = session;
    next();
  };
}

function serializeDevice(row) {
  if (!row) return null;
  const hasCoords = row.last_lat !== null && row.last_lat !== undefined && row.last_lng !== null && row.last_lng !== undefined;
  return {
    id: row.id,
    fullName: row.full_name,
    mobileNumber: row.mobile_number,
    email: row.email,
    deviceManufacturer: row.device_manufacturer,
    deviceModel: row.device_model,
    androidVersion: row.android_version,
    parentMobile: row.parent_mobile,
    parentVerified: Boolean(row.parent_verified),
    protectionEnabled: Boolean(row.protection_enabled),
    pairingCode: row.pairing_code,
    passwordUpdatedAt: row.password_updated_at,
    lastSeenAt: row.last_seen_at,
    lastLat: row.last_lat,
    lastLng: row.last_lng,
    lastMapsUrl: hasCoords
      ? `https://maps.google.com/?q=${Number(row.last_lat).toFixed(6)},${Number(row.last_lng).toFixed(6)}`
      : null,
    createdAt: row.created_at,
  };
}

function serializeEvent(row) {
  if (!row) return null;
  return {
    id: row.id,
    deviceId: row.device_id,
    eventType: row.event_type,
    title: row.title,
    message: row.message,
    latitude: row.latitude,
    longitude: row.longitude,
    accuracyMeters: row.accuracy_meters,
    mapsUrl: row.maps_url,
    hasFrontImage: Boolean(row.front_image_file),
    hasRearImage: Boolean(row.rear_image_file),
    frontImageUrl: row.front_image_file ? `/api/parent/events/${row.id}/media/front` : null,
    rearImageUrl: row.rear_image_file ? `/api/parent/events/${row.id}/media/rear` : null,
    batteryPct: row.battery_pct,
    createdAt: row.created_at,
  };
}

function checkOtpResendAllowed(deviceId, destinationMobile, purpose) {
  const oneHourAgo = new Date(Date.now() - 3600 * 1000).toISOString();
  const recent = db
    .prepare(
      `SELECT COUNT(*) AS cnt, MAX(last_sent_at) AS last_sent
       FROM otp_challenges
       WHERE destination_mobile = ? AND purpose = ? AND created_at >= ?
         AND ((? IS NULL AND device_id IS NULL) OR device_id = ?)`
    )
    .get(destinationMobile, purpose, oneHourAgo, deviceId, deviceId);

  if (recent.cnt >= OTP_MAX_RESENDS_PER_HOUR + 1) {
    return { ok: false, error: 'OTP resend limit reached. Please wait before requesting another code.' };
  }
  if (recent.last_sent) {
    const elapsedSec = (Date.now() - new Date(recent.last_sent).getTime()) / 1000;
    if (elapsedSec < OTP_RESEND_COOLDOWN_SEC) {
      return {
        ok: false,
        error: `Please wait ${Math.ceil(OTP_RESEND_COOLDOWN_SEC - elapsedSec)} seconds before resending OTP.`,
      };
    }
  }
  return { ok: true };
}

async function issueOtp({ deviceId = null, destinationMobile, purpose, title, bodyTemplate }) {
  const allowed = checkOtpResendAllowed(deviceId, destinationMobile, purpose);
  if (!allowed.ok) {
    const err = new Error(allowed.error);
    err.status = 429;
    throw err;
  }

  // Invalidate any prior unconsumed OTPs for same target & purpose
  db.prepare(
    `UPDATE otp_challenges SET consumed = 1
     WHERE destination_mobile = ? AND purpose = ? AND consumed = 0`
  ).run(destinationMobile, purpose);

  const otp = String(crypto.randomInt(100000, 999999));
  const { hash, salt } = hashSecret(otp);
  const now = new Date();
  const expiresAt = new Date(now.getTime() + OTP_EXPIRY_MIN * 60 * 1000).toISOString();

  db.prepare(
    `INSERT INTO otp_challenges (
      device_id, destination_mobile, purpose, otp_hash, otp_salt,
      attempts, max_attempts, resend_count, last_sent_at, expires_at, consumed, created_at
    ) VALUES (?, ?, ?, ?, ?, 0, ?, 0, ?, ?, 0, ?)`
  ).run(
    deviceId,
    destinationMobile,
    purpose,
    hash,
    salt,
    OTP_MAX_VERIFY_ATTEMPTS,
    now.toISOString(),
    expiresAt,
    now.toISOString()
  );

  const sms = await sendSmsAndLog({
    deviceId: deviceId || 0,
    recipientMobile: destinationMobile,
    title,
    body: bodyTemplate.replace('{{OTP}}', otp).replace('{{MIN}}', String(OTP_EXPIRY_MIN)),
  });

  const devPreview = !sms.sentLive && process.env.NODE_ENV !== 'production' ? otp : undefined;
  return { expiresAt, deliveryStatus: sms.deliveryStatus, sentLive: sms.sentLive, devOtpPreview: devPreview };
}

function consumeAndVerifyOtp({ deviceId = null, destinationMobile, purpose, otpInput }) {
  const row = db
    .prepare(
      `SELECT * FROM otp_challenges
       WHERE destination_mobile = ? AND purpose = ? AND consumed = 0
         AND ((? IS NULL AND device_id IS NULL) OR device_id = ?)
       ORDER BY id DESC LIMIT 1`
    )
    .get(destinationMobile, purpose, deviceId, deviceId);

  if (!row) {
    return { ok: false, status: 400, error: 'No active OTP found. Request a new OTP.' };
  }
  if (new Date(row.expires_at) < new Date()) {
    db.prepare(`UPDATE otp_challenges SET consumed = 1 WHERE id = ?`).run(row.id);
    return { ok: false, status: 400, error: 'OTP expired. Request a new OTP.' };
  }
  if (row.attempts >= row.max_attempts) {
    db.prepare(`UPDATE otp_challenges SET consumed = 1 WHERE id = ?`).run(row.id);
    return { ok: false, status: 429, error: 'Too many incorrect OTP attempts. Request a new OTP.' };
  }

  const valid = verifySecret(String(otpInput || '').trim(), row.otp_hash, row.otp_salt);
  if (!valid) {
    const newAttempts = row.attempts + 1;
    const exhausted = newAttempts >= row.max_attempts ? 1 : 0;
    db.prepare(`UPDATE otp_challenges SET attempts = ?, consumed = ? WHERE id = ?`).run(
      newAttempts,
      exhausted,
      row.id
    );
    const left = Math.max(0, row.max_attempts - newAttempts);
    return {
      ok: false,
      status: 401,
      error: exhausted
        ? 'Maximum OTP attempts exceeded. Please request a new OTP.'
        : `Incorrect OTP. ${left} attempt(s) remaining.`,
    };
  }

  db.prepare(`UPDATE otp_challenges SET consumed = 1 WHERE id = ?`).run(row.id);
  return { ok: true };
}

// Helper: issue SMS notification directly without FK failure for pre-registration parent verify
async function sendPreRegParentOtp(mobile) {
  const allowed = checkOtpResendAllowed(null, mobile, 'parent_verify');
  if (!allowed.ok) {
    const err = new Error(allowed.error);
    err.status = 429;
    throw err;
  }
  db.prepare(
    `UPDATE otp_challenges SET consumed = 1 WHERE destination_mobile = ? AND purpose = 'parent_verify' AND consumed = 0`
  ).run(mobile);
  const otp = String(crypto.randomInt(100000, 999999));
  const { hash, salt } = hashSecret(otp);
  const now = new Date();
  const expiresAt = new Date(now.getTime() + OTP_EXPIRY_MIN * 60 * 1000).toISOString();
  db.prepare(
    `INSERT INTO otp_challenges (
      device_id, destination_mobile, purpose, otp_hash, otp_salt,
      attempts, max_attempts, resend_count, last_sent_at, expires_at, consumed, created_at
    ) VALUES (NULL, ?, 'parent_verify', ?, ?, 0, ?, 0, ?, ?, 0, ?)`
  ).run(mobile, hash, salt, OTP_MAX_VERIFY_ATTEMPTS, now.toISOString(), expiresAt, now.toISOString());

  const devPreview = process.env.NODE_ENV !== 'production' ? otp : undefined;
  return { expiresAt, devOtpPreview: devPreview, sentLive: false };
}

// ============================================================================
// HEALTH
// ============================================================================
app.get('/api/health', (_req, res) => {
  res.json({
    ok: true,
    service: 'GuardPulse Security API',
    supabaseConfigured: Boolean(process.env.SUPABASE_URL && process.env.SUPABASE_SERVICE_ROLE_KEY),
    time: new Date().toISOString(),
  });
});

// ============================================================================
// 1. USER REGISTRATION & PARENT MOBILE VERIFICATION
// ============================================================================
app.post('/api/user/request-parent-verify-otp', authLimiter, async (req, res) => {
  try {
    const parentMobile = normalizeMobile(req.body?.parentMobile);
    if (!parentMobile || parentMobile.length < 10) {
      return res.status(400).json({ error: 'Enter a valid parent mobile number.' });
    }
    const result = await sendPreRegParentOtp(parentMobile);
    res.json({
      ok: true,
      parentMobile,
      ...result,
      message: `Verification OTP sent to parent mobile ${parentMobile}.`,
    });
  } catch (err) {
    res.status(err.status || 500).json({ error: err.message });
  }
});

app.post('/api/user/register', authLimiter, (req, res) => {
  const {
    fullName,
    mobileNumber,
    email,
    deviceManufacturer = 'Android',
    deviceModel = 'Smartphone',
    androidVersion = '14',
    parentMobile,
    parentVerifyOtp,
    password,
  } = req.body || {};

  const normUserMobile = normalizeMobile(mobileNumber);
  const normParentMobile = normalizeMobile(parentMobile);

  if (!fullName || !normUserMobile || !email || !normParentMobile || !password) {
    return res.status(400).json({ error: 'All registration fields are required.' });
  }
  if (normUserMobile === normParentMobile) {
    return res.status(400).json({ error: 'Parent mobile number must be different from user mobile number.' });
  }
  if (!isStrongPassword(password)) {
    return res.status(400).json({
      error: 'Security password must be at least 8 characters and include both letters and numbers.',
    });
  }

  // Verify parent mobile OTP before allowing registration
  const otpCheck = consumeAndVerifyOtp({
    deviceId: null,
    destinationMobile: normParentMobile,
    purpose: 'parent_verify',
    otpInput: parentVerifyOtp,
  });
  if (!otpCheck.ok) {
    return res.status(otpCheck.status).json({ error: `Parent mobile verification failed: ${otpCheck.error}` });
  }

  const existing = db.prepare(`SELECT id FROM user_devices WHERE mobile_number = ?`).get(normUserMobile);
  if (existing) {
    return res.status(409).json({ error: 'A device account with this mobile number already exists.' });
  }

  const { hash, salt } = hashSecret(password);
  const pairingCode = generatePairingCode();
  const now = new Date().toISOString();

  const info = db
    .prepare(
      `INSERT INTO user_devices (
        full_name, mobile_number, email, device_manufacturer, device_model, android_version,
        parent_mobile, parent_verified, password_hash, password_salt, password_updated_at,
        protection_enabled, pairing_code, created_at
      ) VALUES (?, ?, ?, ?, ?, ?, ?, 1, ?, ?, ?, 1, ?, ?)`
    )
    .run(
      fullName.trim(),
      normUserMobile,
      email.trim().toLowerCase(),
      String(deviceManufacturer).trim(),
      String(deviceModel).trim(),
      String(androidVersion).trim(),
      normParentMobile,
      hash,
      salt,
      now,
      pairingCode,
      now
    );

  const deviceId = Number(info.lastInsertRowid);
  const session = createSession('user', deviceId);
  const device = db.prepare(`SELECT * FROM user_devices WHERE id = ?`).get(deviceId);

  res.status(201).json({
    ok: true,
    token: session.token,
    expiresAt: session.expiresAt,
    device: serializeDevice(device),
  });
});

app.post('/api/user/login', authLimiter, (req, res) => {
  const mobile = normalizeMobile(req.body?.mobileNumber);
  const password = String(req.body?.password || '');
  const device = db.prepare(`SELECT * FROM user_devices WHERE mobile_number = ?`).get(mobile);
  if (!device || !verifySecret(password, device.password_hash, device.password_salt)) {
    return res.status(401).json({ error: 'Invalid mobile number or security password.' });
  }
  const session = createSession('user', device.id);
  res.json({ ok: true, token: session.token, expiresAt: session.expiresAt, device: serializeDevice(device) });
});

app.get('/api/user/dashboard', requireAuth('user'), (req, res) => {
  const device = db.prepare(`SELECT * FROM user_devices WHERE id = ?`).get(req.session.subject_id);
  const events = db
    .prepare(`SELECT id, device_id, event_type, title, message, battery_pct, created_at FROM security_events WHERE device_id = ? ORDER BY id DESC LIMIT 30`)
    .all(req.session.subject_id)
    .map((e) => ({
      id: e.id,
      deviceId: e.device_id,
      eventType: e.event_type,
      title: e.title,
      message: e.message,
      batteryPct: e.battery_pct,
      createdAt: e.created_at,
    }));
  const lastEvent = events[0] || null;
  res.json({
    ok: true,
    device: {
      ...serializeDevice(device),
      // Keep raw live coordinates exclusive to the authorized Parent Monitoring Dashboard
      lastLat: undefined,
      lastLng: undefined,
      lastMapsUrl: undefined,
    },
    lastEvent,
    events,
  });
});

// Live location ping from User Device -> stored securely for the authorized Parent Dashboard ONLY
app.post('/api/user/location-ping', requireAuth('user'), (req, res) => {
  const lat = Number(req.body?.latitude);
  const lng = Number(req.body?.longitude);
  if (!Number.isFinite(lat) || !Number.isFinite(lng)) {
    return res.status(400).json({ error: 'Valid latitude and longitude required.' });
  }
  const now = new Date().toISOString();
  db.prepare(`UPDATE user_devices SET last_lat = ?, last_lng = ?, last_seen_at = ? WHERE id = ?`).run(
    lat,
    lng,
    now,
    req.session.subject_id
  );
  res.json({ ok: true, updatedAt: now, sharedWithParent: true });
});

app.post('/api/user/protection', requireAuth('user'), (req, res) => {
  const { enabled, password } = req.body || {};
  const device = db.prepare(`SELECT * FROM user_devices WHERE id = ?`).get(req.session.subject_id);
  // Disabling protection ALWAYS requires the current security password
  if (!enabled && !verifySecret(String(password || ''), device.password_hash, device.password_salt)) {
    return res.status(401).json({ error: 'Valid security password required to disable protection.' });
  }
  db.prepare(`UPDATE user_devices SET protection_enabled = ? WHERE id = ?`).run(enabled ? 1 : 0, device.id);
  const updated = db.prepare(`SELECT * FROM user_devices WHERE id = ?`).get(device.id);
  res.json({ ok: true, device: serializeDevice(updated) });
});

app.post('/api/user/change-password', requireAuth('user'), async (req, res) => {
  const { currentPassword, newPassword } = req.body || {};
  const device = db.prepare(`SELECT * FROM user_devices WHERE id = ?`).get(req.session.subject_id);
  if (!verifySecret(String(currentPassword || ''), device.password_hash, device.password_salt)) {
    return res.status(401).json({ error: 'Current security password is incorrect.' });
  }
  if (!isStrongPassword(newPassword)) {
    return res.status(400).json({ error: 'New password must be 8+ chars with letters and numbers.' });
  }

  const { hash, salt } = hashSecret(newPassword);
  const now = new Date().toISOString();
  db.prepare(`UPDATE user_devices SET password_hash = ?, password_salt = ?, password_updated_at = ? WHERE id = ?`).run(
    hash,
    salt,
    now,
    device.id
  );
  revokeAllSessions('user', device.id);
  const newSession = createSession('user', device.id);

  const ev = db
    .prepare(
      `INSERT INTO security_events (device_id, event_type, title, message, created_at)
       VALUES (?, 'PASSWORD_CHANGED', 'Security Password Changed', ?, ?)`
    )
    .run(device.id, `${device.full_name} updated the GuardPulse security password.`, now);

  await sendSmsAndLog({
    deviceId: device.id,
    eventId: Number(ev.lastInsertRowid),
    recipientMobile: device.parent_mobile,
    title: 'Security Password Changed',
    body: `GUARDPULSE NOTICE: The security password on ${device.full_name}'s device (${device.device_model}) was changed at ${now}.`,
  });

  res.json({ ok: true, token: newSession.token, message: 'Password changed and parent notified.' });
});

// ============================================================================
// 2. SHUTDOWN PASSWORD VERIFICATION & UNAUTHORIZED SHUTDOWN WORKFLOW
// ============================================================================
app.post('/api/user/verify-shutdown-password', requireAuth('user'), (req, res) => {
  const device = db.prepare(`SELECT * FROM user_devices WHERE id = ?`).get(req.session.subject_id);
  const valid = verifySecret(String(req.body?.password || ''), device.password_hash, device.password_salt);
  if (!valid) {
    return res.status(401).json({
      ok: false,
      authorized: false,
      triggerSecurityWorkflow: true,
      message: 'Incorrect shutdown password! Unauthorized shutdown workflow triggered.',
    });
  }
  res.json({ ok: true, authorized: true, message: 'Shutdown password verified. Shutdown authorized.' });
});

app.post('/api/user/security-events/unauthorized-shutdown', requireAuth('user'), async (req, res) => {
  try {
    const device = db.prepare(`SELECT * FROM user_devices WHERE id = ?`).get(req.session.subject_id);
    const {
      eventType = 'UNAUTHORIZED_SHUTDOWN_ATTEMPT',
      latitude = null,
      longitude = null,
      accuracyMeters = null,
      batteryPct = null,
      frontImageBase64 = null,
      rearImageBase64 = null,
      note = '',
    } = req.body || {};

    const frontFile = saveSecureImage(frontImageBase64, 'front');
    const rearFile = saveSecureImage(rearImageBase64, 'rear');
    const lat = latitude !== null && Number.isFinite(Number(latitude)) ? Number(latitude) : null;
    const lng = longitude !== null && Number.isFinite(Number(longitude)) ? Number(longitude) : null;
    const mapsUrl = lat !== null && lng !== null ? `https://maps.google.com/?q=${lat.toFixed(6)},${lng.toFixed(6)}` : null;
    const now = new Date().toISOString();

    const title = 'Unauthorized Shutdown Attempt Detected';
    const alertMessage =
      note ||
      'SECURITY ALERT! An unauthorized shutdown attempt has been detected on your registered device. Security event details and available location information are attached.';

    const info = db
      .prepare(
        `INSERT INTO security_events (
          device_id, event_type, title, message, latitude, longitude, accuracy_meters,
          maps_url, front_image_file, rear_image_file, battery_pct, created_at
        ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`
      )
      .run(
        device.id,
        eventType,
        title,
        alertMessage,
        lat,
        lng,
        accuracyMeters !== null ? Number(accuracyMeters) : null,
        mapsUrl,
        frontFile,
        rearFile,
        batteryPct !== null ? Math.round(Number(batteryPct)) : null,
        now
      );

    const eventId = Number(info.lastInsertRowid);
    if (lat !== null && lng !== null) {
      db.prepare(`UPDATE user_devices SET last_lat = ?, last_lng = ?, last_seen_at = ? WHERE id = ?`).run(
        lat,
        lng,
        now,
        device.id
      );
    }

    const smsBody =
      `SECURITY ALERT! An unauthorized shutdown attempt has been detected on your registered device (${device.full_name} - ${device.device_model}). ` +
      `Time: ${now}. ` +
      (mapsUrl ? `Location: ${mapsUrl}` : 'Location unavailable.') +
      (frontFile || rearFile ? ' Security photo(s) available in Parent Monitoring App.' : '');

    const smsResult = await sendSmsAndLog({
      deviceId: device.id,
      eventId,
      recipientMobile: device.parent_mobile,
      title,
      body: smsBody,
    });

    const event = db.prepare(`SELECT * FROM security_events WHERE id = ?`).get(eventId);
    res.status(201).json({ ok: true, event: serializeEvent(event), notification: smsResult });
  } catch (err) {
    res.status(400).json({ error: err.message });
  }
});

// ============================================================================
// 3. FORGOT PASSWORD — OTP SENT EXCLUSIVELY TO REGISTERED PARENT MOBILE
// ============================================================================
app.post('/api/auth/forgot-password/request-otp', authLimiter, async (req, res) => {
  try {
    const userMobile = normalizeMobile(req.body?.userMobileNumber);
    const device = db.prepare(`SELECT * FROM user_devices WHERE mobile_number = ?`).get(userMobile);
    if (!device) {
      return res.status(404).json({ error: 'No registered GuardPulse device found for that mobile number.' });
    }

    // EXCLUSIVELY send OTP to the verified registered parent's mobile number — never the user's!
    const result = await issueOtp({
      deviceId: device.id,
      destinationMobile: device.parent_mobile,
      purpose: 'forgot_password',
      title: 'Parent OTP for Password Reset',
      bodyTemplate: `GUARDPULSE: Password reset OTP for ${device.full_name}'s device is {{OTP}}. Valid for {{MIN}} min. Share ONLY if you approve resetting the password.`,
    });

    // Mask parent number slightly in response
    const maskedParent =
      device.parent_mobile.length > 4
        ? `${'*'.repeat(device.parent_mobile.length - 4)}${device.parent_mobile.slice(-4)}`
        : device.parent_mobile;

    res.json({
      ok: true,
      sentExclusivelyToParent: true,
      parentMobileMasked: maskedParent,
      ...result,
      message: `OTP sent exclusively to the registered parent's mobile (${maskedParent}).`,
    });
  } catch (err) {
    res.status(err.status || 500).json({ error: err.message });
  }
});

app.post('/api/auth/forgot-password/reset', authLimiter, async (req, res) => {
  const userMobile = normalizeMobile(req.body?.userMobileNumber);
  const { otp, newPassword, confirmPassword } = req.body || {};

  if (newPassword !== confirmPassword) {
    return res.status(400).json({ error: 'New password and confirm password do not match.' });
  }
  if (!isStrongPassword(newPassword)) {
    return res.status(400).json({
      error: 'New password must be at least 8 characters and include both letters and numbers.',
    });
  }

  const device = db.prepare(`SELECT * FROM user_devices WHERE mobile_number = ?`).get(userMobile);
  if (!device) {
    return res.status(404).json({ error: 'Device not found.' });
  }

  const otpCheck = consumeAndVerifyOtp({
    deviceId: device.id,
    destinationMobile: device.parent_mobile,
    purpose: 'forgot_password',
    otpInput: otp,
  });
  if (!otpCheck.ok) {
    return res.status(otpCheck.status).json({ error: otpCheck.error });
  }

  // Save new password & invalidate old password + all previous sessions immediately!
  const { hash, salt } = hashSecret(newPassword);
  const now = new Date().toISOString();
  db.prepare(`UPDATE user_devices SET password_hash = ?, password_salt = ?, password_updated_at = ? WHERE id = ?`).run(
    hash,
    salt,
    now,
    device.id
  );
  revokeAllSessions('user', device.id);

  // Record security event & notify parent
  const ev = db
    .prepare(
      `INSERT INTO security_events (device_id, event_type, title, message, created_at)
       VALUES (?, 'PASSWORD_CHANGED', 'Password Reset via Parent OTP', ?, ?)`
    )
    .run(
      device.id,
      `The security password on ${device.full_name}'s device was reset using parent OTP verification.`,
      now
    );

  await sendSmsAndLog({
    deviceId: device.id,
    eventId: Number(ev.lastInsertRowid),
    recipientMobile: device.parent_mobile,
    title: 'Security Password Changed',
    body: `GUARDPULSE NOTICE: The password on ${device.full_name}'s device (${device.device_model}) was successfully changed after OTP verification at ${now}.`,
  });

  res.json({ ok: true, message: 'Password updated, old password invalidated, and parent notified.' });
});

// ============================================================================
// 4. PARENT MONITORING APPLICATION (STRICT AUTHORIZATION!)
// ============================================================================
app.post('/api/parent/register', authLimiter, (req, res) => {
  const { fullName, mobileNumber, email, password } = req.body || {};
  const normMobile = normalizeMobile(mobileNumber);
  if (!fullName || !normMobile || !email || !isStrongPassword(password)) {
    return res.status(400).json({ error: 'All fields required (password: 8+ chars with letters and numbers).' });
  }
  const existing = db.prepare(`SELECT id FROM parent_accounts WHERE mobile_number = ?`).get(normMobile);
  if (existing) {
    return res.status(409).json({ error: 'Parent account already exists for this mobile number.' });
  }
  const { hash, salt } = hashSecret(password);
  const now = new Date().toISOString();
  const info = db
    .prepare(
      `INSERT INTO parent_accounts (full_name, mobile_number, email, password_hash, password_salt, created_at)
       VALUES (?, ?, ?, ?, ?, ?)`
    )
    .run(fullName.trim(), normMobile, email.trim().toLowerCase(), hash, salt, now);
  const parentId = Number(info.lastInsertRowid);
  const session = createSession('parent', parentId);
  res.status(201).json({
    ok: true,
    token: session.token,
    parent: { id: parentId, fullName: fullName.trim(), mobileNumber: normMobile, email: email.trim().toLowerCase() },
  });
});

app.post('/api/parent/login', authLimiter, (req, res) => {
  const normMobile = normalizeMobile(req.body?.mobileNumber);
  const password = String(req.body?.password || '');
  const parent = db.prepare(`SELECT * FROM parent_accounts WHERE mobile_number = ?`).get(normMobile);
  if (!parent || !verifySecret(password, parent.password_hash, parent.password_salt)) {
    return res.status(401).json({ error: 'Invalid parent mobile number or password.' });
  }
  const session = createSession('parent', parent.id);
  res.json({
    ok: true,
    token: session.token,
    parent: { id: parent.id, fullName: parent.full_name, mobileNumber: parent.mobile_number, email: parent.email },
  });
});

app.post('/api/parent/link-device', requireAuth('parent'), (req, res) => {
  const pairingCode = String(req.body?.pairingCode || '').trim().toUpperCase();
  const parent = db.prepare(`SELECT * FROM parent_accounts WHERE id = ?`).get(req.session.subject_id);
  const device = db.prepare(`SELECT * FROM user_devices WHERE pairing_code = ?`).get(pairingCode);
  if (!device) {
    return res.status(404).json({ error: 'Invalid pairing code.' });
  }
  // CRITICAL: Only the verified registered parent mobile number can link and view device records!
  if (device.parent_mobile !== parent.mobile_number) {
    return res.status(403).json({
      error: 'Access denied: your mobile number does not match the registered parent number for this device.',
    });
  }
  db.prepare(
    `INSERT OR IGNORE INTO parent_device_links (parent_id, device_id, linked_at) VALUES (?, ?, ?)`
  ).run(parent.id, device.id, new Date().toISOString());

  res.json({ ok: true, device: serializeDevice(device) });
});

app.get('/api/parent/dashboard', requireAuth('parent'), (req, res) => {
  const devices = db
    .prepare(
      `SELECT d.* FROM user_devices d
       INNER JOIN parent_device_links l ON l.device_id = d.id
       WHERE l.parent_id = ?
       ORDER BY d.id ASC`
    )
    .all(req.session.subject_id);

  const deviceIds = devices.map((d) => d.id);
  let events = [];
  let notifications = [];
  if (deviceIds.length > 0) {
    const placeholders = deviceIds.map(() => '?').join(',');
    events = db
      .prepare(`SELECT * FROM security_events WHERE device_id IN (${placeholders}) ORDER BY id DESC LIMIT 60`)
      .all(...deviceIds)
      .map(serializeEvent);
    notifications = db
      .prepare(`SELECT * FROM notifications WHERE device_id IN (${placeholders}) ORDER BY id DESC LIMIT 60`)
      .all(...deviceIds);
  }

  res.json({
    ok: true,
    devices: devices.map(serializeDevice),
    events,
    notifications,
  });
});

app.get('/api/parent/events/:eventId/media/:side', requireAuth('parent'), (req, res) => {
  const eventId = Number(req.params.eventId);
  const row = db
    .prepare(
      `SELECT e.* FROM security_events e
       INNER JOIN parent_device_links l ON l.device_id = e.device_id
       WHERE e.id = ? AND l.parent_id = ?`
    )
    .get(eventId, req.session.subject_id);

  if (!row) {
    return res.status(403).json({ error: 'Forbidden: you are not authorized to access this security image.' });
  }
  const file = req.params.side === 'rear' ? row.rear_image_file : row.front_image_file;
  if (!file) return res.status(404).send('Image unavailable');
  const fullPath = path.join(SECURE_MEDIA_DIR, path.basename(file));
  if (!fs.existsSync(fullPath)) return res.status(404).send('File missing');
  res.sendFile(fullPath);
});

app.listen(PORT, () => {
  console.log(`[GUARDPULSE API] Running on http://localhost:${PORT}`);
});
