# Deployment Guide — Backend & Supabase

## 1. Provisioned Supabase Project (`universal-sync`)

A dedicated Supabase project has been provisioned and migrated in `ap-south-1`:
- **Project ID / Ref**: `gloldvljxvuvhqjvmlau`
- **API URL**: `https://gloldvljxvuvhqjvmlau.supabase.co`
- **Migrations Applied**: `init_schema`, `rls_and_storage`, `key_envelope_context_salt`, `covering_fk_index`
- **Private Storage Bucket**: `clipboard-images` (`public = false`, `25 MiB` max, `application/octet-stream`)
- **Edge Function Deployed**: `cleanup-expired-clipboard` (v2, fail-closed auth requiring `x-cron-secret` or `Bearer <SUPABASE_SERVICE_ROLE_KEY>`)

If linking or deploying to another Supabase project, apply all migrations in `backend/supabase/migrations/`:
   - `20261223000100_init_schema.sql`
   - `20261223000200_rls_and_storage.sql`
   - `20261223000300_key_envelope_context_salt.sql`
   - `20261223000400_covering_fk_index.sql`
   Using Supabase CLI:
   ```bash
   cd backend
   supabase link --project-ref <your-project-ref>
   supabase db push
   ```
3. Verify in Supabase Dashboard:
   - **Database → Tables**: `profiles`, `devices`, `device_pairing_tokens`, `device_key_envelopes`, `clipboard_items`, `user_settings`, `device_sync_state`, `image_upload_sessions` all exist with RLS enabled.
   - **Storage → Buckets**: `clipboard-images` exists with **Public = OFF** (private).
   - **Realtime → Settings**: Disable public channel access to enforce `realtime.messages` RLS on private channels (`user:<uid>:clipboard`).
4. Deploy and schedule the cleanup Edge Function:
   ```bash
   supabase functions deploy cleanup-expired-clipboard --no-verify-jwt
   supabase secrets set CLEANUP_CRON_SECRET=<strong-random-secret>
   ```
   > Note: `pg_cron` (`1.6.4`) and `pg_net` (`0.20.4`) are available on `gloldvljxvuvhqjvmlau` but not enabled by default (`installed_version = null`). Enable both in **Database → Extensions** (or via SQL migration) and store the shared secret in **Supabase Vault** before scheduling hourly cleanup:
   ```sql
   SELECT cron.schedule(
     'cleanup-expired-clipboard-hourly',
     '0 * * * *',
     $$
     SELECT net.http_post(
       url := 'https://gloldvljxvuvhqjvmlau.supabase.co/functions/v1/cleanup-expired-clipboard',
       headers := jsonb_build_object(
         'Content-Type', 'application/json',
         'x-cron-secret', (SELECT decrypted_secret FROM vault.decrypted_secrets WHERE name = 'cleanup_cron_secret')
       ),
       body := '{}'::jsonb
     );
     $$
   );
   ```

## 2. Backend Environment Variables (`backend/.env`)

Copy `backend/.env.example` to `backend/.env`:

```env
PORT=3001
NODE_ENV=production
LOG_LEVEL=info

SUPABASE_URL=https://<your-project-ref>.supabase.co
SUPABASE_PUBLISHABLE_KEY=sb_publishable_...
SUPABASE_SERVICE_ROLE_KEY=sb_secret_...   # Keep strictly server-side!
DATABASE_URL=postgresql://postgres.<ref>:<password>@aws-0-<region>.pooler.supabase.com:6543/postgres

STORAGE_PROVIDER=supabase
SUPABASE_STORAGE_BUCKET=clipboard-images
MAX_IMAGE_SIZE_BYTES=26214400
CLIPBOARD_MAX_TEXT_BYTES=1048576
DEFAULT_RETENTION_DAYS=7
AUTH_MODE=supabase
ALLOWED_ORIGINS=https://your-domain.example
```

> **Security Warning**: Never copy `SUPABASE_SERVICE_ROLE_KEY` or `DATABASE_URL` into Android or macOS client apps. Clients only use `SUPABASE_URL`, `SUPABASE_PUBLISHABLE_KEY`, and your backend HTTPS URL.

## 3. Running the Backend Server

```bash
cd backend
npm ci
npm run build
npm start
```

Deploy behind a TLS-terminating reverse proxy (Nginx, Caddy, Fly.io, Railway, Render, or Cloud Run) with WebSocket upgrade headers (`Upgrade`, `Connection`) enabled for `/ws`.

## 4. Deploying on Render (`render.yaml`)

A Render Blueprint is included at `render.yaml` (targeting `rootDir: backend`, `singapore` region near `ap-south-1`, and `healthCheckPath: /health`).

1. Initialize and push this repository to GitHub/GitLab (`.gitignore` already excludes `backend/.env` and build artifacts):
   ```bash
   git init && git add . && git commit -m "Initial Universal Sync"
   ```
2. In Render Dashboard, click **New + → Blueprint** and select the repository (or create a **Web Service** with `Root Directory: backend`, `Build Command: npm ci --include=dev && npm run build`, `Start Command: npm start`, `Health Check Path: /health`).
   > Using `--include=dev` ensures `typescript` (`tsc`) installs even when `NODE_ENV=production` is set during build.
3. Fill in the two secret environment variables prompted by Render (`sync: false`):
   - `SUPABASE_SERVICE_ROLE_KEY`: your `sb_secret_...` key from **Supabase Dashboard → Settings → API Keys**.
   - `DATABASE_URL`: copy the **Session pooler** URI from **Supabase Dashboard → Connect → Method: Session pooler** (not `db.<ref>.supabase.co`, because Render containers use IPv4 egress while Supabase direct DB hosts are IPv6-only unless the IPv4 add-on is enabled). TLS uses `backend/certs/prod-ca-2021.crt` automatically.
4. Once live at `https://<your-service>.onrender.com`, set that URL as **Backend URL** in both the macOS and Android app Settings (clients automatically switch `https://` to `wss://` for `/ws`).
   > Note: Render's `free` plan spins down after 15 minutes of inactivity (dropping idle `/ws` sockets until the next request); switch `plan` to `starter` for always-on WebSocket sync.
