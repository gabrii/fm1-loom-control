---
name: optimize-firmware
description: >-
  Run Flash, SRAM, and CPU optimization campaigns on LOOM-8 firmware with bit-exact
  DSP/WAV/slew/UI parity checks and optional real-FM-1 silicon A/B profiling. Use when
  the user asks to optimize firmware size/memory/performance, run the QA optimization
  loop, or coordinate an optimization swarm.
---

# Optimize LOOM-8 Firmware

This skill defines the end-to-end loop for shrinking Flash/SRAM or improving CPU headroom on LOOM-8 while guaranteeing bit-exact audio/DSP output, pixel-exact UI parity (or reviewed visual waivers), and zero hardware regressions.

> **Delegation & Zero-`SEL` Policy:** The main agent only plans, diagnoses, reviews, and coordinates. Always delegate builds, `verify_opt.py`, `verify_hw.py`, `release-qa`, and unattended backup/restore to **fresh single-use `flash` subagents** (`Model="flash"`). **Never ask the user to press physical `SEL` on the FM-1** — always use `verify_hw.py`'s cached `build/hw_qa/loom-restorer.fwsc` (`FM1B_AUTO_RESTORE=1`) so factory pack loads and user backup restores run unattended while tested stock, candidate, and release firmwares stay 100% unmodified. Never pass `--no-auto-restorer` unless explicitly requested.

## Environment Defaults

Set these when running builds or verification tools on macOS:

```sh
export PYTHON=/Users/gab/.pyenv/versions/3.11.5/bin/python
export AC79_SDK=/Users/gab/side/fm1-loom-controller/base/.toolchain/ac79-sdk
export UPKR="$HOME/.cargo/bin/upkr"
# Python env with mido + python-rtmidi + numpy + Pillow for real-FM-1 USB tests:
export HW_PY=/Users/gab/g22/base/.venv/bin/python
```

> **Architecture rule:** The verification harness (`tools/perf/verify_opt.py` and `tools/perf/verify_hw.py`) lives on the `loom-control` branch, while upstreamable optimizations live in a **clean git worktree** branched directly off `upstream/main`. Always drive the harness against that clean worktree with `--repo <worktree>` so upstream PRs never carry fork files.
>
> **When an optimization lives in `base/` (`fm1-base`):** Create the clean `fm1-opt-<topic>` worktree off `upstream/main`, then check out a topic branch inside `base/` off `charlesvestal/fm1-base:main` (`git -C base checkout -b opt-<topic> origin/main`). Run the exact same `verify_opt.py` / `verify_hw.py` baseline-and-compare loop against `/Users/gab/side/fm1-opt-<topic>` (plus `sh base/tests/run_tests.sh`), push the `base/` branch to `gabrii/fm1-base`, and open the upstream PR against `charlesvestal/fm1-base:main` (see `contribute-upstream`). *(If an optimization targets `base/bsp/`, that lives one submodule deeper in `hugelton/felucca-bsp`.)*

## Core Optimization Loop

### 1. Create a Clean Worktree from `upstream/main`

```sh
git fetch upstream --tags
git worktree add -b opt-<topic> /Users/gab/side/fm1-opt-<topic> upstream/main
cd /Users/gab/side/fm1-opt-<topic>
git submodule update --init --recursive --reference /Users/gab/side/fm1-loom-controller/base
```

### 2. Capture the Stock Baseline FIRST (Before Any Edits)

Always record a fresh baseline on the untouched stock worktree so every delta is measured against the exact same base commit and toolchain:

```sh
cd /Users/gab/side/fm1-loom-controller

# Host + Firmware baseline (Standard & SD Card flash/SRAM/stacks, 1,603 dsp_hash cases,
# 19 workflow_bench + ASAN/UBSAN, 20 stereo WAV SHA-256s, 176 slew_test controls,
# 168 UI screenshots, screen-reader speech, and full tests/run_tests.sh):
"$PYTHON" tools/perf/verify_opt.py save /tmp/opt_base.json --repo /Users/gab/side/fm1-opt-<topic>
```

