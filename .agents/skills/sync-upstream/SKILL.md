---
name: sync-upstream
description: >-
  Merge upstream charlesvestal/fm1-loom updates into the loom-control branch, audit
  LCP v1 firmware and Android compatibility for behavioral drift, resolve conflicts,
  and verify all host, LCP, E2E, and device release builds. Use when the user asks to
  sync, pull, or update loom-control from upstream.
---

# Sync `loom-control` with Upstream LOOM-8

Follow this workflow to pull new commits or releases from `upstream/main` (`charlesvestal/fm1-loom`) — and its `base/` submodule (`charlesvestal/fm1-base` via our fork `gabrii/fm1-base`) — into `loom-control` without breaking LCP v1, Android compatibility, CI submodule clones, or Standard/SD Card memory budgets.

> **Execution & Delegation:** The main agent only coordinates, diagnoses, and reviews. Delegate builds, test sweeps, APK compiles, flashing, and git/PR mechanics to fresh single-use `flash` subagents (`Model="flash"`). Whenever restoring FM-1 backups or project packs over USB, use `build/hw_qa/loom-restorer.fwsc` (`FM1B_AUTO_RESTORE=1`) via `tools/perf/verify_hw.py` so restores run unattended with zero physical `SEL` presses (never enable `FM1B_AUTO_RESTORE` in release builds or upstream PRs). For real-FM-1 verification, run `verify_hw.py backup-user` once at campaign start and `restore-user` once at campaign end, and use `--tier deep` (or same-flash `--tier quick` -> `--no-flash --resume --tier deep`).

## Repository & Submodule Topology

- **Outer repo (`gabrii/fm1-loom-control`):**
  - `main`: untouched mirror of `charlesvestal/fm1-loom:main` (`.gitmodules` still points to `charlesvestal/fm1-base`).
  - `loom-control`: default fork branch (`.gitmodules` points `base` to `https://github.com/gabrii/fm1-base`).
- **Submodule (`base/` -> `gabrii/fm1-base`):**
  - `main`: untouched mirror of `charlesvestal/fm1-base:main`.
  - `loom-control` *(only when carrying fork-only `fm1-base` commits not yet merged upstream)*: fork branch for `fm1-base` customizations.
  - Local remotes inside `base/`: `origin` = `https://github.com/gabrii/fm1-base` (SSH push URL `git@github.com:gabrii/fm1-base.git`), `upstream` = `https://github.com/charlesvestal/fm1-base`.
  - Nested submodule `base/bsp/` tracks `https://github.com/hugelton/felucca-bsp` directly.

> **Critical submodule invariant:** Because `.gitmodules` on `loom-control` points to `https://github.com/gabrii/fm1-base`, **any commit that `loom-control`'s `base` gitlink points to MUST already exist on `gabrii/fm1-base`** before pushing `loom-control`. Otherwise fresh clones (`git clone --recursive`) and GitHub Actions CI (`git submodule update --init --recursive`) will fail with an unadvertised ref error.

## Environment Defaults

```sh
export PATH="/Users/gab/.pyenv/versions/3.11.5/bin:$PATH"
export PYTHON=/Users/gab/.pyenv/versions/3.11.5/bin/python
export AC79_SDK=/Users/gab/side/fm1-loom-controller/base/.toolchain/ac79-sdk
export UPKR="$HOME/.cargo/bin/upkr"
```

## 0. Sync the `base` Submodule Fork (`gabrii/fm1-base`) First

Always bring `gabrii/fm1-base:main` up to date with `charlesvestal/fm1-base:main` **before** merging `upstream/main` into `loom-control`:

```sh
cd /Users/gab/side/fm1-loom-controller

# Ensure local base remotes exist (one-time per clone)
git submodule sync -- base
git -C base remote add upstream https://github.com/charlesvestal/fm1-base 2>/dev/null || true
git -C base remote set-url --push origin git@github.com:gabrii/fm1-base.git

# Fast-forward gabrii/fm1-base:main to charlesvestal/fm1-base:main
gh repo sync gabrii/fm1-base -b main
# (Equivalent via git: git -C base fetch upstream && git -C base push origin upstream/main:refs/heads/main)
git -C base fetch --multiple origin upstream
```

