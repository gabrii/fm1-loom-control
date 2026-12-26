---
name: ux-control-change
description: >-
  End-to-end cross-stack workflow for adding or changing LOOM-8 Control UX across the
  FM-1 firmware (LCP v1 & UI hooks), Android companion app (LoomControlEngine, APC LEDs,
  dashboard, and animated Visual Guide), README spec, automated host/unit tests, and
  live FM-1 USB / Android ADB deployment. Use when changing APC Key 25 MK2 mappings,
  adding sequencer/controller workflows, or evolving LCP v1 UX.
---

# Cross-Stack UX & Control Change Workflow

Use this workflow whenever a UX change spans the **FM-1 firmware (`app/`)** and/or the **Android companion app (`clients/android/`)**, keeping firmware, protocol, Android engine, Visual Guide, docs, and tests strictly in sync in a single PR branch targeting `loom-control`.

> **Execution, Review & PR Ownership:**
> - **Complex cross-stack state machines & protocol design:** Implement directly with the main/stronger model *(Antigravity main model; Claude Code **Opus**)* whenever the change involves intricate multi-mode LED/input state machines, FM-1/Android sync invariants, or protocol changes (or whenever the user asks the main agent to do it directly).
> - **Cheaper subagents** *(Antigravity: `flash`; Claude Code: **Haiku** for builds, test sweeps, APK compiles, flashing, and verification; **Sonnet** for routine edits)* can handle mechanical builds, test sweeps, flashing, and localized edits in fresh single-use workers.
> - **Mandatory Main-Agent Review & PR Ownership:** The main/stronger model MUST review all diffs/outputs and personally write/open all PRs.
> - For USB backup/restore, always use `tools/perf/verify_hw.py` (`FM1B_AUTO_RESTORE=1` restorer, zero physical `SEL` presses).

## Environment Defaults

```sh
export PATH="/Users/gab/.pyenv/versions/3.11.5/bin:$PATH"
export PYTHON=/Users/gab/.pyenv/versions/3.11.5/bin/python
export AC79_SDK=/Users/gab/side/fm1-loom-controller/base/.toolchain/ac79-sdk
export UPKR="$HOME/.cargo/bin/upkr"
export ANDROID_HOME="$HOME/Library/Android/sdk"
export ANDROID_ADB_SERVER_PORT=5038
export ADB=/Users/gab/Library/Android/sdk/platform-tools/adb
export HW_PY=/Users/gab/g22/base/.venv/bin/python
```

## 1. Branch & Design Audit

Create a feature branch off `origin/loom-control` (never push directly to `loom-control`):

```sh
cd /Users/gab/side/fm1-loom-controller
git fetch origin && git checkout -b feat/<short-name> origin/loom-control
```

Before editing code, check whether the change is **App-only** or **Cross-stack (Firmware + App)**:

- **Fast App-Only Path:** If the flashed FM-1 firmware already exposes the required `LCP_CMD_UI_NAV` opcodes (`0=B_SEL`, `1=next`, `2=prev`, `3=B_HOME`, `4=B_GLO`, `5=B_ARP`, `6=B_EDIT`, `7=B_SEQ/P_MOD`, `8/9=REC hold`, `10/11=step move`, `12/13=engine step`, `14=GLO_MIX`, `15=FX_SENDS`, `16=B_ENV`, `17=B_LFO`) and messages, skip firmware edits/flashing completely — edit `clients/android/` + `README.md`, run `./gradlew testDebugUnitTest assembleDebug`, install on phone via ADB, and open the PR.
- **Cross-Stack Boundaries:**
  1. **FM-1 native behavior (`app/ui.c`, `app/pages.c`, `app/midicc.c`):** Reuse FM-1's own helpers (`encoders()` through `ctl_enc()`, `ui.held`, `ui.wv_step`, `step_toggle()`, `step_length_to()`, `mod_step_tap()`, `rec_settings()`, `page_turn()`, `page_knobs()`, `knob_do()`) rather than duplicating logic in Kotlin. Remember `ui.btn = plat_buttons()` overwrites `ui.btn` every frame, so remote holds belong in `ctl.flags` (e.g. `ctl_rec_held()`).
  2. **LCP v1 layout & minimalism (`app/controller.h`, `app/controller.c`):**
     - Row 1 (`PIDs 0..3`): always FM-1's Top 4 encoders (`master`, `select`, `presets`, `algo`).
     - Row 2 (`PIDs 4..7`): **always** mirrors `page_knobs(kb)` of the current FM-1 screen (including `Arrange`, `Song`, `Mix`, `Sends`, `Steps`, `Lanes`, `Step Edit=40`, `Record Settings=39`), carrying `LCP_PF_LIST` (`1 << 5`) and `LCP_PF_GLOBAL` (`1 << 6`).
     - Aux tracks (`COND=8`, `THROW=9`, `WEAVE=12`, `MOD=13`) are first-class across `LCP_MSG_AUX_PATTERN_STATE (0x53)`, `PATTERN_SELECT/CLEAR/CLONE`, `TRACK_STEPS_GET`, `STEP_PAD`, `PLAYHEAD`, and `MUTE_SET (k=0)` / `MUTE_STATE (0x7FF)`.
     - Keep new frames strictly 7-bit, additive, and clear remote holds/ext notes inside `ctl_drop_port()` and `ctl_proj_changed()`.
  3. **Memory budgets:** Keep `ctl` alignment-packed in regular `.bss` (watch SD Card `pool_spare = 600 B`, Standard `pool_spare = 1520 B`, `.cache_ram`, and Standard flash slot `<= 597,948 B`).

