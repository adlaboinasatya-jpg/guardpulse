# GuardPulse — Anti-Theft Protection & Parent Monitoring Platform

Rebranded **GuardPulse** with custom vector shield-pulse-camera icon, **Midnight Aurora** theme, **3D startup splash animation**, **PWA support** (mobile/tablet/desktop), and **live Parent-only location monitoring**.

## Components
- **`backend/`** — Node.js + Express + SQLite API **and** built-in interactive web console served at `/` (`public/index.html`, `public/icon.svg`, `public/manifest.json`).
  - Live location pings (`POST /api/user/location-ping`) are **hidden from the User Device Dashboard** and displayed **exclusively on the authorized Parent Monitoring Dashboard** with embedded interactive OpenStreetMap + Google Maps link.
  - Parent-only OTP password recovery (`scrypt` salted hashes, 10-min expiry, 60 s resend cooldown, max 5 attempts, old-password & session invalidation, parent notification).
  - Authenticated front/rear camera evidence access (unauthorized parents blocked with HTTP `403`).
- **`android/`** — Two native **Kotlin + Jetpack Compose + Material 3** Android apps:
  - `:user-app` (`com.mobileguardian.user`) — `ShutdownAccessibilityService`, `GuardianDeviceAdminReceiver`, `ShutdownBroadcastReceiver`, `DualCameraCapturer` (CameraX), `EncryptedSharedPreferences`.
  - `:parent-app` (`com.mobileguardian.parent`) — Separate parent dashboard with pairing-code link, protected media viewer, and Google Maps links.
- **`supabase_schema.sql`** — Ready-to-run PostgreSQL schema + RLS policies for Supabase Free tier.
- **`render.yaml`** — Free-tier Render Blueprint (`plan: free`) for instant public HTTPS hosting.
- **`.github/workflows/build-apks.yml`** — GitHub Actions workflow compiling both User & Parent APKs in the cloud.

## Run Locally
```powershell
npm --prefix backend start
# Open http://localhost:4520/

# Run 10-point automated security test suite:
node scripts/e2e-test.mjs
```

## Public Deployment (GitHub + Supabase + Render Free)
1. **GitHub:** Create an empty public repo named **`guardpulse`** at https://github.com/new (under `adlaboinasatya-jpg`), then run:
   ```powershell
   cd mobile-guardian
   git remote add origin https://github.com/adlaboinasatya-jpg/guardpulse.git
   git push -u origin main
   ```
2. **Supabase (Free Tier):**
   - Open your Supabase project (or create a new free project) → **SQL Editor** → paste and run **`supabase_schema.sql`**.
   - Open **Storage → New Bucket** → name it **`guardpulse-media`** → keep **Public = OFF**.
3. **Render (Free Tier):**
   - Open https://dashboard.render.com → **New → Blueprint** → connect **`adlaboinasatya-jpg/guardpulse`**.
   - `render.yaml` already sets `plan: free`. Add your `SUPABASE_URL` and `SUPABASE_SERVICE_ROLE_KEY` (and optional `TWILIO_*` / `FAST2SMS_API_KEY` for live carrier SMS).
   - Once deployed, Render gives you your public HTTPS link (e.g., `https://guardpulse-api.onrender.com`) usable on **any mobile, tablet, or laptop**!
   - *(Tip: On HTTPS, mobile browsers unlock live GPS and Front + Rear cameras automatically.)*
