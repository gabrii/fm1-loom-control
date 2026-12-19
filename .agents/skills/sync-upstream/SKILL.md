---
name: sync-upstream
description: >-
  Merge upstream charlesvestal/fm1-loom updates into the loom-control branch, audit
  LCP v1 firmware and Android compatibility for behavioral drift, resolve conflicts,
  and verify all host, LCP, E2E, and device release builds. Use when the user asks to
  sync, pull, or update loom-control from upstream.
---

# Sync `loom-control` with Upstream LOOM-8

Follow this workflow to pull new commits or releases from `upstream/main` (`charlesvestal/fm1-loom`) into `loom-control` without breaking LCP v1, Android compatibility, or Standard/SD Card memory budgets.

## Environment Defaults

```sh
export PYTHON=/Users/gab/.pyenv/versions/3.11.5/bin/python
export AC79_SDK=/Users/gab/side/fm1-loom-controller/base/.toolchain/ac79-sdk
export UPKR="$HOME/.cargo/bin/upkr"
```

## 1. Fetch & Audit Upstream Changes

```sh
cd /Users/gab/side/fm1-loom-controller
git fetch upstream --tags
git log --oneline origin/main..upstream/main
```

Before merging, scan the upstream commit log for changes that **auto-merge without git conflicts** yet require adapting `app/controller.c` or `clients/android/`:

- **`PAGE_NAME` enum (`app/pages.c`):** Did upstream insert, remove, or reorder pages? Update `ctl_wire_page()` in `app/controller.c` so existing LCP v1 wire page IDs (`0..37`, plus `38` for `P_EUC`, etc.) remain stable for installed Android APKs, and check `CTL_NO_MIRROR_LO` / `CTL_EDIT_JUMP_LO` bit positions (`< 32`).
- **Engine / Kit / MIDI pages & parameters (`app/pages.c`, `app/dsp/synth.h`):** Check `ctl_param_resolve()`, `ctl_r2_page()`, `LCP_CMD_PARAM_DELTA/SET` page jumps, and `ctl_sync_sel()` (`ds_chg` descriptor invalidation).
- **Patterns, scenes, kits, and MIDI routing (`app/ui.c`, `app/midicc.c`, `app/seq/`):** Check `pat_none()` / `PAT_NONE` (`0x7F`), `kit_note0()`, `NPROJ`, `solo_begin()`/`solo_end()`, and `eng_kit_hit`.
- **Build & packing config (`app/fm1.toml`, `tools/size_fns.py`, `base/`):** Watch for new `fm1.toml` keys (e.g. `boot_pack = "upkr"`, `bt_audio_*`), toolchain bumps, and ensure `app/controller.c` stays in `SIZE_FILES` in `tools/size_fns.py`.

## 2. Merge `upstream/main` & Sync Submodules

```sh
git checkout loom-control
git merge --no-ff upstream/main
git submodule update --init --recursive
```

### Expected Conflict Resolution Rules

- **`README.md`:** Keep the minimal `LOOM-8 Control` fork README (upstream credits are referenced via `LICENSING.md`).
- **`app/app.c`:** Keep upstream changes alongside `#include "controller.h"`, `#include "controller.c"`, `ctl_sysex(p, n) || smp_frame(p, n)`, and the 2-strip `C O N T R O L` `app_splash()`.
- **`app/ui.c`:** Keep all upstream UI/LED/audition improvements while preserving `act_kit_trk()`, `ctl_init()`, `ctl_frame()`, `ctl_ext_keys_mask()`, and conductor-snap sibling LED mirroring in `leds()`.
- **`app/fm1.toml`:** Keep **both** upstream runtime/packer flags **and** fork URLs (`repo`, `install`, `site` pointing to `gabrii/fm1-loom-control`).

## 3. Adapt Firmware & Minimal App Compatibility

- Apply any needed adaptations in `app/controller.c` (bump `fw_maj, fw_min` in `ctl_emit_hello_reply()` to match the new upstream version) and add regression coverage in `tests/host/controller_test.py`.
- Keep `clients/android/` untouched unless strictly required for wire compatibility (e.g. handling a new sentinel value or new wire page ID in `LcpConstants.kt` / `LoomControlEngine.kt`). If modified, sync those exact files to `/Users/gab/android_app` if that workspace is still active.

## 4. Verification Sequence

Run in this order so fast checks catch issues before device compiles:

```sh
# 1. Build Standard & SD Card host binaries
"$PYTHON" ./build.sh --host
"$PYTHON" ./build.sh --card --host

# 2. Run LCP, full-stack E2E, TouchOSC sandbox, and BLE SysEx tests
"$PYTHON" tests/host/controller_test.py
"$PYTHON" tests/host/e2e_integration_test.py
"$PYTHON" tests/host/touchosc_v09_test.py
cc -O2 -Wall -Wextra -Ibase/include -Ibase/bt/ble -Ibase/device \
  -o /tmp/ctl_ble_test tests/host/controller_ble_test.c && /tmp/ctl_ble_test && rm -f /tmp/ctl_ble_test

# 3. Run all upstream scenarios + layout audit (write outputs to /tmp so repo root stays clean!)
for f in tests/scenarios/*.xy; do
  n=$(basename "$f" .xy)
  mkdir -p "/tmp/loom_scen/$n"
  ./app/build/host/loom_host "$f" "/tmp/loom_scen/$n" >/dev/null || { echo "FAIL: $f"; exit 1; }
done
"$PYTHON" tools/layout_sweep.py /tmp/lsweep.xy
./app/build/host/loom_host /tmp/lsweep.xy /tmp/lsweep_out >/dev/null
rm -rf /tmp/loom_scen /tmp/lsweep.xy /tmp/lsweep_out

# 4. Run Android unit tests (if clients/android/ changed)
(cd clients/android && ANDROID_HOME="$HOME/Library/Android/sdk" ./gradlew testDebugUnitTest)

# 5. Build BOTH real FM-1 release targets + verify UPKR boot_pack
cp firmware.json /tmp/firmware.json.bak
./build.sh --card --release <ver>-lc && UPKR="$UPKR" sh base/tests/boot_pack_test.sh "$PWD/app/build"
./build.sh --release <ver>-lc      && UPKR="$UPKR" sh base/tests/boot_pack_test.sh "$PWD/app/build"
mv /tmp/firmware.json.bak firmware.json
```

### Memory Budget Gotchas to Check in Step 5

- **`.spare` (`NOINIT`)** and **`.cache_ram` (2-way `8192 B`):** Upstream frequently grows `.spare` and `.cache_ram`. Keep `ctl` and `ctl_ble_q` in regular SRAM `.bss` unless SRAM `pool_spare` becomes tighter than `.cache_ram`.
- Check that both **Standard** (`pool_spare = 1520 B`) and **SD Card** (`pool_spare = 600 B`) pass all linker, `.ram_text`, `.cache_ram`, and UPKR `boot_pack_test.sh` checks.

## 5. Commit & Sync Branches

```sh
git push origin loom-control
git checkout main && git merge --ff-only upstream/main && git push origin main
git checkout loom-control && git submodule update --init --recursive
```
