# Universal Sync — System Architecture

## 1. High-Level Topology

Universal Sync uses a zero-plaintext-server architecture across three tiers:

1. **Native Clients (`android/` and `macos/`)**
   - Hold the user's Supabase Auth JWT session (via Android Keystore / macOS Keychain).
   - Generate and store device X25519 identity keypairs locally (private keys never leave hardware/OS secure enclaves).
   - Encrypt clipboard payloads and image thumbnails/blobs locally before transmission.
   - Maintain a local offline queue (`pending_uploads` SQLite table on Android; `pending_queue.json` on macOS) and local history cache.
2. **Backend API & Realtime Hub (`backend/`)**
   - Express + TypeScript REST API (`/api/v1/*`) + authenticated WebSocket server (`/ws`).
   - Verifies Supabase Auth JWTs (JWKS / Auth API / configured local-dev asymmetric public key) and active device status (`X-Device-Id`) on every request.
   - Stores ciphertext metadata in PostgreSQL and encrypted binary image blobs in a private storage bucket.
   - Broadcasts encrypted item envelopes to active paired devices over WebSockets and optionally Supabase Realtime private broadcast channels (`user:<user_id>:clipboard`).
3. **Supabase Platform (`backend/supabase/`)**
   - **Supabase Auth**: User registration, email/password login, session refresh, password recovery.
   - **PostgreSQL 17**: Multi-tenant tables enforced by Row Level Security (`TO authenticated` + `(select auth.uid()) = user_id`).
   - **Private Storage (`clipboard-images`)**: Stores opaque encrypted image and thumbnail blobs scoped per user folder.
   - **Edge Function (`cleanup-expired-clipboard`)**: Purges expired non-pinned records and orphaned storage objects.

## 2. Bidirectional Synchronization Flow

### Text / URL / Code (Android ↔ macOS)

1. Source device captures clipboard event (via `NSPasteboard.changeCount` polling on macOS, or `ClipboardManager` inside the IME/foreground app on Android).
2. Source device checks user preferences (`autoSyncEnabled`, `textSyncEnabled`, `hasConsentedClipboardSync`) and runs `SensitiveContentFilter` / `SensitiveContentDetector`.
3. Source device computes deterministic keyed `contentHash = HMAC-SHA256(dedupSubkey, contentType + ":" + plaintext)`.
4. If `contentHash` matches a recent remote item, capture stops (loop prevention).
5. Source device generates UUID `itemId`, derives per-item key `HKDF-SHA256(vaultKey, salt=itemId, info="universalsync-item-v1")`, encrypts with AES-256-GCM using AAD `itemId|userId|sourceDeviceId|contentType|keyVersion`.
6. Source device sends `POST /api/v1/clipboard` (or queues offline if unreachable).
7. Backend checks recent duplicate `contentHash` window (30s) and `id`, persists ciphertext metadata, and broadcasts `clipboard.created` over `/ws` (and Supabase Realtime Broadcast).
8. Receiving device verifies `sourceDeviceId != currentDeviceId`, decrypts ciphertext using `vaultKey[keyVersion]`, records `contentHash` in remote-hash cooldown cache, and updates the system clipboard with a remote-origin marker (`org.universalsync.origin` on macOS; `EXTRA_REMOTE_ORIGIN` on Android).

### Image & Screenshot Sync

1. Source device detects image clipboard representation (PNG/JPEG/HEIC/WebP, or macOS TIFF normalized once to PNG).
2. Source device generates a `256px` JPEG thumbnail locally and preserves original bytes for the full image (up to 25 MiB).
3. Both full image and thumbnail are encrypted separately with AES-256-GCM and uploaded via `POST /api/v1/images/upload` (or chunked `init` → `chunk/:index` → `complete` for payloads > 1.5 MB).
4. Receiving device downloads the encrypted thumbnail (`GET /api/v1/images/:id?variant=thumbnail`) for fast history display and downloads/decrypts the full image (`?variant=full`) to write onto `NSPasteboard` (`.png`/`.tiff`) or `ClipboardManager` (`FileProvider` content URI).

### Storage & Future LAN Direct-Transfer Extensibility

Storage references (`storage_path`, `thumbnail_path`) are decoupled behind `EncryptedBlobStorage` on the backend and abstract item download endpoints on clients, allowing peer-to-peer LAN/mDNS transfer negotiation to be layered on later without modifying E2EE item formats or database schemas.
