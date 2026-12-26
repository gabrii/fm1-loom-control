---
name: sync-upstream
description: >-
  Merge upstream charlesvestal/fm1-loom and charlesvestal/fm1-base updates into the
  loom-control branch, audit LCP v1 firmware and Android compatibility for behavioral
  drift or newly upstreamed duplicates, resolve conflicts, report memory headroom,
  and verify all host, LCP, Android, and device release builds. Use when the user
  asks to sync, pull, or update loom-control from upstream.
---

# Sync `loom-control` with Upstream LOOM-8

Follow this workflow to pull new commits or releases from `upstream/main` (`charlesvestal/fm1-loom`) — and its `base/` submodule (`charlesvestal/fm1-base` via our fork `gabrii/fm1-base`) — into `loom-control` without breaking LCP v1, Android compatibility, CI submodule clones, or Standard/SD Card memory budgets.

> **Execution, Review & PR Ownership:**
> - **Cheaper subagents** *(Antigravity: `flash`; Claude Code: **Haiku** for builds, test sweeps, flashing, and verification; **Sonnet** for routine conflict resolution and localized adaptations)* execute builds, merges, and verification sweeps in fresh single-use workers.
> - **Main / stronger model** *(Antigravity main model; Claude Code **Opus**)* audits upstream behavioral drift, reviews & signs off on all diffs/test outputs/memory headroom, and personally authors/opens the PR.
> - For real-FM-1 verification, use `tools/perf/verify_hw.py` (`backup-user` once at start, `restore-user` once at end via zero-`SEL` restorer, `--tier deep` or same-flash `quick -> deep`).

## Repository & Submodule Topology

- **Outer repo (`gabrii/fm1-loom-control`):**
  - `main`: untouched mirror of `charlesvestal/fm1-loom:main` (`.gitmodules` points to `charlesvestal/fm1-base`).
  - `loom-control`: default fork branch (`.gitmodules` points `base` to `https://github.com/gabrii/fm1-base`).
- **Submodule (`base/` -> `gabrii/fm1-base`):**
  - `main`: untouched mirror of `charlesvestal/fm1-base:main`.
  - `loom-control`: fork branch carrying fork-only `fm1-base` additions (e.g. `FM1B_AUTO_RESTORE` in `device/unity.c`).
  - Local remotes inside `base/`: `origin` = `https://github.com/gabrii/fm1-base` (SSH push URL `git@github.com:gabrii/fm1-base.git`), `upstream` = `https://github.com/charlesvestal/fm1-base`.
  - Nested submodule `base/bsp/` tracks `https://github.com/hugelton/felucca-bsp` directly.

> **Critical submodule invariant:** Because `.gitmodules` on `loom-control` points to `https://github.com/gabrii/fm1-base`, **any commit that `loom-control`'s `base` gitlink points to MUST already exist on `gabrii/fm1-base`** before pushing `loom-control`. Otherwise fresh clones (`git clone --recursive`) and GitHub Actions CI will fail with an unadvertised ref error.

## Environment Defaults

```sh
export PATH="/Users/gab/.pyenv/versions/3.11.5/bin:$PATH"
export PYTHON=/Users/gab/.pyenv/versions/3.11.5/bin/python
export AC79_SDK=/Users/gab/side/fm1-loom-controller/base/.toolchain/ac79-sdk
export UPKR="$HOME/.cargo/bin/upkr"
export HW_PY=/Users/gab/g22/base/.venv/bin/python
```

## 0. Sync the `base` Submodule Fork (`gabrii/fm1-base`) First

Always bring `gabrii/fm1-base:main` up to date with `charlesvestal/fm1-base:main` **before** merging `upstream/main` into `loom-control`:

