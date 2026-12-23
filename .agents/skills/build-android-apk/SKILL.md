---
name: build-android-apk
description: >-
  Build, test, verify, sign, and install the LOOM-8 Control Android companion app APK
  (clients/android/) directly from the CLI without needing Android Studio. Use when
  making Kotlin/Compose changes alongside firmware changes, running Android unit tests,
  or building debug/release APKs.
---

# Build & Sign the LOOM-8 Control Android APK

The Android companion app lives in `clients/android/` and builds completely from the CLI with Gradle, OpenJDK 21, and the installed Android SDK — allowing one agent session to edit both firmware (`app/controller.c`) and Android (`clients/android/`) together in lockstep.

> **Execution & Delegation:** The main agent only coordinates, diagnoses, and reviews. Delegate builds, test sweeps, APK compiles, flashing, and git/PR mechanics to fresh single-use `flash` subagents (`Model="flash"`). Whenever restoring FM-1 backups or project packs over USB, use `build/hw_qa/loom-restorer.fwsc` (`FM1B_AUTO_RESTORE=1`) via `tools/perf/verify_hw.py` so restores run unattended with zero physical `SEL` presses (never enable `FM1B_AUTO_RESTORE` in release builds or upstream PRs).

## Environment Defaults

```sh
export ANDROID_HOME="$HOME/Library/Android/sdk"
export APKSIGNER="$(find "$ANDROID_HOME/build-tools" -maxdepth 2 -name apksigner | sort -V | tail -n 1)"
export ZIPALIGN="$(find "$ANDROID_HOME/build-tools" -maxdepth 2 -name zipalign | sort -V | tail -n 1)"
```

*(Java 21 is already on `PATH` via `/usr/bin/java`; Android Studio's bundled JBR is also available at `/Applications/Android Studio.app/Contents/jbr/Contents/Home` if needed.)*

## 1. Run Unit Tests

Always run JVM unit tests after modifying protocol constants (`LcpConstants.kt`) or engine logic (`LoomControlEngine.kt`):

```sh
cd /Users/gab/side/fm1-loom-controller/clients/android
ANDROID_HOME="$HOME/Library/Android/sdk" ./gradlew testDebugUnitTest
```

## 2. Build Debug APK (Auto-Signed, Ready for `adb install`)

```sh
cd /Users/gab/side/fm1-loom-controller/clients/android
ANDROID_HOME="$HOME/Library/Android/sdk" ./gradlew assembleDebug
# Output (~30 MB, signed with ~/.android/debug.keystore):
# clients/android/app/build/outputs/apk/debug/app-debug.apk
```

Install directly onto a connected Android phone:

```sh
"$ANDROID_HOME/platform-tools/adb" install -r app/build/outputs/apk/debug/app-debug.apk
```

## 3. Build & Sign Release APK (R8-Shrunk, ~2.5 MB)

Before a release, bump `versionCode` and `versionName` in `clients/android/app/build.gradle.kts` if desired, then build the R8-minified release APK:

```sh
cd /Users/gab/side/fm1-loom-controller/clients/android
ANDROID_HOME="$HOME/Library/Android/sdk" ./gradlew assembleRelease
# Output (~2.5 MB, R8-minified, unsigned unless a signingConfig is configured):
# clients/android/app/build/outputs/apk/release/app-release-unsigned.apk
```

### Signing for Distribution (`loom-control-<ver>.apk`)

`clients/android/app/build.gradle.kts` intentionally commits no keystore credentials. Sign `app-release-unsigned.apk` locally with `zipalign` + `apksigner` using your personal release keystore (e.g. `~/Untitled.jks`, cert SHA-256 `d597f88d...`) — **never commit keystores or passwords**:

```sh
UNSIGNED=app/build/outputs/apk/release/app-release-unsigned.apk
ALIGNED=app/build/outputs/apk/release/app-release-aligned.apk
SIGNED=app/build/outputs/apk/release/app-release.apk

"$ZIPALIGN" -f -p 4 "$UNSIGNED" "$ALIGNED"
"$APKSIGNER" sign \
  --ks "$HOME/Untitled.jks" \
  --out "$SIGNED" \
  "$ALIGNED"
# (Pass --ks-key-alias <alias> and --ks-pass env:LOOM_KS_PASS for non-interactive signing,
# or sign via Android Studio: Build -> Generate Signed App Bundle / APK.)
```

*(If you still keep an external working copy at `/Users/gab/android_app`, treat `clients/android/` as the source of truth and copy changed files there only if needed.)*

## 4. Verify Before Publishing a Release

```sh
# 1. Verify APK signature & certificate digest
"$APKSIGNER" verify --print-certs app/build/outputs/apk/release/app-release.apk

# 2. Check SHA-256 changed from the previous release & confirm fresh build timestamp
shasum -a 256 app/build/outputs/apk/release/app-release.apk
ls -lhT app/build/outputs/apk/release/app-release.apk
```
