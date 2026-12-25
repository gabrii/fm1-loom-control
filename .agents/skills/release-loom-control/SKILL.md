---
name: release-loom-control
description: >-
  Build, package, and publish a LOOM-8 Control release: Standard and SD Card firmware
  packages, signed Android APK, SHA256SUMS, GitHub Release under the lc-* tag convention,
  and updated GitHub Pages Web Installers. Use when the user asks to cut or publish a
  new LOOM-8 Control release.
---

# Release LOOM-8 Control

Follow this runbook to publish a complete **LOOM-8 Control** release (firmware + Android APK + GitHub Release + Web Installers).

> **Execution, Review & Release Ownership:** Delegate mechanical builds, APK compiles, checksums, and flashing to **fresh single-use cheaper subagents** *(Antigravity: `flash`; Claude Code: **Haiku** for builds/verification/flashing, **Sonnet** for routine edits)*. The main/stronger model *(Antigravity main model; Claude Code **Opus**)* reviews all build sizes/checksums and authors the release notes. Whenever restoring FM-1 backups over USB, use `tools/perf/verify_hw.py` (`FM1B_AUTO_RESTORE=1` restorer, zero physical `SEL` presses — never enable `FM1B_AUTO_RESTORE` in release builds).

## Naming & Tag Convention

- **Version string:** `<upstream_ver>` (e.g. `0.43`) or `<upstream_ver>-rc<N>` for pre-releases (e.g. `0.43-rc1`).
- **Git tag:** **`lc-<version>`** (e.g. `lc-0.43`).
  - **Never** use a `v*` tag on `gabrii/fm1-loom-control` — `v[0-9]*` triggers upstream's `.github/workflows/release.yml`.
- **Release title:** `LOOM-8 Control <version>`.
- Always pass the exact `<version>` string to `./build.sh --release <version>` because `<version>` is embedded inside `loom.bin` (`VERSION 0.43`).

## Environment Defaults

```sh
export PATH="/Users/gab/.pyenv/versions/3.11.5/bin:$PATH"
export PYTHON=/Users/gab/.pyenv/versions/3.11.5/bin/python
export AC79_SDK=/Users/gab/side/fm1-loom-controller/base/.toolchain/ac79-sdk
export UPKR="$HOME/.cargo/bin/upkr"
export HW_PY=/Users/gab/g22/base/.venv/bin/python
```

## Step-by-Step Release Procedure

### 1. Verify Clean `loom-control` Branch

```sh
cd /Users/gab/side/fm1-loom-controller
git checkout loom-control
git pull --ff-only origin loom-control
git status --short   # must be clean
git push origin loom-control
```

### 2. Build Both Release Firmware Packages (SD Card + Standard)

Restore `app/web/install/firmware.json` & `app/web/install/card/firmware.json` around release builds so the working tree stays clean:

```sh
VER="0.43"   # replace with target version

./build.sh --card --release "$VER"
UPKR="$UPKR" sh base/tests/boot_pack_test.sh "$PWD/app/build"

./build.sh --release "$VER"
UPKR="$UPKR" sh base/tests/boot_pack_test.sh "$PWD/app/build"

git checkout -- app/web/install/firmware.json app/web/install/card/firmware.json 2>/dev/null || true
```

Verify the 4 firmware outputs exist and record their identities (`FM-1_1000XXXX`, `FM-1_1600XXXX`), Flash/SRAM sizes, and `FM1B_BUILD` ID from the build logs:
- `app/build/loom-$VER.fwsc` + `app/build/loom-$VER-res.bin`
- `app/build/loom-card-$VER.fwsc` + `app/build/loom-card-$VER-res.bin`

### 3. Build, Sign & Verify the Android Release APK

Follow the `build-android-apk` skill (`clients/android/app/build/outputs/apk/release/app-release.apk`). Before packaging, verify:
- File timestamp is newer than the latest Kotlin edits.
- `apksigner verify --print-certs` succeeds.
- `shasum -a 256 <apk>` differs from the previous release's APK.

### 4. Publish Minimal GitHub Pages Web Installers (`gh-pages`)

Updates both `https://gabrii.github.io/fm1-loom-control/install/` (Standard) and `/install/card/` (SD Card) plus backup pages and factory assets:

```sh
./tools/publish_installer.sh "$VER"
```

### 5. Assemble Release Assets, Tag, and Publish GitHub Release

```sh
REL_DIR="/tmp/loom-release-$VER"
APK_PATH="clients/android/app/build/outputs/apk/release/app-release.apk"

rm -rf "$REL_DIR" && mkdir -p "$REL_DIR"
cp "app/build/loom-$VER.fwsc" "$REL_DIR/"
cp "app/build/loom-$VER-res.bin" "$REL_DIR/"
cp "app/build/loom-card-$VER.fwsc" "$REL_DIR/"
cp "app/build/loom-card-$VER-res.bin" "$REL_DIR/"
cp "$APK_PATH" "$REL_DIR/loom-control-$VER.apk"

(cd "$REL_DIR" && shasum -a 256 \
  "loom-$VER.fwsc" "loom-$VER-res.bin" \
  "loom-card-$VER.fwsc" "loom-card-$VER-res.bin" \
  "loom-control-$VER.apk" > SHA256SUMS)

git tag -a "lc-$VER" -m "LOOM-8 Control $VER"
git push origin "lc-$VER"

# Add --prerelease for -rc releases; omit for stable releases.
# Note: avoid bare "#N" commit indices in notes so GitHub does not auto-link unrelated issues.
gh release create "lc-$VER" \
  -R gabrii/fm1-loom-control \
  --verify-tag \
  --title "LOOM-8 Control $VER" \
  --notes "<release notes covering upstream changes, LCP adaptations, Android changes, and asset list>" \
  "$REL_DIR/loom-$VER.fwsc" \
  "$REL_DIR/loom-$VER-res.bin" \
  "$REL_DIR/loom-card-$VER.fwsc" \
  "$REL_DIR/loom-card-$VER-res.bin" \
  "$REL_DIR/loom-control-$VER.apk" \
  "$REL_DIR/SHA256SUMS"

rm -rf "$REL_DIR"
```

Verify the published release shows all 6 assets and zero leftover drafts:

```sh
gh release list -R gabrii/fm1-loom-control
gh release view "lc-$VER" -R gabrii/fm1-loom-control --json tagName,name,isPrerelease,assets
```

### 6. Optional: Flash & Sanity-Check Attached FM-1

```sh
"$HW_PY" base/tools/fm1_install.py --info
"$HW_PY" base/tools/fm1_install.py --yes "app/build/loom-$VER.fwsc"
"$HW_PY" base/tools/fm1_remote.py crashes   # expect: crashes: none saved
```

After reboot, send a non-destructive LCP v1 `HELLO` (`F0 7D 4C 50 01 01 01 1F 00 43 F7`) and clean `BYE` (`F0 7D 4C 50 01 13 02 F7`) over USB-MIDI to verify `HELLO_REPLY` reports the expected firmware version and detaches cleanly.
