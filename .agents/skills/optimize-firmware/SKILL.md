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

> **Delegation & Zero-`SEL` Policy:**
> - **Main / stronger model** *(Antigravity main model; Claude Code **Opus**)* plans, diagnoses, authors complex C/IR optimizations, reviews & signs off on all diffs/waivers/metrics, and owns all PR authoring/opening.
> - **Cheaper subagents** *(Antigravity: `flash`; Claude Code: **Haiku** for builds, `verify_opt.py`, `verify_hw.py`, `release-qa`, and unattended backup/restore; **Sonnet** for routine code edits)* execute mechanical verification and build runs in fresh single-use workers.
> - **Never ask the user to press physical `SEL` on the FM-1** — always use `verify_hw.py`'s cached `build/hw_qa/spool-restorer.fwsc` (`FM1B_AUTO_RESTORE=1`) so factory pack loads and user backup restores run unattended while tested stock, candidate, and release firmwares stay 100% unmodified. Never pass `--no-auto-restorer` unless explicitly requested.
> - **Never let a test be heard** (campaigns run overnight): `verify_hw.py` keeps MASTER at 0 from the moment it connects, after every flash too, and leaves it there; anything else that drives the FM-1 starts with `master 0`. `restore-user` (or `verify_hw.py unmute`) gives the knob back at the end; `verify_hw.py silence` after a test stopped half way.

## Start Here

