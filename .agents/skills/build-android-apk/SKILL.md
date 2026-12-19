---
name: build-android-apk
description: >-
  Build, sign, test, and export the LOOM-8 Control Android companion app APK
  (clients/android/). Use when the user asks to build, sign, test, or package
  the Android APK for a release or device install. (Placeholder — to be completed
  from the Android Studio session.)
---

# Build & Sign the LOOM-8 Control Android APK

> **PLACEHOLDER SKILL:** Fill in the exact Android Studio / Gradle release signing steps, keystore configuration, version-bump conventions, and workspace sync details from the Android Studio session.

## What Is Known So Far

- **Tracked app source:** `clients/android/` (Gradle project; external working copy has also lived at `/Users/gab/android_app`).
- **Run unit tests from CLI:**
  ```sh
  cd clients/android
  ANDROID_HOME="$HOME/Library/Android/sdk" ./gradlew testDebugUnitTest
  ```
- **Expected release APK path consumed by the `release-loom-control` skill:**
  - `app/build/outputs/apk/release/app-release.apk` (packaged into GitHub Releases as `loom-control-<version>.apk`).
- **Verify built APK before releasing:**
  - Confirm `app-release.apk` timestamp is newer than the latest `.kt` edits.
  - Check `shasum -a 256` changed from the previous release.

## TODO (Fill In From Android Studio Session)

- [ ] **Canonical source location:** Document whether active development happens directly in `clients/android/` or syncs from `/Users/gab/android_app`, and any sync command.
- [ ] **Version bumping:** Where and how to bump `versionCode` and `versionName` in `app/build.gradle.kts` before a release.
- [ ] **Signing setup:** Keystore location, alias, and how credentials are supplied (`keystore.properties`, env vars, or Android Studio *Build → Generate Signed App Bundle / APK*).
- [ ] **CLI release build command:** Exact `./gradlew assembleRelease` invocation (plus any required `JAVA_HOME` / `ANDROID_HOME` / Gradle flags).
- [ ] **Device install / smoke test:** `adb install -r` command and quick USB / BLE MIDI sanity check against an FM-1.