```sh
cd /Users/gab/side/fm1-loom-controller

git submodule sync -- base
git -C base remote add upstream https://github.com/charlesvestal/fm1-base 2>/dev/null || true
git -C base remote set-url --push origin git@github.com:gabrii/fm1-base.git

gh repo sync gabrii/fm1-base -b main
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

- **Previously fork-only features now upstream:** Check if any fork UX tweak, optimization, or MIDI fix has landed upstream — remove our fork duplicate cleanly in favor of upstream's version.
- **`PAGE_NAME` enum (`app/pages.c`):** Did upstream insert, remove, or reorder pages? Update `ctl_wire_page()` in `app/controller.c` so existing LCP v1 wire page IDs (`0..37`, `38` Euclid, `39` Record Settings, `40` Step Edit, `41` `P_NOFX`) remain stable for installed Android APKs, and check `LcpConstants.kt` (`pageNameFor`, `sectionFor`, `isProjectWidePage`).
- **Top 4 encoders & always-mirrored Row 2 (`app/ui.c`, `app/pages.c`, `app/controller.c`):** Check that `input()` in `app/ui.c` still ends in `encoders(ev)` (upstream's encoder code, in place, split off so `ctl_enc()` in `app/controller.c` can call it), `ctl_presets_text()`, `kn->lst` / `kn->glb` (`LCP_PF_LIST` / `LCP_PF_GLOBAL`), and `ctl_sync_sel()`.
- **Patterns, scenes, aux tracks, kits, and MIDI routing (`app/ui.c`, `app/midicc.c`, `app/seq/`):** Check `pat_none()` / `PAT_NONE`, `pats.weave[]` / `pats.mod[]` / `pats.scene_mod[]`, `kit_note0()` (trailing `kit0` byte in `TRACK_INFO`), `NPROJ`, `solo_begin()`/`solo_end()`, `heard[128]`, and `eng_kit_hit`.
- **Build & packing config (`app/fm1.toml`, `tools/size_fns.py`, `base/`):** Watch for new `fm1.toml` keys, toolchain bumps, and ensure `app/controller.c` stays in `SIZE_FILES` in `tools/size_fns.py`.

## 2. Create a PR Branch, Merge `upstream/main`, & Sync Submodules

Open a PR branch rather than pushing directly to `loom-control`:

```sh
git checkout -b sync-upstream-<ver> origin/loom-control
git merge --no-ff upstream/main
git submodule sync -- base
git submodule update --init --recursive
```

### Updating the `base` Gitlink (Two Cases)

- **Case A — No fork-only `fm1-base` commits:** Step 0 mirrored `charlesvestal/fm1-base:main` into `gabrii/fm1-base:main`, so `git submodule update --init --recursive` checks out the exact upstream `base` commit from `gabrii/fm1-base`. Verify with `git -C base branch -r --contains HEAD | grep origin/`.
- **Case B — Fork-only `fm1-base` commits live on `gabrii/fm1-base:loom-control`** (e.g. `FM1B_AUTO_RESTORE`):
  1. Note the new upstream `base` SHA pinned by `upstream/main`: `UP_BASE=$(git rev-parse upstream/main:base)`.
  2. Open & merge a PR in `gabrii/fm1-base` merging `$UP_BASE` into `loom-control` (verifying `sh base/tests/run_tests.sh`).
  3. Point the outer repo's `base` gitlink to that merged `origin/loom-control` commit (`git -C base checkout origin/loom-control && git -C base submodule update --init --recursive && git add base`).

### Expected Conflict Resolution Rules

- **`.gitmodules`:** Keep fork URL (`git checkout --ours .gitmodules && git add .gitmodules` — `base` stays on `https://github.com/gabrii/fm1-base`).
- **`README.md`:** Keep fork README (`git checkout --ours README.md && git add README.md`).
- **`app/app.c`:** Keep upstream changes alongside `#include "controller.h"`, `#include "controller.c"`, `ctl_sysex(p, n) || smp_frame(p, n)`, and the 2-strip `C O N T R O L` `app_splash()`.
- **`app/ui.c`:** Keep all upstream UI/LED/audition improvements while preserving `encoders()`, `ctl_init()`, `ctl_frame()`, `ctl_ext_keys_mask()`, and fork snap-LED behavior.
- **Keep the difference small:** code only the controller uses lives in `app/controller.c`; in upstream's files only hooks and splits, made in place with upstream's lines and names left where they are. When upstream merges something the fork had early, take upstream's version, except for the tweaks the README says stay a difference of this fork (the list knobs' sliding pill, for one). Check with `git diff --stat upstream/main -- app/ui.c app/pages.c`.
- **`app/fm1.toml`:** Keep **both** upstream runtime/packer flags **and** fork URLs (`repo`, `install`, `site` pointing to `gabrii/fm1-loom-control`).

## 3. Adapt Firmware & Minimal App Compatibility