## 2. Firmware Implementation & Host Verification (When Firmware Changes)

Edit `app/controller.h`, `app/controller.c`, and minimal hooks in `app/ui.c` / `app/pages.c`:

```sh
./build.sh --host && ./build.sh --card --host
"$PYTHON" tests/host/controller_test.py
cc -O2 -Wall -Wextra -Ibase/include -Ibase/bt/ble -Ibase/device \
  -o /tmp/ctl_ble_test tests/host/controller_ble_test.c && /tmp/ctl_ble_test && rm -f /tmp/ctl_ble_test
sh tests/host/seq_test.sh && sh tests/host/chords_test.sh && sh tests/host/chordline.sh
```

Add focused tests in `tests/host/controller_test.py` exercising every new LCP command, message, edge case, error status, and state transition.

## 3. Android Engine, Dashboard & Visual Guide

Update the Android app in lockstep inside `clients/android/app/src/main/java/com/example/loom8control/`:

1. **`protocol/LcpConstants.kt`:** Add new command/message IDs, `UI_NAV_*` opcodes, `PF_*` flags, `PAGE_NAMES` / `sectionFor` entries.
2. **`engine/LoomUiState.kt`:** Extend enums (`MiddleView`, `PadMode`, etc.) and UI state fields if needed.
3. **`engine/LoomControlEngine.kt`:**
   - Keep all timing deterministic via monotonic `nowMs` + `tick(nowMs)`.
   - Update `isActivelyAnimating()` whenever a new timer is checked in `tick(nowMs)`.
   - Keep APC soft-key LEDs truthful (dual-destination buttons solid on 1st dest / blink on 2nd dest; `STOP ALL` solid white whenever in `TRACK_SEQ`; `PLAY` pulses with BPM; Lime Pad 8 alias state machine preserved across `T1–T7` clicks and restored only via Algorithm scrolling to `T8` or wrapping past `MOD` to `T1`).
   - Update `drawAllHardware()`, `drawHardwareButtons()`, `buildUiState()`, `releaseAllHeld()`, and `markDisconnected()`.
4. **`ui/LoomDashboardScreen.kt`:** Keep Row 1 compact (`compact = true`; what it draws comes from each knob's flags, not its position) and Row 2 full-height with FM-1-exact `KnobValueBar` (bars, centered bipolar, feathered 1.5 px switch pills, `PF_GLOBAL` aux accent).
5. **`ui/LoomGuideOverlay.kt`:** Keep the interactive Visual Guide in sync (Overview zones, action cards, and animated APC mockups — zero MIDI note/CC numbers in user-facing copy).
6. **Version bump (for user-visible feature batches):** Bump `versionCode` / `versionName` in `clients/android/app/build.gradle.kts` AND the matching version footer string in `ui/ConnectionSettingsSheet.kt`.
7. **`clients/android/app/src/test/.../LoomControlEngineTest.kt`:** Update changed expectations and add deterministic unit tests covering every new gesture, LED color/blink state, alias transition, and disconnect path.

## 4. Update Documentation

Update the **LCP v1** tables and **APC Key 25 MK2 Control Highlights** in `README.md` so the repository root stays the single source of truth.

## 5. Full Cross-Stack Verification & Hardware Deployment

```sh
# 1. Android unit tests + Debug & Release APK builds
(cd clients/android && ANDROID_HOME="$HOME/Library/Android/sdk" ./gradlew testDebugUnitTest assembleDebug assembleRelease)

# 2. Install & launch Debug APK on connected Android phone (TLS mDNS auto-selects serial)
SERIAL=$("$ADB" devices | awk '$2=="device"{print $1; exit}')
"$ADB" -s "$SERIAL" install -r clients/android/app/build/outputs/apk/debug/app-debug.apk
"$ADB" -s "$SERIAL" shell am start -n com.example.loom8control/.MainActivity

# 3. Real FM-1 Standard & SD Card release builds + UPKR boot_pack check (if firmware changed)
./build.sh --card --release <ver>-lc && UPKR="$UPKR" sh base/tests/boot_pack_test.sh "$PWD/app/build"
./build.sh --release <ver>-lc        && UPKR="$UPKR" sh base/tests/boot_pack_test.sh "$PWD/app/build"
git checkout -- app/web/install/firmware.json app/web/install/card/firmware.json 2>/dev/null || true

# 4. Live FM-1 USB flash + smoke check (if firmware changed & FM-1 is connected)
"$HW_PY" base/tools/fm1_install.py --info
"$HW_PY" base/tools/fm1_install.py "app/build/loom-<ver>-lc.fwsc" --yes
"$HW_PY" base/tools/fm1_remote.py crashes   # expect: crashes: none saved
# Send a non-destructive Python mido HELLO -> read snapshot -> BYE check to verify LCP live on silicon
```

## 6. Commit, Push & Open PR

Push the feature branch and open a PR targeting `loom-control` (never push directly to `loom-control`; merge when asked by the user):

```sh
git push -u origin feat/<short-name>
gh pr create -R gabrii/fm1-loom-control --base loom-control --head feat/<short-name> \
  --title "<concise UX change title>" \
  --body "<summary of firmware/LCP/Android/Visual Guide changes, build sizes, and test/hardware results>"
```
