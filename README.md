# Universal Sync

**One Clipboard. All Your Devices.**

Universal Sync is a production-oriented, end-to-end encrypted cross-platform clipboard ecosystem connecting **Android smartphones** and **macOS computers**. Copy text, links, code snippets, or screenshots on one device and paste natively on your other paired devices (`Cmd + V` on macOS, or directly from the custom **Universal Sync Keyboard** on Android).

## Key Features

- **Native macOS Menu Bar & Desktop App (`macos/`)**: Swift + SwiftUI + AppKit (`com.universalsync.mac`) running from the macOS menu bar with `NSPasteboard` monitoring, native `Cmd + V` updates (text, URLs, PNG/JPEG/HEIC/WebP/TIFF), global hotkeys (`Cmd+Shift+V`, `Cmd+Shift+S`, `Cmd+Shift+P`), Keychain credential/key storage, `SMAppService` Launch at Login, and QR pairing.
- **Native Android App & Custom Keyboard (`android/`)**: Kotlin + Jetpack Compose + Material 3 + `InputMethodService` (`com.universalsync.app`) featuring a full QWERTY + symbols + resizable dark/light keyboard with an integrated **Universal Sync Clipboard Panel**, Android Keystore hardware-backed key wrapping, WorkManager offline sync, CameraX + ZXing QR pairing, and transparent foreground service sync mode.
- **End-to-End Encryption (E2EE)**: X25519 device key agreement + HKDF-SHA-256 key derivation + AES-256-GCM authenticated encryption with metadata AAD binding and keyed HMAC-SHA-256 deduplication hashes. Servers and storage buckets never see plaintext clipboard items.
- **First-Class Image Synchronization**: Lossless image preservation (PNG/JPEG/HEIC/WebP), local `256px` encrypted thumbnail generation, single-shot & chunked resumable encrypted uploads, private Supabase Storage bucket (`clipboard-images`), and authenticated encrypted streaming.
- **Backend & Supabase Infrastructure (`backend/`)**: Node.js + TypeScript + Express + WebSocket relay + PostgreSQL 17 / Supabase migrations, strict Row Level Security (RLS), private Storage & Realtime channel policies, and retention cleanup Edge Function.

## Repository Structure

```text
.
├── backend/                  # Express + TypeScript API, WebSocket hub, Supabase migrations & Edge Functions
│   ├── src/
│   │   ├── config/           # Env validation, PostgreSQL pool, Supabase client
│   │   ├── controllers/      # REST request handlers
│   │   ├── encryption/       # Envelope validation & hashing helpers
│   │   ├── middleware/       # JWT auth, active-device check, rate limiting, error handling
│   │   ├── repositories/     # PostgreSQL repositories & encrypted blob storage adapter
│   │   ├── routes/           # /api/v1/* API routes & /health
│   │   ├── scripts/          # Migration runner
│   │   ├── services/         # Auth, device, pairing, clipboard, image, settings, retention
│   │   ├── types/            # Domain & DTO interfaces
│   │   ├── utils/            # Errors & structured redacting logger
│   │   ├── validation/       # Zod schemas
│   │   └── websocket/        # Authenticated /ws hub + Supabase Realtime relay
│   ├── supabase/
│   │   ├── config.toml       # Supabase CLI configuration
│   │   ├── functions/        # Edge Function (cleanup-expired-clipboard)
│   │   └── migrations/       # Versioned PostgreSQL schema, RLS, storage, realtime policies
│   └── tests/                # Vitest unit, PostgreSQL RLS, and E2E integration suites
├── android/                  # Native Kotlin + Jetpack Compose + InputMethodService Android project
├── macos/                    # Native Swift + SwiftUI + AppKit macOS project + .xcodeproj + .app builder
├── .env.example              # Backend environment template
├── ARCHITECTURE.md           # System architecture & sync protocols
├── API_DOCUMENTATION.md      # REST & WebSocket API specification
├── SECURITY.md               # E2EE protocol, key hierarchy, threat model & OS privacy controls
├── DATABASE_SCHEMA.md        # PostgreSQL tables, constraints, indexes, and RLS policies
├── ANDROID_SETUP.md          # Android build, keyboard setup, and permissions guide
├── MACOS_SETUP.md            # macOS build, signing, and permissions guide
├── DEPLOYMENT.md             # Supabase + backend production deployment guide
└── TESTING.md                # Automated & end-to-end test execution guide
```

## Quick Start

1. **Configure & Run Backend**:
   See [DEPLOYMENT.md](./DEPLOYMENT.md) and [backend/.env.example](./backend/.env.example).
   ```bash
   cd backend && cp .env.example .env && npm install && npm run db:migrate && npm run dev
   ```
2. **Build & Run macOS App**:
   See [MACOS_SETUP.md](./MACOS_SETUP.md).
   ```bash
   cd macos && ./scripts/build_app.sh release && open build/UniversalSync.app
   ```
3. **Build & Install Android App**:
   See [ANDROID_SETUP.md](./ANDROID_SETUP.md).
   ```bash
   cd android && ./gradlew assembleDebug
   ```
4. **Run Automated Tests**:
   See [TESTING.md](./TESTING.md).