If an FM-1 is attached over USB and you plan to validate on real silicon, also capture the stock hardware baseline on a DEV build (`LOOM_DIAG=1`):

```sh
# 0. Snapshot real user projects/presets ONCE at campaign start (refuses to overwrite):
"$HW_PY" tools/perf/verify_hw.py backup-user

# 1. Build stock DEV firmware & factory packs:
(cd /Users/gab/side/fm1-opt-<topic> && ./build.sh --dev)
"$HW_PY" tools/perf/verify_hw.py pack --repo /Users/gab/side/fm1-opt-<topic> --out /tmp/hw_packs

# 2. Flash stock ONCE -> quick gate -> escalate on the SAME flash to deep:
"$HW_PY" tools/perf/verify_hw.py save /tmp/hw_base.json \
  --repo /Users/gab/side/fm1-opt-<topic> \
  --pkg /Users/gab/side/fm1-opt-<topic>/app/build/loom-usb.fwsc \
  --packs /tmp/hw_packs --tier quick --no-backup
"$HW_PY" tools/perf/verify_hw.py save /tmp/hw_base.json \
  --repo /Users/gab/side/fm1-opt-<topic> \
  --no-flash --resume --packs /tmp/hw_packs --tier deep --no-backup
```

*(Unattended zero-`SEL` session backup/restore: run `backup-user` **once** at campaign start and `restore-user` **once** at campaign end, passing `--no-backup` on all intermediate runs. `verify_hw.py` automatically builds and caches `build/hw_qa/loom-restorer.fwsc` with `-DFM1B_AUTO_RESTORE=1` from this fork so factory pack loads and user backup restores run unattended while tested stock, candidate, and release firmwares stay 100% unmodified. Pass `--no-restore` on follow-up runs when slots already hold the needed pack, `--no-auto-restorer` only if explicitly asked for manual `SEL` confirmation, or `--clear-crashes` to clear a stale crash record before starting. Never ping-pong `stock quick -> cand quick -> stock deep -> cand deep`.)*

### 3. Implement Optimizations (1 Commit per Optimization)

- Profile where Flash/SRAM actually lives before editing:
  - `~/.pi32v2-llvm/current/bin/llvm-nm -S --size-sort app/build/loom.elf`
  - Inspect `tools/size_fns.py` (`SIZE_FILES`, `COLD`, `RAM_SETS`) and `app/build/unity.pass.ll`.
- Keep **one logical optimization per commit** so upstream maintainers can inspect, accept, or drop each change independently.
- Never put hot per-sample DSP or ISR-reachable functions into `minsize` / machine outlining without real-silicon A/B profiling; host instruction counts can mask XIP flash cache stalls on the AC79 chip.

### 4. Virtual Gate First (`verify_opt.py compare`)

Iterate virtually until every host check passes — never burn FM-1 flash cycles on broken or unverified changes:

```sh
cd /Users/gab/side/fm1-loom-controller
"$PYTHON" tools/perf/verify_opt.py compare /tmp/opt_base.json \
  --repo /Users/gab/side/fm1-opt-<topic> \
  --diff-dir /tmp/opt_diffs
```

- **Zero tolerance** on `dsp_hash`, 20 stereo WAV SHA-256s, 176 `slew_test.sh` dB controls, preset/kit data tables, and `tests/run_tests.sh`.
- **UI pixel diffs:** When a UI refactor intentionally fixes minor pixel inconsistencies, inspect the generated 3-panel composite PNGs (`Before | After | 8x Diff`) in `/tmp/opt_diffs`. Only accept verified harmless diffs by pinning both `before_sha256` and `after_sha256` in a `--waivers <waivers.json>` file.
- **Note on macOS `drumline_test`:** `verify_opt.py` automatically wraps `drumline_test.c` for Apple Silicon instruction-threshold noise while still running all audio assertions.