## 1. Fetch & Audit Upstream Changes

```sh
cd /Users/gab/side/fm1-loom-controller
git fetch upstream --tags
git log --oneline origin/main..upstream/main
git diff --submodule=log origin/main..upstream/main -- base
```

Before merging, scan the upstream commit log for changes that **auto-merge without git conflicts** yet require adapting `app/controller.c` or `clients/android/`:

- **`PAGE_NAME` enum (`app/pages.c`):** Did upstream insert, remove, or reorder pages? Update `ctl_wire_page()` in `app/controller.c` so existing LCP v1 wire page IDs (`0..37`, plus `38` for `P_EUC`, etc.) remain stable for installed Android APKs, and check `CTL_NO_MIRROR_LO` / `CTL_EDIT_JUMP_LO` bit positions (`< 32`).
- **Engine / Kit / MIDI pages & parameters (`app/pages.c`, `app/dsp/synth.h`):** Check `ctl_param_resolve()`, `ctl_r2_page()`, `LCP_CMD_PARAM_DELTA/SET` page jumps, and `ctl_sync_sel()` (`ds_chg` descriptor invalidation).
- **Patterns, scenes, kits, and MIDI routing (`app/ui.c`, `app/midicc.c`, `app/seq/`):** Check `pat_none()` / `PAT_NONE` (`0x7F`), `kit_note0()`, `NPROJ`, `solo_begin()`/`solo_end()`, and `eng_kit_hit`.
- **Build & packing config (`app/fm1.toml`, `tools/size_fns.py`, `base/`):** Watch for new `fm1.toml` keys (e.g. `boot_pack = "upkr"`, `bt_audio_*`), toolchain bumps, and ensure `app/controller.c` stays in `SIZE_FILES` in `tools/size_fns.py`.

## 2. Create a PR Branch, Merge `upstream/main`, & Sync Submodules

Open a PR branch rather than pushing directly to `loom-control`:

```sh
git checkout -b sync-upstream-<ver> origin/loom-control
git merge --no-ff upstream/main
git submodule sync -- base
git submodule update --init --recursive
```

### Updating the `base` Gitlink (Two Cases)

Check whether `gabrii/fm1-base` currently carries fork-only commits (a `loom-control` branch ahead of `main`):

