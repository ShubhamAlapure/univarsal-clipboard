# macOS Setup & Build Guide

## Prerequisites
- **macOS**: macOS 13.0 or newer (`arm64` / `x86_64`)
- **Toolchain**: Swift 5.9+ (via Apple Command Line Tools or Xcode 15+)

## Building the Native `.app` Bundle

Using the included SwiftPM build + bundle script (works with Command Line Tools or Xcode):

```bash
cd macos

# Run Swift unit tests
./scripts/run_tests.sh

# Build Release UniversalSync.app bundle
./scripts/build_app.sh release
# Output: macos/build/UniversalSync.app

# Launch the app
open macos/build/UniversalSync.app
```

You can also open `macos/UniversalSync.xcodeproj` in full Xcode and press **Cmd + R**.

## Code Signing & Notarization (for Distribution outside Local Machine)
The build script uses ad-hoc signing (`codesign --force --deep --sign -`) for local development and testing. For public distribution:
1. Sign with your **Developer ID Application** certificate and Hardened Runtime:
   ```bash
   codesign --force --deep --options runtime --timestamp \
     --sign "Developer ID Application: Your Name (TEAMID)" \
     macos/build/UniversalSync.app
   ```
2. Zip and notarize via `xcrun notarytool`:
   ```bash
   ditto -c -k --keepParent macos/build/UniversalSync.app UniversalSync.zip
   xcrun notarytool submit UniversalSync.zip --keychain-profile "AC_PASSWORD" --wait
   xcrun stapler staple macos/build/UniversalSync.app
   ```

## Launch at Login & Privacy Permissions
- **Launch at Login**: Controlled in **Settings → Launch Universal Sync at Login** using `SMAppService.mainApp` (requires running from the `.app` bundle).
- **Camera Access (`NSCameraUsageDescription`)**: Optional; prompted only if scanning a pairing QR code with your Mac webcam. You can also import a QR screenshot or paste the `USYNC-XXXX-XXXX` code.
- **Clipboard Privacy Indicators**: macOS displays system notifications/banners when apps read `NSPasteboard` under newer macOS privacy policies; Universal Sync reads `NSPasteboard` only when `changeCount` increments and automatic sync is enabled.
- **Global Shortcuts**:
  - `Cmd + Shift + V`: Open Clipboard History
  - `Cmd + Shift + S`: Open Universal Sync Dashboard
  - `Cmd + Shift + P`: Pause / Resume Synchronization
  (Can be disabled in Settings if conflicting with another app.)