### 5. Real-Silicon A/B Gate (Batched)

Bundle multiple virtually-verified commits before flashing the FM-1 to minimize flash wear:

```sh
# A. Cycle-accurate 24 MHz DEV A/B comparison (flash candidate ONCE -> quick -> resume deep -> offline compare):
(cd /Users/gab/side/fm1-opt-<topic> && ./build.sh --dev)
"$HW_PY" tools/perf/verify_hw.py save /tmp/hw_cand.json \
  --repo /Users/gab/side/fm1-opt-<topic> \
  --pkg /Users/gab/side/fm1-opt-<topic>/app/build/loom-usb.fwsc \
  --packs /tmp/hw_packs --tier quick --no-backup
"$HW_PY" tools/perf/verify_hw.py save /tmp/hw_cand.json \
  --repo /Users/gab/side/fm1-opt-<topic> \
  --no-flash --resume --packs /tmp/hw_packs --tier deep --no-backup
"$HW_PY" tools/perf/verify_hw.py compare /tmp/hw_base.json /tmp/hw_cand.json

# B. Unmodified Release QA (BLE stack active, LOOM_DIAG=0, real OTA flash + stress + expanded UI walk):
(cd /Users/gab/side/fm1-opt-<topic> && ./build.sh --release <ver>)
"$HW_PY" tools/perf/verify_hw.py release-qa \
  --repo /Users/gab/side/fm1-opt-<topic> \
  --pkg /Users/gab/side/fm1-opt-<topic>/app/build/loom-<ver>.fwsc \
  --tier deep

# C. Restore real user projects/presets ONCE at campaign end (zero-SEL; add --reflash PKG if needed):
"$HW_PY" tools/perf/verify_hw.py restore-user
```

Reject or refine any commit that increases real-silicon CPU load or drops stack headroom beyond tolerance.

### 6. Prepare & Open Upstream PR

- Rebase onto latest `upstream/main` if it moved, and re-run `verify_opt.py compare` against a fresh baseline.
- Summarize Flash and SRAM savings by **percentage** (alongside bytes) for both Standard and SD Card builds.
- **GitHub formatting gotcha:** Never label commits `#1`, `#2`, etc. in PR titles/bodies — GitHub auto-links `#N` to unrelated upstream issues.

## Swarm Coordination (`/swarm`)

For multi-issue optimization campaigns, split work cleanly into **3 sequential roles** sharing the clean worktree (`workspace: "inherit"` — do not let two workers edit files concurrently):

| Role | Model | Owns | Does NOT Do |
| --- | --- | --- | --- |
| **Coordinator** (you) | `inherit` | Campaign plan, batching, reviewing diffs & visual waivers, git rebases/PRs, go/no-go gates | Heavy C implementation or running long test batteries directly |
| **Optimizer** (`optimizer`) | `inherit` (strong reasoning model) | Profiling `.elf`/IR, implementing 1 optimization per commit in the worktree, quick targeted compile checks | Full `verify_opt.py` / `verify_hw.py` test sweeps |
| **QA Engineer** (`qa-engineer`) | `flash` (fresh single-use subagent) | Running `verify_opt.py save/compare`, `verify_hw.py`, `tests/run_tests.sh`, inspecting diff PNGs, reporting compact pass/fail & byte/CPU delta tables | Editing firmware source code |

Prefer **fresh single-use `flash` subagents** over reusing stale long-lived workers for each QA/build batch so context stays clean and deterministic.

**Cadence per batch:**
1. **QA Engineer** captures stock baseline (Step 2).
2. **Optimizer** implements the batch (1 commit per optimization) and posts commit hashes + summary on the board.
3. **QA Engineer** runs `verify_opt.py compare` (and `verify_hw.py` once virtual checks are green) and reports exact metrics.
4. **Coordinator** reviews results, approves or requests a fix/revert from **Optimizer**, then advances to the next batch.
