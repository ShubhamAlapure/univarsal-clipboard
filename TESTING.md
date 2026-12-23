# Universal Sync — Testing Guide

## 1. Backend & PostgreSQL RLS + Integration Tests

Prerequisites: Node.js 20+ and PostgreSQL 17 running locally on port `5432` (configurable via `TEST_DATABASE_URL` and `TEST_ADMIN_DATABASE_URL`).

```bash
cd backend
npm test
```

What is executed:
- `tests/crypto.test.ts`: X25519 key agreement, HKDF-SHA-256, AES-256-GCM encryption/decryption, AAD tamper detection, keyed HMAC-SHA-256 dedup hash.
- `tests/database_rls.test.ts`: Runs both SQL migrations against a clean PostgreSQL 17 database, verifies `auth.users` trigger, verifies indexes, confirms `anon` role has zero access, and proves strict multi-tenant RLS isolation across tables and `storage.objects`.
- `tests/api_integration.test.ts`: Real Express + WebSocket + PostgreSQL integration tests for `/health`, auth rejection, device registration, single-use pairing + replay rejection (`409`), text sync over `/ws`, deduplication, chunked encrypted image upload + authenticated private download, retention cleanup preserving pinned items, and device revocation (`403 DEVICE_REVOKED`).
- `tests/e2e_workflows.test.ts`: Multi-device (Android + Mac 1 + Mac 2) integration workflows covering bidirectional text/code/image sync, loop prevention, history deletion propagation, and device revocation with vault key rotation.

## 2. macOS Native Swift Tests

```bash
cd macos
./scripts/run_tests.sh
```

Verifies CryptoKit X25519 + HKDF + AES-GCM roundtrip, `NSPasteboard` monitoring, native `.string` + `.png` + `.tiff` clipboard writing, concealed pasteboard filtering, loop prevention, and disk-backed offline queue exponential retry scheduling.

## 3. Android JVM Unit Tests

```bash
cd android
export JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-17.jdk/Contents/Home
./gradlew testDebugUnitTest
```

Verifies RFC 7748 official X25519 test vectors, HKDF-SHA-256 + AES-256-GCM roundtrip, `KeyboardStateController` QWERTY/Symbol/Shift/CapsLock/Clipboard filtering, `SensitiveContentDetector`, and `ApiClient` REST & error handling via OkHttp `MockWebServer`.

## 4. Physical Device / Manual Cross-Platform Verification Checklist
1. Start local backend (`AUTH_MODE=supabase` with your Supabase project, or `AUTH_MODE=local-dev` for local dev).
2. Configure Backend URL, Supabase URL, and Publishable Key in both macOS Settings and Android Login → Configure Server.
   - Note for Android Emulator: use `http://10.0.2.2:3001` to reach localhost on your Mac.
   - Note for physical Android phone on the same Wi-Fi: use `http://<mac-lan-ip>:3001` (or your HTTPS backend URL across different networks).
3. Sign in with the same account on both Android and macOS.
4. Pair devices using QR scan or `USYNC-XXXX-XXXX` short code.
5. Verify copying text/URLs/images on Android updates Mac's clipboard for `Cmd + V`, and copying on Mac appears in Android's **Universal Sync Keyboard** clipboard panel.