- Apply any needed adaptations in `app/controller.c` — including bumping `fw_maj, fw_min` in `ctl_emit_hello_reply()` to match the new upstream version and updating `fw == (0, <min>)` assertions in `tests/host/controller_test.py`.
- Keep `clients/android/` untouched unless required for wire compatibility or new upstream features (e.g. new wire page IDs, engine names, or `kit_note0` changes). If modified, update `README.md` and `LoomControlEngineTest.kt` to match.

## 4. Verification Sequence

Run in this order so fast checks catch issues before device compiles:

```sh
# 1. Build Standard & SD Card host binaries
./build.sh --host && ./build.sh --card --host

# 2. Run LCP, BLE SysEx, and C DSP/sequencer/chord tests
"$PYTHON" tests/host/controller_test.py
cc -O2 -Wall -Wextra -Ibase/include -Ibase/bt/ble -Ibase/device \
  -o /tmp/ctl_ble_test tests/host/controller_ble_test.c && /tmp/ctl_ble_test && rm -f /tmp/ctl_ble_test
sh tests/host/seq_test.sh && sh tests/host/chords_test.sh && sh tests/host/chordline.sh

# 3. Run all upstream scenarios + layout audit (outputs to /tmp so repo stays clean)
for f in tests/scenarios/*.xy; do
  n=$(basename "$f" .xy)
  mkdir -p "/tmp/loom_scen/$n"
  ./app/build/host/loom_host "$f" "/tmp/loom_scen/$n" >/dev/null || { echo "FAIL: $f"; exit 1; }
done
"$PYTHON" tools/layout_sweep.py /tmp/lsweep.xy
./app/build/host/loom_host /tmp/lsweep.xy /tmp/lsweep_out >/dev/null
rm -rf /tmp/loom_scen /tmp/lsweep.xy /tmp/lsweep_out

# 4. Run Android unit tests (if clients/android/ changed)
(cd clients/android && ANDROID_HOME="$HOME/Library/Android/sdk" ./gradlew testDebugUnitTest --console=plain)

# 5. Build BOTH real FM-1 release targets + verify UPKR boot_pack & record memory headroom
./build.sh --card --release <ver>-lc && UPKR="$UPKR" sh base/tests/boot_pack_test.sh "$PWD/app/build"
./build.sh --release <ver>-lc        && UPKR="$UPKR" sh base/tests/boot_pack_test.sh "$PWD/app/build"
git checkout -- app/web/install/firmware.json app/web/install/card/firmware.json 2>/dev/null || true

# 6. Optional live FM-1 hardware smoke check (if connected over USB)
"$HW_PY" base/tools/fm1_install.py --info
"$HW_PY" base/tools/fm1_install.py "app/build/loom-<ver>-lc.fwsc" --yes
"$HW_PY" base/tools/fm1_remote.py crashes   # expect: crashes: none saved
```

### Memory Budget Gotchas to Check & Report

Always report remaining **Flash, Free SRAM, and `.cache_ram` app free** for BOTH Standard and SD Card builds:
- **`.spare` (`NOINIT`)**, **`.cache_ram` (`24,576 B` 6-way)**, and **SRAM `pool_spare` (`1520 B` Standard / `600 B` SD Card):** Keep `ctl` and `ctl_ble_q` tightly packed in regular SRAM `.bss`.
- **Standard flash slot (`597,948 B`):** If an upstream release pushes Standard near the limit, check `tools/size_fns.py` (`COLD` for leaf/setup helpers — never wrappers calling hot DSP loops; `OPTSIZE` for secondary effects) and tighten `app/controller.c`.

## 5. Commit, Push PR Branch, & Optionally Sync `main` Mirror

```sh
git push -u origin sync-upstream-<ver>
gh pr create -R gabrii/fm1-loom-control --base loom-control --head sync-upstream-<ver> \
  --title "Sync loom-control with upstream <ver> (<short_sha>)" \
  --body "<summary of upstream commits, any LCP adaptations, Flash/SRAM/cache_ram headroom, and test results>"

# Optional: keep fork's untouched upstream mirror branches current
gh repo sync gabrii/fm1-base -b main
git checkout main && git merge --ff-only upstream/main && git push origin main
git checkout sync-upstream-<ver> && git submodule sync -- base && git submodule update --init --recursive
```
