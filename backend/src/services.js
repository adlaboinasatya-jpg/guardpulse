import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import { db, SECURE_MEDIA_DIR } from './db.js';

const MAX_PHOTO_BYTES = 5 * 1024 * 1024;

export function saveSecureImage(dataUrlOrBase64, label) {
  if (!dataUrlOrBase64 || typeof dataUrlOrBase64 !== 'string') return null;
  const trimmed = dataUrlOrBase64.trim();
  const match = /^data:image\/(jpeg|jpg|png|webp);base64,([A-Za-z0-9+/=\r\n]+)$/i.exec(trimmed);
  const b64 = match ? match[2] : trimmed;
  const buf = Buffer.from(b64, 'base64');
  if (buf.length < 16 || buf.length > MAX_PHOTO_BYTES) {
    throw new Error(`${label} image rejected: invalid size (${buf.length} bytes).`);
  }

  // Magic-byte verification — never trust filename or Content-Type header alone
  const isJpeg = buf[0] === 0xff && buf[1] === 0xd8 && buf[2] === 0xff;
  const isPng = buf[0] === 0x89 && buf[1] === 0x50 && buf[2] === 0x4e && buf[3] === 0x47;
  const isWebp = buf.toString('ascii', 0, 4) === 'RIFF' && buf.toString('ascii', 8, 12) === 'WEBP';
  if (!isJpeg && !isPng && !isWebp) {
    throw new Error(`${label} image rejected: invalid image signature.`);
  }

  const ext = isPng ? 'png' : isWebp ? 'webp' : 'jpg';
  const fileName = `${Date.now()}_${label}_${crypto.randomBytes(8).toString('hex')}.${ext}`;
  fs.writeFileSync(path.join(SECURE_MEDIA_DIR, fileName), buf);
  return fileName;
}

export async function sendSmsAndLog({ deviceId, eventId = null, recipientMobile, title, body }) {
  const sid = process.env.TWILIO_ACCOUNT_SID || '';
  const auth = process.env.TWILIO_AUTH_TOKEN || '';
  const from = process.env.TWILIO_FROM_NUMBER || '';
  const fast2sms = process.env.FAST2SMS_API_KEY || '';

  let channel = 'local_outbox';
  let deliveryStatus = 'logged_local_dev (configure TWILIO_* or FAST2SMS_API_KEY for live SMS)';

  if (sid && auth && from) {
    channel = 'twilio_sms';
    try {
      const basic = Buffer.from(`${sid}:${auth}`).toString('base64');
      const params = new URLSearchParams({ To: recipientMobile, From: from, Body: body });
      const resp = await fetch(`https://api.twilio.com/2010-04-01/Accounts/${sid}/Messages.json`, {
        method: 'POST',
        headers: {
          Authorization: `Basic ${basic}`,
          'Content-Type': 'application/x-www-form-urlencoded',
        },
        body: params.toString(),
      });
      deliveryStatus = resp.ok ? 'sent' : `failed_http_${resp.status}`;
    } catch (err) {
      deliveryStatus = `failed_${err.message}`;
    }
  } else if (fast2sms) {
    channel = 'fast2sms';
    try {
      const digits = recipientMobile.replace(/\D/g, '').slice(-10);
      const resp = await fetch('https://www.fast2sms.com/dev/bulkV2', {
        method: 'POST',
        headers: { authorization: fast2sms, 'Content-Type': 'application/json' },
        body: JSON.stringify({ route: 'q', message: body, language: 'english', numbers: digits }),
      });
      deliveryStatus = resp.ok ? 'sent' : `failed_http_${resp.status}`;
    } catch (err) {
      deliveryStatus = `failed_${err.message}`;
    }
  }

  const now = new Date().toISOString();
  const info = db
    .prepare(
      `INSERT INTO notifications (device_id, event_id, recipient_mobile, channel, title, body, delivery_status, created_at)
       VALUES (?, ?, ?, ?, ?, ?, ?, ?)`
    )
    .run(deviceId, eventId, recipientMobile, channel, title, body, deliveryStatus, now);

  return {
    id: Number(info.lastInsertRowid),
    channel,
    deliveryStatus,
    sentLive: deliveryStatus === 'sent',
  };
}
