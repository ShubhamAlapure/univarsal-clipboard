# Android Setup & Build Guide

## Prerequisites
- **Java**: JDK 17 (Temurin 17 installed at `/Library/Java/JavaVirtualMachines/temurin-17.jdk/Contents/Home`)
- **Android SDK**: Android SDK Platforms 34–36 (`minSdk = 29` Android 10, `targetSdk = 35`, `compileSdk = 36`)
- **Gradle**: Included via `./gradlew` (Gradle 8.14.3, AGP 8.13.0)

## Building Debug & Release APKs

```bash
cd android
export JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-17.jdk/Contents/Home

# Run unit tests
./gradlew testDebugUnitTest

# Build Debug APK
./gradlew assembleDebug
# Output: android/app/build/outputs/apk/debug/app-debug.apk

# Build Release APK (configure signingConfig in app/build.gradle.kts or sign with apksigner)
./gradlew assembleRelease
```

### Installing on a Connected Android Phone via USB (`adb`)

```bash
adb devices
adb install -r android/app/build/outputs/apk/debug/app-debug.apk
```

### Release App Signing Instructions
1. Generate a release keystore (keep outside git!):
   ```bash
   keytool -genkey -v -keystore universalsync-release.jks -keyalg RSA -keysize 2048 -validity 10000 -alias universalsync
   ```
2. Sign the release APK/AAB via Android Studio **Build → Generate Signed Bundle / APK** or `apksigner sign --ks universalsync-release.jks`.

## Enabling Universal Sync Keyboard
1. Open **Universal Sync** on your Android phone.
2. Go to **Settings → Keyboard Setup & Height** (or **Dashboard → Keyboard**).
3. Tap **Open Keyboard Settings** and enable **Universal Sync Keyboard**.
4. Tap **Choose Active Keyboard** and select **Universal Sync Keyboard**.
5. In any app (Messages, Notes, Chrome), tap the **Clipboard** button at the top-left of the keyboard to access recent text, images, pinned clips, search, and manual sync refresh.

## Android Background Restrictions & Permissions
- **Android 10+ Clipboard Privacy**: Android prevents background apps from reading `ClipboardManager.getPrimaryClip()` unless the app has focus OR is the active Input Method (`InputMethodService`). Universal Sync never attempts to bypass OS privacy rules; instead, clipboard capture occurs naturally while Universal Sync is focused or while **Universal Sync Keyboard** is active.
- **Notifications (`POST_NOTIFICATIONS`)**: Required on Android 13+ for optional foreground sync status notification and pairing/image alerts.
- **Camera (`CAMERA`)**: Optional, requested only when opening the QR code scanner inside **Paired Devices**.
- **Battery Optimization**: On Xiaomi/MIUI, Samsung OneUI, Oppo/ColorOS, or Vivo devices, disable battery restrictions under **Settings → Open Battery Optimization Settings** if the foreground WebSocket connection is aggressively killed by the OEM.