- **What to try next:** "Next time: pick one" in `docs/superpowers/2026-12-26-flash-size-handoff.md`. The same file has where the flash goes, everything tried with its numbers, and the traps. Read it before a campaign and update it at the end: what was tried, what it gave, what failed.
- **Tools:** `tools/perf/README.md`; `size_lab/` (compiler settings, inlining, texts, fonts) and `cpu_lab/` (where the sound's time goes) have their own.

## Environment Defaults

Set these when running builds or verification tools on macOS:

```sh
export PATH="/Users/gab/.pyenv/versions/3.11.5/bin:$PATH"
export PYTHON=/Users/gab/.pyenv/versions/3.11.5/bin/python
export AC79_SDK=/Users/gab/side/fm1-loom-controller/base/.toolchain/ac79-sdk
export UPKR="$HOME/.cargo/bin/upkr"
# Python env with mido + python-rtmidi + numpy + Pillow for real-FM-1 USB tests:
export HW_PY=/Users/gab/g22/base/.venv/bin/python
```

> **Architecture rule:** The verification harness (`tools/perf/verify_opt.py` and `tools/perf/verify_hw.py`) lives on the `loom-control` branch, while upstreamable optimizations live in a **clean git worktree** branched directly off `upstream/main`. Always drive the harness against that clean worktree with `--repo <worktree>` so upstream PRs never carry fork files.
>
> **When an optimization lives in `base/` (`fm1-base`):** Create the clean `fm1-opt-<topic>` worktree off `upstream/main`, then check out a topic branch inside `base/` off `charlesvestal/fm1-base:main` (`git -C base checkout -b opt-<topic> origin/main`). Run the exact same `verify_opt.py` / `verify_hw.py` baseline-and-compare loop against `/Users/gab/side/fm1-opt-<topic>` (plus `sh base/tests/run_tests.sh`), push the `base/` branch to `gabrii/fm1-base`, and open the upstream PR against `charlesvestal/fm1-base:main` (see `contribute-upstream`). *(What is in `base/bsp/` is `hugelton/felucca-bsp`, which upstream uses as it is: neither charlesvestal nor gabrii has a fork of it. Don't make one; do the work in `fm1-base` around it, as `base/device/ram_once.h` does, unless the user says otherwise.)*

## Making It Faster Without Making It Bigger

What the user wants from CPU work (31 December 2026), with what that campaign found:

- **Agree on a flash budget first** (then: 10 KB for the whole set, better 5) and give each area its share. The first, unlimited round gave 18 points for 27 KB; most of its bytes gave little.
- **Every change earns its bytes.** Set the points it gained on the FM-1 against its bytes, function by function (the PC profile before and after, `llvm-nm -S` of both images). Under about 0.2 points a KB (400 cycles a block for each 100 B), it gets smaller or goes. In that campaign six functions for cane's models cost 2.2 KB for 0.3 points; the voice path gave 9 points for 4.4 KB.
- **Prefer rebuilding the logic to copying it.** Look for less work in about `main`'s bytes, or fewer. Both cores share a 32 KB instruction cache and a miss costs about 600 cycles, so smaller code that stays together is often the faster code. What worked:
  - a case as data, not as a copy of the code (a plain saw is the shaped saw with a shape of 0: the same bits);
  - find the events first (edges, wraps, the end of a stage), then run plain loops between them, with one finder for all cases;
  - the usual path in one tight loop, all the rare ones together in one general function built for size (`COLD`);
  - work out once a call, or once a change, what was worked out for every sample;
  - what runs together lies together: few calls and jumps out of the busy path.
  - Tartan: a function for each wave cost 3,658 B; rebuilt this way it costs 272 B and keeps three quarters of the gain (cycles counted on this Mac, not yet on the FM-1). Lush came out 402 B smaller than `main` and 1.6 points faster.
- **The registers decide the shape of a loop.** There are 16. If the states of both sides fit, do both in one turn; if not, a side at a time, or a pass for each job. Values that spill to the stack cost more than a second pass over the samples (the phaser, the chorus, the rumble and the master's stages each got 7 to 20 % faster this way, by count).
- **A read or a write beside a float sum is free.** Read the next sample while the last one is written. For an array changed in place the compiler sees this only when a `noinline` function gets the same pointer twice, once to read and once to write.
- **Mostly under a threshold** (a knee, a ceiling)? Find the largest of 16 samples first, by its bits: about 3 cycles a sample, and the run passes by.
- **Check that a glide can arrive.** A one-pole glide to 0.5 or more stops some 1.3e-5 short, so a test for "at its target" keeps it on the slow path for good. Ask whether another step would change it (`glide_rests`).
- **Unrolled loops and a function for each case come last,** only where a measurement on the FM-1 shows that they pay.
- **Code moved to RAM makes the image smaller** (it is stored packed, at about 0.7 of its size), but SRAM is the scarcest of all: only for what waits most for the flash.
- **Small is fast.** The first round (27.4 KB more than `main`) took 18.0 points off the three stress songs on the FM-1; the same ideas rebuilt to 4.8 KB took 20.2. The second pass, which makes each part small, is not a price to pay: it is where the last points come from.
- **Merge early and measure the whole.** It shows where two areas changed the same lines, and what each part is worth beside the others.
- **SRAM buys both.** A hot function moved to RAM gets faster and takes 30 % less flash. Spend free SRAM there first, down to what `main` leaves free, and only then on keeping rare branches in RAM code to save flash.
- **What looks free may be someone's limit.** More RAM code pushed the SD Card build 576 B into the stack that the sampler m-app is started on, and it would never have started again. No test noticed; a reviewer with the images did. After a change of the memory's layout, look for every address written as a number (`grep 0x01C0`), and give such a limit a check in the build.
- **A name on the RAM list (`tools/ram_far.py`) can no longer be inlined.** `PL`, a few instructions, was put there in a batch of 14 names: the voices then called it 650 times a block, 37 before, which ate up what the rest of the batch gave (about 0.6 points by count). After every change to the list, count the calls to its small functions in the disassembly, before and after.
- **Don't shrink unrelated code to pay for speed.** Note such ideas in a list for a flash campaign (`docs/superpowers/2026-12-31-flash-ideas.md`), and ask the workers for theirs.
- **What is fast but too dear goes on a list for the user to choose from,** with its gain, its bytes and who gains. Don't drop it silently.
- **Before you call code unused, look at which songs play it.** "hall" in the demo songs is the PSX hall; it was nearly taken out as unmeasured.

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

# 2. Stock: quick gate -> resume to deep (--pkg again: the packs are loaded with the restorer's firmware, and --pkg puts stock back):
"$HW_PY" tools/perf/verify_hw.py save /tmp/hw_base.json \
  --repo /Users/gab/side/fm1-opt-<topic> \
  --pkg /Users/gab/side/fm1-opt-<topic>/app/build/loom-usb.fwsc \
  --packs /tmp/hw_packs --tier quick --no-backup
"$HW_PY" tools/perf/verify_hw.py save /tmp/hw_base.json \
  --repo /Users/gab/side/fm1-opt-<topic> \
  --pkg /Users/gab/side/fm1-opt-<topic>/app/build/loom-usb.fwsc \
  --resume --packs /tmp/hw_packs --tier deep --no-backup
```

*(Unattended zero-`SEL` session backup/restore: run `backup-user` **once** at campaign start and `restore-user` **once** at campaign end, passing `--no-backup` on all intermediate runs. `verify_hw.py` automatically builds and caches `build/hw_qa/spool-restorer.fwsc` with `-DFM1B_AUTO_RESTORE=1` from this fork so factory pack loads and user backup restores run unattended while tested stock, candidate, and release firmwares stay 100% unmodified. Never ping-pong `stock quick -> cand quick -> stock deep -> cand deep`.)*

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
# A. Cycle-accurate 24 MHz DEV A/B comparison (candidate: quick -> resume deep -> offline compare):
(cd /Users/gab/side/fm1-opt-<topic> && ./build.sh --dev)
"$HW_PY" tools/perf/verify_hw.py save /tmp/hw_cand.json \
  --repo /Users/gab/side/fm1-opt-<topic> \
  --pkg /Users/gab/side/fm1-opt-<topic>/app/build/loom-usb.fwsc \
  --packs /tmp/hw_packs --tier quick --no-backup
"$HW_PY" tools/perf/verify_hw.py save /tmp/hw_cand.json \
  --repo /Users/gab/side/fm1-opt-<topic> \
  --pkg /Users/gab/side/fm1-opt-<topic>/app/build/loom-usb.fwsc \
  --resume --packs /tmp/hw_packs --tier deep --no-backup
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
- Generate the exact Standard & SD Card Flash/SRAM/`.cache_ram` savings table (bytes and `%` — plus `%` of remaining free memory when discussing gains with the user) using `tools/pr_size_delta.py`.
- Open as Draft via the `contribute-upstream` skill (authored personally by the main/stronger model; zero bare `#N` commit references).

## Rules Learned the Hard Way (campaign of December 2026)

**Keep the Mac and the FM-1 alive**
- **Every trial compile needs a memory cap and a time limit** (4 GB, 120 s). Some LLVM settings never end: two `clang` processes grew to 127 GB each and froze the Mac. Use `run()` in `tools/perf/size_lab/vary.py`, which watches the process's real footprint (`RLIMIT_AS` and RSS do not work on macOS), at most 7 jobs at once. Log each setting before compiling it, outside `/tmp`; one that was stopped counts as failed, no retry. `vectorize-slp=false` hung twice.
- **Never instrument start-up code.** A profiling build that did hung the FM-1 at power-on, and only a person beside it can bring it back (hold PLAY at power-on, MIDI mode). When unattended, measure what matters first and run what could hang last.
- **Work that must survive a restart goes in a branch or a checkout**, not in `/tmp`.

**Measure the right thing**
- **Size and CPU are one gate.** Changes that only aimed at size, four compiler settings among them, made dense songs up to 1 point slower, and this was seen only after they were in the pull request. Anything that touches the sound's code or its settings goes to the FM-1 (`cpu_lab/dense3.sh`, 3 minutes a build) before it is called a saving. Instruction counts and the simulator do not show it.
- **Compare equal work.** The firmware lightens the sound under load, so a faster build may play more and read higher. Look at `guard`, `cap`, `lite` and the recording's level; `cpu_lab/patch_guards.py` turns the guards off in copies of both trees.
- **Noise:** up to 1 point of CPU between builds with the same sound code, and some 30 B when any text changes. With the guards off (`patch_guards.py`) a repeat of the same build stays within 0.05 points, and a placebo (the same code, moved about by small gaps) gives up to 0.15 in the mean of the three dense songs, 0.33 in one. So a mean under 0.2 is luck. Use idle time on the FM-1 for repeats and placebos.
- **The same sound on this Mac is not proof for the FM-1.** Loops made with the CPU's own `rep` passed every test here and played wrong on the FM-1, 1.4 dB louder; their "gain" was work left undone. Whatever changes instructions, the compiler's settings, the order of the code or FM-1-only code (copex, assembly) needs recordings compared sample by sample: `SPOOL_REC_EXACT=1` (without it `sox` adds dither), against two recordings of `main`, as tracks with random or free-running parts differ between any two runs. Try a new instruction in a small self-test that runs only when asked over USB, never at start-up.
- **`rep` on the FM-1** (`cpu_lab/patch_rep.py`: 86,400 cases right by 1 January 2027, with division, bytes, half words, minimum and maximum, and read-change-write of memory in the body): it saves 6 cycles a turn against a branch, whatever the body. Its register count has 5 bits: right from 0 to 31; from 32 on it makes (n mod 32) + 1 turns and leaves the rest in the register. So `top: rep rN { BODY }` with `if (rN != 0) goto top` after it is right for any count, and costs no more bytes than the branch it replaces.
- **The CPU's multiply-add gives the bits of a multiply and an add** (`cpu_lab/patch_mac.py`, 31 December 2026: 0 of 6,307,840 cases differ, on both cores, where rounding once would change 1,556,920). So a sum may move between a unit whose compiler writes `r0 += r1 * r2 (f)` and one that does not.
- **A replay of three songs is not a test.** A shortcut in the voices replayed all three the same and was wrong for a mod envelope on the pitch; only random settings over the whole synth found it (39 of 16,000 runs). For each condition of a shortcut, plant its error and see it caught.
- **So play at random, old against new** (`tools/perf/fuzz_voices/fuzz_voices.sh`, a minute; the sequencer's `tests/host/seq_same.sh`): after every shortcut, and after every merge.
- **A merge without a conflict can still be wrong.** When the CPU work of December 2026 met `loom-control`, git marked four places; two more were wrong without a mark: a cache kept its keys where the fork's chord keeps its notes, and a shortcut skipped the code whose calls the fork counts. Read what the other branch added against what the shortcut takes for granted, then compare the merged tree with the fork before it, at random.
- **The songs must play what you change.** The three stress songs play one cane model, one tartan wave, few drum models, no sampler and no PSX reverb. If a change touches something that no song plays, write a song that does and add it to the set. It need not sound nice; it has to cover ground and repeat from run to run. The aim is the full set: every engine, model, unusual preset, drum kit and effect.
- **Show what it means to a player: the overload songs** (`--only overload`, the guards on). `overload` is a dense song that `main` 0.47 cannot play: it goes down to 8 voices and loses audio, and without its guards it cannot keep time at all. A build that plays it with 16 voices and no `drops` has freed something people hear. `overload_steps` adds a layer at a time: its report says when the first voice goes. Counters: `guard` (cut to 8 voices), `cap`, `steals` (release tails ended early), `drops` (lost audio), `lite` (plainer 303s and grains). Say so when `lite` still comes on.
- **Measure ordinary songs too** (`--only songs,extra`), and the engines one by one (`--only sweep`), not only the dense ones. `--tier deep` is the last check before anything is called ready.
- **`sox` must be in `PATH`** (`/opt/homebrew/bin`), or the load reads 7 points lower.
- **What survives a reset must not move** (`.noinit`: the crash record, the boot guard). `compare_trees.sh` checks it.
- **Build and run both Standard and SD Card.** Each has code that the other lacks.
- **Make sure that a planted test change is really in the image**: the compiler drops code that it can prove never runs, and the size then says nothing.

**Techniques that paid, to try first on new code**
- **Look for the waiting, not the instructions.** On `main` the first core waits for code in 10 to 13 points of a block (three stress songs, December 2026). Some 1.5 to 2 of them look like code missing from the flash's cache (32 KB for both cores), mostly in functions that run once a block; the rest is there in loops and in RAM code too. `cpu_lab/patch_stalls.py` measures it, `cpu_lab/waitshow.py` shows where the 1.5 to 2 are. Running from RAM what every voice does in every block gave most of the 3 points that songs got faster; code that never came up in a profile gave its RAM back.
- **Spend one saving on another:** the SRAM freed by the size work paid for the speed.
- **Search instead of guessing** which functions to keep apart (`size_lab/attr_search.py`): 1 to 2.5 KB after every larger change. Results do not add up, so search again at the end.
- **Fewer passes over the same samples**, with the same operations in the same order, stay the same to the bit.
- **Tables and packed data over code and pointers:** texts, fonts, presets, SFZ words. Hot scalars first in a large struct make their addresses shorter.

**Work as a campaign**
- **Write the scope and the stop rule down first** (what must stay the same, the target, what is out of bounds). Agents left alone drift out of scope.
- **Each measured version is a branch of its own**, with its numbers in the handoff: the next agent, or another model, goes on from there. Switching between two models (Claude Opus and Gemini) by phases found things that one alone had not.
- **An independent review for every version that is to stay.** It found what no test saw: a compiler setting had moved `.noinit`.

## Known Dead Ends & Compiler Pitfalls (Do Not Re-Try)

Every item below was empirically tested on LOOM-8 / `pi32v2-llvm` and either regressed real FM-1 silicon performance, grew the binary, crashed the linker, or turned out to be a no-op:

- **Whole-function `-Oz` on `voice_chunk` / `char_ramp`:** Looked free on host (`-6.8 KB` flash), but regressed real-FM-1 `chunk` CPU by **`+2.1–3.7%`** due to XIP flash cache stalls. Never put hot per-sample/per-chunk DSP at `-Oz` without real-silicon A/B profiling.
- **Full LTO (`--lto=full`, `reruns=2` or `reruns=1`) & Non-DSP Full LTO (`nondsp_full_r1`):**
  - `full_r2` saved `-4,440 B` Std / `-6,160 B` SD flash beyond UPKR `ble_rf_prog`, **but** regressed real-FM-1 CPU on `--tier deep` across 7/8 songs (`+0.39%` mean, `stress +1.86%`, worst-block `+3.3%`/`+3.6%`) and 12/13 engines (`+0.38%` mean), consistently slowing `master` (`4.6% → 5.0%`), `prep` (`+0.3–0.4%`), and `seq` (`4.4% → 4.6%`), and dropping `main` stack by `-392 B`.
  - `full_r1` differed from `full_r2` by only `4–28 B`.
  - `nondsp_full_r1` (leaving hot `-O2` `dsp/*.c` native `.o` outside LTO) still regressed `stress +0.46%` and `stress_new +0.36%`, confirming aggressive Full LTO cross-unit inlining/layout is the culprit.
  - **If revisiting LTO:** start with **`ThinLTO` (`lto = "thin"`, `outliner-reruns=1`)** — it beat stock on `--tier quick` (`-0.43%` mean CPU, `-3,276 B` Std / `-4,536 B` SD flash, `+336 B` / `+560 B` free SRAM). Tracked in `gabrii/SPOOL-8#6`.
- **`pi32v2-llvm < 23.1.8-4` with LTO:** `23.1.6-2` hit a watchdog reset in `app_frame` on real FM-1 silicon under LTO. Always match upstream's pinned `pi32v2-llvm >= 23.1.8-4`.
- **Disproved compiler / linker / UPKR flags (`pi32v2-llvm` 22-variant sweep):**
  - `-fomit-frame-pointer`: no-op on `pi32v2-llvm` (closed as `#11`).
  - `--mllvm=-outliner-benefit-threshold=0`: crashes `ld.lld` (`SmallVectorBase::set_size`).
  - `--pi32v2-shared-text=false`: `+764 B` larger.
  - `--global-merge-on-const=true`: `+568 B` larger.
  - `--lto-O1` / `--lto-O3` / `--lto-CGO3`: `+3,108 B` / `+3,244 B` / `+508 B` larger than `--lto-O2 --lto-CGO2`.
  - `upkr -p 1` / `-p 4`: `+125` to `+313 B` larger than default `upkr -9 -p 2`.
  - LTO without `-funified-lto` fails `ld.lld`'s bitcode compatibility check; non-`volatile` XIP→RAM function pointers (`c2_run` / `c2_wait`) under LTO devirtualize into out-of-range `R_PI32V2_LONG_JUMP_23M2` relocations.
- **`tools/size_fns.py` `COLD` propagation:** Never add a wrapper that exclusively calls a hot DSP loop to `COLD` (`cold_helpers()` propagates `COLD` downward).
- **An order of the functions made for the flash's cache** (31 December 2026): a model of the cache promised -1.2, -3.9 and -0.3 points in the three stress songs; the FM-1 gave +0.15, -0.33 and +0.38, and +0.29 on average (up to +0.49) over nine other songs. So where the same code lies is worth some 0.3 points either way, by luck: a change to layout or settings has to beat that in most songs. An earlier one had given -0.67, -0.85 and -0.28 (promised: -5.4, -3.6, -0.8), before the functions that waited longest went to RAM. The model took only the sound's code to use the cache, all of its reads to be waited for at 600 cycles, and the line used longest ago to be thrown out; none of the three was measured. Measure those first, if anyone tries again. An order also fits one build only, and is stale after the next change. What the profile shows: the waiting that is too much is 1 to 2 points on the first core, spread over dozens of functions that run once a block and wait 50 to 90 % of their time (a tight loop in flash waits about 9 %, code in RAM 21 to 22 %, for other reasons). `cpu_lab/waitshow.py` lists them by what they lose for their bytes: the first of them are for the RAM list.

## Swarm / Multi-Agent Coordination

**Large campaigns: workers side by side.** Ten workers, one for each area (voice path, engines, drums, effects, sequencer, RAM placement, code order, ...), each on its own branch in a worktree of its own, never two on the same files. The coordinator alone uses the FM-1, reads every diff, merges and measures.
- **No time limits and no deadlines for an idea or a worker.** Deep changes take long, and a limit makes a worker drop just those. Say what is wanted and what it may cost, and leave the way to it free.
- **Look in on every worker about every 25 minutes** instead: its last commits, uncommitted files, last messages and calls. Turn it round or stop it if it repeats itself, drifts from its aim or polishes what gains nothing.
- **Give workers the FM-1's numbers as soon as you have them,** by function. They cut and rebuild far better from those than from their own estimates.
- **Pass on what works:** when one worker finds a good way, show it to the others with its commit.
- A worker commits each step that keeps the sound, so that stopping it loses nothing.

**Smaller batches: three roles in turn.**

Split the work cleanly into **3 sequential roles** sharing the clean worktree (never let two workers edit files concurrently):

| Role | Model | Owns | Does NOT Do |
| --- | --- | --- | --- |
| **Coordinator** (you) | Stronger / main model *(Antigravity `inherit`; Claude Code **Opus**)* | Campaign plan, batching, reviewing diffs & visual waivers, git rebases/PRs, go/no-go gates | Running long mechanical test batteries directly |
| **Optimizer** (`optimizer`) | Stronger model for complex DSP/IR *(or **Sonnet** in Claude Code for routine C edits)* | Profiling `.elf`/IR, implementing 1 optimization per commit in the worktree, quick targeted compile checks | Full `verify_opt.py` / `verify_hw.py` test sweeps |
| **QA Engineer** (`qa-engineer`) | Cheaper QA model *(Antigravity `flash`; Claude Code **Haiku** — fresh single-use worker)* | Running `verify_opt.py save/compare`, `verify_hw.py`, `tests/run_tests.sh`, inspecting diff PNGs, reporting compact pass/fail & byte/CPU delta tables | Editing firmware source code or authoring PRs |

Prefer **fresh single-use cheaper subagents** over reusing stale long-lived workers for each QA/build batch so context stays clean and deterministic.

**Cadence per batch:**
1. **QA Engineer** captures stock baseline (Step 2).
2. **Optimizer** implements the batch (1 commit per optimization) and reports commit hashes + summary.
3. **QA Engineer** runs `verify_opt.py compare` (and `verify_hw.py` once virtual checks are green) and reports exact metrics.
4. **Coordinator** reviews results, approves or requests a fix/revert from **Optimizer**, then advances to the next batch.
