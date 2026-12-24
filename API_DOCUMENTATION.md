# Universal Sync — API & WebSocket Documentation

Base URL: `https://<your-backend-host>` (local dev: `http://127.0.0.1:3001`)

All `/api/v1/*` routes require `Authorization: Bearer <supabase_access_token>`.
Device-scoped routes additionally require `X-Device-Id: <active_device_uuid>`.

## Health
- `GET /health` → `200 OK` `{ status: "ok", service: "universal-sync-backend", database: "connected" }`

## Authentication & Account
- `GET /api/v1/auth/me` → Returns `{ profile, settings, devices, storageUsageBytes }`
- `DELETE /api/v1/auth/account` → Deletes storage blobs, database profile/devices/clipboard cascade, and Supabase Auth user (`200 OK`)

## Devices & Key Envelopes
- `POST /api/v1/devices/register` → Registers or idempotently refreshes device by `deviceFingerprint`. Body: `{ deviceName, platform, devicePublicKey, appVersion, deviceFingerprint? }` → `201 Created`
- `GET /api/v1/devices` → Lists user's active devices with `syncState` (`?includeRevoked=true` optional)
- `PATCH /api/v1/devices/:id` → Renames device or updates `connectionStatus` / `appVersion` / `devicePublicKey`
- `DELETE /api/v1/devices/:id` → Revokes device (`is_active = false`), closes WebSockets (`4003`), broadcasts `device.revoked`
- `GET /api/v1/devices/:id/key-envelopes` → Returns X25519-wrapped vault key envelopes for `targetDeviceId`
- `POST /api/v1/devices/keys/rotate` → Uploads wrapped vault key envelopes (`keyVersion >= 2`) for remaining active devices after revocation

## Device Pairing (Single-Use Tokens)
- `POST /api/v1/pairing/create` → Body: `{ sourceDeviceId, keyVersion }` → Returns `{ pairingId, pairingToken, shortCode, qrPayload, expiresAt }` (`201 Created`)
- `POST /api/v1/pairing/consume` → Body: `{ pairingToken? , shortCode?, targetDeviceId, targetPublicKey }` → Atomically marks token consumed (`409` on reuse/expiry)
- `POST /api/v1/pairing/complete` → Body: `{ pairingId, wrappedVaultKey, wrapNonce, keyVersion }` → Stores wrapped vault key & broadcasts `pairing.completed`
- `GET /api/v1/pairing/status?pairingId=<uuid>` → Returns current pairing session status

## Clipboard Items
- `POST /api/v1/clipboard` → Uploads encrypted text/url/code item `{ id?, sourceDeviceId, contentType, encryptedContent, encryptionNonce, keyVersion, contentHash, mimeType?, fileSize?, isPinned?, isFavorite? }`. Deduplicates by `id` or 30s `contentHash` (`201` created or `200` deduplicated).
- `GET /api/v1/clipboard` → Paginated encrypted history. Query: `type`, `deviceId`, `pinned`, `favorite`, `since`, `limit` (1..100), `offset`.
- `GET /api/v1/clipboard/:id` → Single encrypted item metadata/payload
- `PATCH /api/v1/clipboard/:id` → Updates `{ isPinned?, isFavorite? }` (pinned items clear `expiresAt`)
- `DELETE /api/v1/clipboard/:id` → Deletes item & any associated storage objects; broadcasts `clipboard.deleted`
- `POST /api/v1/clipboard/bulk-delete` → Body: `{ ids: string[] }` → Deletes multiple selected items & storage objects; broadcasts `clipboard.deleted`
- `DELETE /api/v1/clipboard?includePinned=false` → Clears history & storage objects; broadcasts `clipboard.cleared`
- `POST /api/v1/clipboard/sync/ack` → Body: `{ lastReceivedEventId?, connectionStatus }`

## Encrypted Images (Private Storage Only)
- `POST /api/v1/images/upload` → Multipart form (`image` file, optional `thumbnail` file, `encryptionNonce`, `thumbnailNonce?`, `keyVersion`, `contentHash`, `mimeType`, `imageWidth?`, `imageHeight?`, `isPinned?`)
- `POST /api/v1/images/upload/init` → Starts resumable chunk upload session (`{ clipboardItemId?, mimeType, totalSize, chunkSize }`)
- `PUT /api/v1/images/upload/:uploadId/chunk/:index` → Raw `application/octet-stream` chunk
- `POST /api/v1/images/upload/:uploadId/complete` → Assembles & persists encrypted image
- `GET /api/v1/images/:id?variant=full|thumbnail` → Streams encrypted `application/octet-stream` bytes with `X-Encryption-Nonce`, `X-Key-Version`, `X-Content-Hash`, `X-Mime-Type` headers
- `DELETE /api/v1/images?includePinned=false` → Empties stored encrypted images/screenshots & orphaned blobs in storage while preserving text/URL/code items; broadcasts `images.cleared`
- `DELETE /api/v1/images/:id` → Deletes image & storage blobs

## User Settings
- `GET /api/v1/settings` → Returns current `UserSettings`
- `PATCH /api/v1/settings` → Updates preferences and recalculates `clipboard_items.expires_at` if `historyRetentionDays` changes

## WebSocket Endpoint (`/ws`)
- Connect with headers `Authorization: Bearer <jwt>` and `X-Device-Id: <device_uuid>`
- Server events: `connection.ready`, `clipboard.created`, `clipboard.updated`, `clipboard.deleted`, `clipboard.cleared`, `images.cleared`, `device.registered`, `device.updated`, `device.revoked`, `pairing.consumed`, `pairing.completed`, `settings.updated`, `keys.rotated`
- Client frames: `{"type":"ping"}` and `{"type":"sync.ack","lastReceivedEventId":"...","connectionStatus":"online"}`
