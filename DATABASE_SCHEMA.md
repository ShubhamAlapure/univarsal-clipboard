# Universal Sync — Database Schema

Migrations live in `backend/supabase/migrations/`:
- `20261223000100_init_schema.sql`
- `20261223000200_rls_and_storage.sql`
- `20261223000300_key_envelope_context_salt.sql`
- `20261223000400_covering_fk_index.sql`

## Tables

### 1. `public.profiles`
| Column | Type | Constraints / Notes |
| --- | --- | --- |
| `id` | `uuid` | PK, FK → `auth.users(id) ON DELETE CASCADE` |
| `email` | `text` | `NOT NULL`, non-empty check |
| `display_name` | `text` | Nullable |
| `avatar_url` | `text` | Nullable |
| `created_at` | `timestamptz` | Default `now()` |
| `updated_at` | `timestamptz` | Auto-updated via `private.set_updated_at()` trigger |

### 2. `public.devices`
| Column | Type | Constraints / Notes |
| --- | --- | --- |
| `id` | `uuid` | PK (`gen_random_uuid()`) |
| `user_id` | `uuid` | FK → `public.profiles(id) ON DELETE CASCADE` |
| `device_name` | `text` | `NOT NULL` (1..120 chars) |
| `platform` | `text` | `'android' | 'macos' | 'ios' | 'windows' | 'linux' | 'web'` |
| `device_public_key` | `text` | Base64 X25519 32-byte public key |
| `app_version` | `text` | Default `'1.0.0'` |
| `device_fingerprint` | `text` | Unique partial index `(user_id, device_fingerprint)` when active |
| `key_version` | `integer` | `>= 1` |
| `last_seen_at` | `timestamptz` | Updated on authenticated device activity |
| `is_active` | `boolean` | Default `true`; `false` when revoked |
| `revoked_at` | `timestamptz` | Timestamp when revoked |
| `created_at` | `timestamptz` | Default `now()` |

### 3. `public.device_pairing_tokens`
- `id` (`uuid` PK), `user_id` (FK → `profiles`), `source_device_id` (FK → `devices`), `target_device_id` (FK → `devices`), `token_hash` (`UNIQUE`), `short_code_hash` (`UNIQUE`), `source_public_key`, `target_public_key`, `wrapped_vault_key`, `wrap_nonce`, `key_version`, `status` (`pending | consumed | completed | expired | revoked`), `expires_at`, `consumed_at`, `completed_at`, `created_at`.

### 4. `public.device_key_envelopes`
- `id` (`uuid` PK), `user_id` (FK → `profiles`), `target_device_id` (FK → `devices`), `sender_device_id` (FK → `devices`), `sender_public_key`, `wrapped_vault_key`, `wrap_nonce`, `context_salt`, `key_version`, `created_at`, unique `(target_device_id, key_version)`.

### 5. `public.clipboard_items`
- `id` (`uuid` PK), `user_id` (FK → `profiles`), `source_device_id` (FK → `devices ON DELETE SET NULL`), `source_device_name`, `content_type` (`text | url | code | image`), `encrypted_content`, `encryption_nonce`, `key_version`, `content_hash`, `storage_path`, `thumbnail_path`, `thumbnail_nonce`, `mime_type`, `file_size`, `image_width`, `image_height`, `is_pinned`, `is_favorite`, `created_at`, `updated_at`, `expires_at`.
- **Indexes**:
  - `clipboard_items_user_id_idx` on `(user_id)`
  - `clipboard_items_source_device_id_idx` on `(source_device_id)`
  - `clipboard_items_created_at_idx` on `(user_id, created_at DESC)`
  - `clipboard_items_content_hash_idx` on `(user_id, content_hash)`
  - `clipboard_items_content_type_idx` on `(user_id, content_type, created_at DESC)`
  - Partial expiration index `clipboard_items_expires_at_idx` on `(expires_at) WHERE expires_at IS NOT NULL AND is_pinned = false`.

### 6. `public.user_settings`
- `id` (`uuid` PK), `user_id` (`UNIQUE` FK → `profiles`), `auto_sync_enabled`, `text_sync_enabled`, `image_sync_enabled`, `wifi_only_images`, `history_retention_days` (`0 | 1 | 7 | 30`, default `7`), `notifications_enabled`, `theme` (`system | light | dark`), `sensitive_content_filter`, `created_at`, `updated_at`.

### 7. `public.device_sync_state`
- `id` (`uuid` PK), `device_id` (`UNIQUE`), `user_id`, `last_received_event_id` (FK → `clipboard_items ON DELETE SET NULL`), `last_sync_at`, `connection_status` (`online | syncing | paused | offline | revoked`), `updated_at`. Composite FK `(device_id, user_id)` → `devices(id, user_id) ON DELETE CASCADE`.

### 8. `public.image_upload_sessions`
- Tracks resumable chunked encrypted image uploads (`total_size <= 26214400`, `received_chunks integer[]`, `status`, `expires_at`).

## Row Level Security & Storage Policies

- All `public.*` tables have `ENABLE ROW LEVEL SECURITY`, zero `anon` grants, and policies restricting `SELECT`, `INSERT`, `UPDATE`, `DELETE` to `TO authenticated` where `(select auth.uid()) = user_id` (or `id` on `profiles`).
- Private Storage bucket `clipboard-images` (`public = false`, `25 MiB` max, `application/octet-stream`) enforces `(storage.foldername(name))[1] = (select auth.uid())::text`.
- Supabase Realtime `realtime.messages` enforces private topic `'user:' || (select auth.uid())::text || ':clipboard'` for `broadcast` and `presence`.
