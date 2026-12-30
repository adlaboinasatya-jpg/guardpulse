import assert from 'node:assert/strict';

const API = process.env.MG_API || 'http://localhost:4520';
const TINY_PNG =
  'data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==';

async function req(path, { method = 'GET', body, token } = {}) {
  const headers = { 'Content-Type': 'application/json' };
  if (token) headers.Authorization = `Bearer ${token}`;
  const resp = await fetch(`${API}${path}`, {
    method,
    headers,
    body: body ? JSON.stringify(body) : undefined,
  });
  const text = await resp.text();
  let json;
  try {
    json = JSON.parse(text);
  } catch {
    json = { raw: text };
  }
  return { status: resp.status, ok: resp.ok, json };
}

async function run() {
  console.log('=== MOBILE GUARDIAN 10-POINT E2E SECURITY SUITE ===');

  const h = await req('/api/health');
  assert.equal(h.ok, true);
  console.log('✓ 1. Backend API healthy');

  // 2. Pre-registration parent mobile OTP verification
  const pOtp = await req('/api/user/request-parent-verify-otp', {
    method: 'POST',
    body: { parentMobile: '+919876500001' },
  });
  assert.equal(pOtp.ok, true);
  assert.match(pOtp.json.devOtpPreview || '', /^\d{6}$/);

  // 3. Resend cooldown enforced
  const pOtpCooldown = await req('/api/user/request-parent-verify-otp', {
    method: 'POST',
    body: { parentMobile: '+919876500001' },
  });
  assert.equal(pOtpCooldown.status, 429);
  console.log('✓ 2. Parent mobile verification OTP & 60s resend cooldown enforced');

  // 4. Register user with verified parent mobile & strong password
  const reg = await req('/api/user/register', {
    method: 'POST',
    body: {
      fullName: 'Priya Sharma',
      mobileNumber: '+919876500002',
      email: 'priya@example.com',
      deviceManufacturer: 'Samsung',
      deviceModel: 'Galaxy A55',
      androidVersion: '14',
      parentMobile: '+919876500001',
      parentVerifyOtp: pOtp.json.devOtpPreview,
      password: 'OldPassword123',
    },
  });
  assert.equal(reg.status, 201);
  const userToken = reg.json.token;
  const pairingCode = reg.json.device.pairingCode;
  assert.equal(reg.json.device.parentVerified, true);
  console.log(`✓ 3. User device registered with verified parent (Pairing Code: ${pairingCode})`);

  // 5. Reject disabling protection without valid password
  const disBad = await req('/api/user/protection', {
    method: 'POST',
    token: userToken,
    body: { enabled: false, password: 'WrongPassword99' },
  });
  assert.equal(disBad.status, 401);
  console.log('✓ 4. Disabling protection blocked without valid password');

  // 6. Unauthorized shutdown password check + full front/rear camera + GPS + Maps link alert
  const shutBad = await req('/api/user/verify-shutdown-password', {
    method: 'POST',
    token: userToken,
    body: { password: 'WrongPassword99' },
  });
  assert.equal(shutBad.status, 401);
  assert.equal(shutBad.json.triggerSecurityWorkflow, true);

  const evRes = await req('/api/user/security-events/unauthorized-shutdown', {
    method: 'POST',
    token: userToken,
    body: {
      eventType: 'UNAUTHORIZED_SHUTDOWN_ATTEMPT',
      latitude: 17.385044,
      longitude: 78.486671,
      accuracyMeters: 10,
      batteryPct: 74,
      frontImageBase64: TINY_PNG,
      rearImageBase64: TINY_PNG,
    },
  });
  assert.equal(evRes.status, 201);
  assert.equal(evRes.json.event.hasFrontImage, true);
  assert.equal(evRes.json.event.hasRearImage, true);
  assert.match(evRes.json.event.mapsUrl, /maps\.google\.com/);
  const eventId = evRes.json.event.id;
  console.log(`✓ 5. Unauthorized shutdown alert #${eventId} stored front+rear images & Google Maps link`);

  // 7. Reject unauthorized stranger parent trying to link device or access photos
  const strangerReg = await req('/api/parent/register', {
    method: 'POST',
    body: {
      fullName: 'Unauthorized Stranger',
      mobileNumber: '+919999988888',
      email: 'stranger@example.com',
      password: 'StrangerPassword1',
    },
  });
  assert.equal(strangerReg.status, 201);
  const badLink = await req('/api/parent/link-device', {
    method: 'POST',
    token: strangerReg.json.token,
    body: { pairingCode },
  });
  assert.equal(badLink.status, 403);
  const badMedia = await fetch(`${API}/api/parent/events/${eventId}/media/front`, {
    headers: { Authorization: `Bearer ${strangerReg.json.token}` },
  });
  assert.equal(badMedia.status, 403);
  console.log('✓ 6. Unauthorized parent strictly blocked (403) from linking & accessing photos');

  // 8. Register real authorized parent, link device, verify protected media & dashboard access
  const parentReg = await req('/api/parent/register', {
    method: 'POST',
    body: {
      fullName: 'Sunita Sharma',
      mobileNumber: '+919876500001',
      email: 'sunita@example.com',
      password: 'ParentPassword1',
    },
  });
  assert.equal(parentReg.status, 201);
  const parentToken = parentReg.json.token;
  const goodLink = await req('/api/parent/link-device', {
    method: 'POST',
    token: parentToken,
    body: { pairingCode },
  });
  assert.equal(goodLink.ok, true);
  const frontImg = await fetch(`${API}/api/parent/events/${eventId}/media/front`, {
    headers: { Authorization: `Bearer ${parentToken}` },
  });
  const rearImg = await fetch(`${API}/api/parent/events/${eventId}/media/rear`, {
    headers: { Authorization: `Bearer ${parentToken}` },
  });
  assert.equal(frontImg.status, 200);
  assert.equal(rearImg.status, 200);
  console.log('✓ 7. Authorized registered parent linked device & accessed front/rear security images');

  // 9. Forgot Password sends OTP EXCLUSIVELY to registered parent mobile & invalidates old password
  const fpReq = await req('/api/auth/forgot-password/request-otp', {
    method: 'POST',
    body: { userMobileNumber: '+919876500002' },
  });
  assert.equal(fpReq.ok, true);
  assert.equal(fpReq.json.sentExclusivelyToParent, true);
  const fpOtp = fpReq.json.devOtpPreview;

  // Test wrong OTP attempt counter
  const badOtp = await req('/api/auth/forgot-password/reset', {
    method: 'POST',
    body: { userMobileNumber: '+919876500002', otp: '000000', newPassword: 'NewPassword789', confirmPassword: 'NewPassword789' },
  });
  assert.equal(badOtp.status, 401);

  // Reset with valid parent OTP
  const fpReset = await req('/api/auth/forgot-password/reset', {
    method: 'POST',
    body: { userMobileNumber: '+919876500002', otp: fpOtp, newPassword: 'NewPassword789', confirmPassword: 'NewPassword789' },
  });
  assert.equal(fpReset.ok, true);
  console.log('✓ 8. Forgot Password OTP sent exclusively to parent & password reset succeeded');

  // 10. Old password & old session invalidated; new password works; parent notified!
  const oldLogin = await req('/api/user/login', {
    method: 'POST',
    body: { mobileNumber: '+919876500002', password: 'OldPassword123' },
  });
  assert.equal(oldLogin.status, 401);
  const oldSess = await req('/api/user/dashboard', { token: userToken });
  assert.equal(oldSess.status, 401);
  const newLogin = await req('/api/user/login', {
    method: 'POST',
    body: { mobileNumber: '+919876500002', password: 'NewPassword789' },
  });
  assert.equal(newLogin.ok, true);
  console.log('✓ 9. Old password & old sessions invalidated; new password login succeeded');

  const pDash = await req('/api/parent/dashboard', { token: parentToken });
  assert.equal(pDash.ok, true);
  const hasPwChanged = pDash.json.events.some((e) => e.eventType === 'PASSWORD_CHANGED');
  assert.equal(hasPwChanged, true);
  console.log(`✓ 10. Parent dashboard received password-change alert (${pDash.json.events.length} events, ${pDash.json.notifications.length} notifications)`);

  console.log('\nALL 10 MOBILE GUARDIAN SECURITY & E2E CHECKS PASSED 100%!');
}

run().catch((err) => {
  console.error('E2E FAILED:', err);
  process.exit(1);
});
