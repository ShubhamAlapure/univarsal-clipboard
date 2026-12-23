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

## 4. Live Render Deployment (`universal-sync-backend`)

The backend is deployed on Render (`singapore` region, linked to `https://github.com/ShubhamAlapure/univarsal-clipboard` `main`, `rootDir: backend`):
- **Live Backend URL**: `https://universal-sync-backend.onrender.com` (`wss://universal-sync-backend.onrender.com/ws`)
- **Service ID**: `srv-dclr8fflk1mc73brof6g`
- **Database Connection on Render**: Uses Supabase's IPv4 Session Pooler (`aws-0-ap-south-1.pooler.supabase.com:5432`) with TLS verified against `backend/certs/prod-ca-2021.crt`, because `db.gloldvljxvuvhqjvmlau.supabase.co` is IPv6-only while Render containers use IPv4 egress.
- **Blueprint / Manual Config**: Defined in [render.yaml](render.yaml) (`buildCommand: npm ci --include=dev && npm run build`, `startCommand: npm start`, `healthCheckPath: /health`, `TRUST_PROXY=1`). Both the macOS and Android apps default to `https://universal-sync-backend.onrender.com`.
  > Note: Render's `free` plan spins down after 15 minutes of inactivity (dropping idle `/ws` sockets until the next request); switch `plan` to `starter` for always-on WebSocket sync.