- **Case A — No fork-only `fm1-base` commits (default):** Step 0 already mirrored `charlesvestal/fm1-base:main` into `gabrii/fm1-base:main`, so `git submodule update --init --recursive` checks out the exact upstream `base` commit directly from `gabrii/fm1-base`. Verify that commit is pushed on `origin` (`git -C base branch -r --contains HEAD | grep origin/`).
- **Case B — Fork-only `fm1-base` commits live on `gabrii/fm1-base:loom-control`** (for example `FM1B_AUTO_RESTORE`, which lives on `gabrii/fm1-base`'s `loom-control` branch):
  1. Note the new upstream `base` SHA pinned by `upstream/main`: `UP_BASE=$(git rev-parse upstream/main:base)`.
  2. In `base/` (or a clean `fm1-base` worktree), open a PR in `gabrii/fm1-base` merging `$UP_BASE` into `loom-control`, verify `sh base/tests/run_tests.sh`, and merge the PR in `gabrii/fm1-base` first.
  3. Point the outer repo's `base` gitlink to that merged `origin/loom-control` commit (`git -C base checkout origin/loom-control && git -C base submodule update --init --recursive && git add base`) so fork `fm1-base` commits are preserved.

### Expected Conflict Resolution Rules

- **`.gitmodules`:** Keep the fork submodule URL (`git checkout --ours .gitmodules && git add .gitmodules` — `base` stays on `https://github.com/gabrii/fm1-base`).
- **`README.md`:** Keep the fork README (`git checkout --ours README.md && git add README.md` — upstream credits are referenced via `LICENSING.md`).
- **`app/app.c`:** Keep upstream changes alongside `#include "controller.h"`, `#include "controller.c"`, `ctl_sysex(p, n) || smp_frame(p, n)`, and the 2-strip `C O N T R O L` `app_splash()`.
- **`app/ui.c`:** Keep all upstream UI/LED/audition improvements while preserving `act_kit_trk()`, `ctl_init()`, `ctl_frame()`, `ctl_ext_keys_mask()`, and conductor-snap sibling LED mirroring in `leds()`.
- **`app/fm1.toml`:** Keep **both** upstream runtime/packer flags **and** fork URLs (`repo`, `install`, `site` pointing to `gabrii/fm1-loom-control`).

## 3. Adapt Firmware & Minimal App Compatibility

- Apply any needed adaptations in `app/controller.c` — including bumping `fw_maj, fw_min` in `ctl_emit_hello_reply()` to match the new upstream version and updating the matching `fw == (0, <min>)` assertions (plus new adaptation tests) in `tests/host/controller_test.py`.
- Keep `clients/android/` untouched unless strictly required for wire compatibility (e.g. handling a new sentinel value or new wire page ID in `LcpConstants.kt` / `LoomControlEngine.kt`). If modified, update the LCP v1 spec tables in `README.md` to match.

## 4. Verification Sequence

Run in this order so fast checks catch issues before device compiles:

```sh
# 1. Build Standard & SD Card host binaries
./build.sh --host
./build.sh --card --host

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
./build.sh --card --release <ver>-lc && UPKR="$UPKR" sh base/tests/boot_pack_test.sh "$PWD/app/build"
./build.sh --release <ver>-lc      && UPKR="$UPKR" sh base/tests/boot_pack_test.sh "$PWD/app/build"
git checkout -- firmware.json   # --release rewrites firmware.json; restore merged version

# 6. Optional live FM-1 hardware smoke check (if an FM-1 is connected over USB)
HW_PY=/Users/gab/g22/base/.venv/bin/python
"$HW_PY" base/tools/fm1_install.py "app/build/loom-<ver>-lc.fwsc" --yes
"$HW_PY" base/tools/fm1_remote.py crashes   # expect: crashes: none saved
# Verify live USB-MIDI LCP HELLO (7D 4C 50 01 01 01 7F 00 43) -> HELLO_REPLY (fw=0.<ver>) + full snapshot + BYE
```

### Memory Budget Gotchas to Check in Step 5

- **`.spare` (`NOINIT`)**, **`.cache_ram` (6-way `24,576 B`)**, and **SRAM `pool_spare` (`1520 B` Standard / `600 B` SD Card):** Upstream regularly grows `.spare`, `.cache_ram`, and `.bss`. Keep `ctl` and `ctl_ble_q` in regular SRAM `.bss` (tightly alignment-packed, `CTL_RX_MAX = 16u`, 16-bit delta hashes) rather than `.cache_ram`/`.spare` unless SRAM `pool_spare` runs tighter than `.cache_ram`.
- **Standard flash slot (`597,948 B`):** `unity_opt = "z"` already builds `unity.o` at `-Oz`. If an upstream release pushes Standard over the slot, first check `tools/size_fns.py` for newly added non-per-sample functions in `o2/*.c` (`COLD` for leaf/setup/clock helpers — never a wrapper that exclusively calls a hot loop, since `cold_helpers()` propagates `COLD` downward; `OPTSIZE` (`-Os + nooutline`) for secondary non-dominant effects) and tighten `app/controller.c`.
- Check that both **Standard** and **SD Card** pass all linker, `.ram_text`, `.cache_ram`, SRAM `pool_spare`, and UPKR `boot_pack_test.sh` checks.

## 5. Commit, Push PR Branch, & Optionally Sync `main` Mirror

```sh
git push -u origin sync-upstream-<ver>
gh pr create -R gabrii/fm1-loom-control --base loom-control --head sync-upstream-<ver> \
  --title "Sync loom-control with upstream <ver> (<short_sha>)" \
  --body "<summary of upstream commits, any LCP adaptations, Flash/SRAM sizes, and test results>"

# Optional: keep fork's untouched upstream mirror branches current
gh repo sync gabrii/fm1-base -b main
git checkout main && git merge --ff-only upstream/main && git push origin main
git checkout sync-upstream-<ver> && git submodule sync -- base && git submodule update --init --recursive
```
