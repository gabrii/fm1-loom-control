---
name: build-android-apk
description: >-
  Build, test, verify, sign, and install the LOOM-8 Control Android companion app APK
  (clients/android/) directly from the CLI without needing Android Studio. Use when
  making Kotlin/Compose changes alongside firmware changes, running Android unit tests,
  installing over ADB, or building debug/release APKs.
---

# Build, Sign & Install the LOOM-8 Control Android APK

The Android companion app lives in `clients/android/` (the single source of truth) and builds completely from the CLI with Gradle, OpenJDK 21, and the installed Android SDK — allowing one agent session to edit both firmware (`app/controller.c`) and Android (`clients/android/`) together in lockstep.

> **Execution & Delegation:** Delegate routine APK builds, unit-test runs, and `adb install` deploys to **fresh single-use cheaper subagents** *(Antigravity: `flash`; Claude Code: **Haiku** for builds/tests/installs, **Sonnet** for routine Kotlin edits)*. Keep complex engine state-machine design, final diff review, and PR authoring on the main/stronger model *(Antigravity main model; Claude Code **Opus**)*.

## Environment Defaults

```sh
export ANDROID_HOME="$HOME/Library/Android/sdk"
export ANDROID_ADB_SERVER_PORT=5038
export ADB="$ANDROID_HOME/platform-tools/adb"
export APKSIGNER="$(find "$ANDROID_HOME/build-tools" -maxdepth 2 -name apksigner | sort -V | tail -n 1)"
export ZIPALIGN="$(find "$ANDROID_HOME/build-tools" -maxdepth 2 -name zipalign | sort -V | tail -n 1)"
```

*(Java 21 is already on `PATH` via `/usr/bin/java`; Android Studio's bundled JBR is also available at `/Applications/Android Studio.app/Contents/jbr/Contents/Home` if needed.)*

## 1. Run Unit Tests

Always run JVM unit tests after modifying protocol constants (`LcpConstants.kt`) or engine logic (`LoomControlEngine.kt`):

```sh
cd /Users/gab/side/fm1-loom-controller/clients/android
ANDROID_HOME="$HOME/Library/Android/sdk" ./gradlew testDebugUnitTest --console=plain
```

## 2. Build Debug APK & Install Over Wireless / TLS mDNS ADB

```sh
cd /Users/gab/side/fm1-loom-controller/clients/android
ANDROID_HOME="$HOME/Library/Android/sdk" ./gradlew assembleDebug --console=plain
# Output (~30 MB, signed with ~/.android/debug.keystore):
# clients/android/app/build/outputs/apk/debug/app-debug.apk
```

Wireless ADB ports can rotate on the phone, while the paired **TLS mDNS** device (`adb-..._adb-tls-connect._tcp`) on `ANDROID_ADB_SERVER_PORT=5038` stays reliably connected. Always query `"$ADB" devices` and install to the active serial:

```sh
export ANDROID_ADB_SERVER_PORT=5038
ADB=/Users/gab/Library/Android/sdk/platform-tools/adb
"$ADB" devices -l
SERIAL=$("$ADB" devices | awk '$2=="device"{print $1; exit}')
"$ADB" -s "$SERIAL" install -r clients/android/app/build/outputs/apk/debug/app-debug.apk
"$ADB" -s "$SERIAL" shell am start -n com.example.loom8control/.MainActivity
```

*(If the user provides an explicit IP:port instead, run `"$ADB" connect <ip>:<port>` first, then install to `<ip>:<port>`.)*

## 3. Build & Sign Release APK (R8-Shrunk, ~2.5 MB)

Before a release or milestone bump, update **both**:
1. `versionCode` and `versionName` in `clients/android/app/build.gradle.kts`
2. The matching footer version string in `clients/android/app/src/main/java/com/example/loom8control/ui/ConnectionSettingsSheet.kt`

Then build the R8-minified release APK:

```sh
cd /Users/gab/side/fm1-loom-controller/clients/android
ANDROID_HOME="$HOME/Library/Android/sdk" ./gradlew assembleRelease --console=plain
# Output (~2.5 MB, R8-minified, unsigned unless a signingConfig is configured):
# clients/android/app/build/outputs/apk/release/app-release-unsigned.apk
```

### Signing for Distribution (`loom-control-<ver>.apk`)

`clients/android/app/build.gradle.kts` intentionally commits no keystore credentials. Sign `app-release-unsigned.apk` locally with `zipalign` + `apksigner` using your personal release keystore (e.g. `~/Untitled.jks`) — **never commit keystores or passwords**:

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

## 4. Verify Before Publishing a Release

```sh
# 1. Verify APK signature & certificate digest
"$APKSIGNER" verify --print-certs app/build/outputs/apk/release/app-release.apk

# 2. Check SHA-256 changed from the previous release & confirm fresh build timestamp
shasum -a 256 app/build/outputs/apk/release/app-release.apk
ls -lhT app/build/outputs/apk/release/app-release.apk
```
