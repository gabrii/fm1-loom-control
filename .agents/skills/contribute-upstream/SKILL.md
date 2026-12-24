---
name: contribute-upstream
description: >-
  Prepare and open clean, idiomatic upstream Pull Requests to charlesvestal/fm1-loom
  or its base/ submodule (charlesvestal/fm1-base via gabrii/fm1-base) from a clean
  worktree off upstream/main. Use when the user asks to contribute a feature, bug
  fix, or improvement upstream.
---

# Contribute Upstream to `charlesvestal/fm1-loom`

Use this skill whenever opening a feature, UX tweak, bug fix, or optimization PR against `charlesvestal/fm1-loom:main`.

> **Execution, Review & PR Ownership:**
> - **Subagents (`Model="flash"`):** Execute implementation, builds, test sweeps, screenshot/size generation, APK compiles, flashing, and local git commits using fresh single-use workers.
> - **Mandatory Main-Agent Review & Sign-Off:** The main/stronger agent MUST personally inspect and sign off on every subagent's exact `git diff`, verification outputs, memory deltas, and screenshots before anything is pushed or published.
> - **Main-Agent PR Ownership:** All PR authoring and opening (writing PR titles/bodies, deciding framing/claims, and opening/editing PRs — especially upstream PRs) MUST be performed by the main/stronger agent itself, never delegated to a cheaper `flash` subagent.
>
> Whenever restoring FM-1 backups or project packs over USB, use `build/hw_qa/loom-restorer.fwsc` (`FM1B_AUTO_RESTORE=1`) via `tools/perf/verify_hw.py` so restores run unattended with zero physical `SEL` presses (never enable `FM1B_AUTO_RESTORE` in release builds or upstream PRs). For real-FM-1 verification, run `verify_hw.py backup-user` once at campaign start and `restore-user` once at campaign end, and use `--tier deep` (or same-flash `--tier quick` -> `--no-flash --resume --tier deep`).

## Core Principles

1. **Always branch from `upstream/main` in a clean worktree** — never from `loom-control` and never include fork files (`app/controller.*`, `tools/perf/`, `clients/`, `.agents/`, or fork `.gitmodules` changes pointing `base` to `gabrii/fm1-base`).
2. **Keep code simple, small, and idiomatic — never overengineer:**
   - Read surrounding code in `app/pages.c`, `app/ui.c`, `app/seq/seq.c`, and `app/project.c` first and mirror Charles Vestal's exact style (compact static tables, e.g. `CLOCK_POS`/`CLOCK_AT`, minimal helper layers, concise inline comments, no unnecessary abstractions).
   - Avoid project format bumps (`PROJ_FORMAT`) whenever existing reserved bytes or backward-compatible enum values work cleanly.
   - Check memory impact carefully (`.text`, `.bss`, `.spare`, `.cache_ram`, stack depth).
3. **Frame PRs humbly as suggestions & keep the PR body effortless to process:**
   - Present the PR as a concrete **suggestion / possible implementation**, not a demand to merge as-is.
   - Explicitly note that you're happy for the maintainer to adjust the UX, wording, knob order, or re-implement it another way (or defer/close it if it doesn't fit their vision).
   - Keep the PR body **short, scannable, and easy to decide on** at a glance:
     1. One-sentence preface (for Draft PRs, see below).
     2. **What / Why** (2–3 crisp sentences).
     3. **Changes** (3–5 short bullets referencing only key functions/files).
     4. **Before / After screenshots** (placeholder section when awaiting manual upload, or embedded images).
     5. **Memory impact** (exact Flash & SRAM delta vs `upstream/main` on Standard and SD Card release builds).
     6. **Verification** (compact bullet list of tests run).
   - **Open as Draft when human review / screenshot upload is pending:**
     - Always pass `--draft` to `gh pr create` for visual/UX/feature suggestion PRs that haven't been reviewed by the user yet.
     - Preface the PR body (first line) with:
       `> **[not checked by human yet, pending uploading before/after images]**`
     - And include a clear `[Before / After screenshots pending upload]` placeholder section in the body so the user can drag-and-drop the generated PNGs and mark the PR ready for review.
   - Title format example: `Suggestion: add "count only" mode to REC > CLICK` (or crisp descriptive title for bug fixes / optimizations).
   - **GitHub formatting gotcha:** Never write bare `#1`, `#2`, etc. to refer to commits in PR titles or descriptions — GitHub auto-links `#N` to unrelated upstream issues.
   - **Rebasing existing upstream PRs:** When updating/simplifying an already-open upstream PR, force-push (`--force-with-lease`) and update the PR description via `gh pr edit --body` if needed — do **not** spam status comments unless the user asks to reply to a reviewer.

## Step-by-Step Workflow

### 1. Create a Clean Worktree on Latest `upstream/main`

```sh
cd /Users/gab/side/fm1-loom-controller
git fetch upstream --tags
git worktree add -b <topic-branch> /Users/gab/side/fm1-<topic> upstream/main
cd /Users/gab/side/fm1-<topic>
git submodule update --init --recursive --reference /Users/gab/side/fm1-loom-controller/base
```

### 2. Implement Minimal Changes + Docs + Tests

- Keep the diff tightly focused on the single feature or fix.
- Update `docs/MANUAL.md` (matching its crisp, direct prose style) if user-facing behavior changed.
- Add targeted unit tests (`tests/host/*_test.c`) and/or a host scenario (`tests/scenarios/<name>.xy`) exercising the feature, edge cases, and project save/reboot persistence.
- Do **not** commit unintended changes to `firmware.json` after running `./build.sh --release`.

### 3. Capture Before/After Screenshots & Measure Exact Memory Impact

For any visual or UI/UX PR:
1. Build `loom_host` on `upstream/main` (baseline) and on `<topic-branch>` (after), and run a focused `.xy` scenario using `shot <name>` on 2–3 screens where the change is immediately obvious (include both Normal and Large Type if relevant).
2. Save the **before** and **after** PNGs to the conversation artifact directory (or a clear folder), **visually inspect every PNG** to confirm crisp rendering with zero clipping/overlap, and share clickable `file://` paths with the user so they can upload them to the Draft PR.
3. Build Standard and SD Card release images on both `upstream/main` and `<topic-branch>` and record the exact **Flash (`image` bytes & %)** and **SRAM (`free` / `.bss` bytes)** delta in the PR body.

### 4. Verify Thoroughly Before Opening the PR

```sh
export PYTHON=/Users/gab/.pyenv/versions/3.11.5/bin/python
export AC79_SDK=/Users/gab/side/fm1-loom-controller/base/.toolchain/ac79-sdk
export UPKR="$HOME/.cargo/bin/upkr"

# 1. Relevant unit tests (e.g. seq_test.sh, synth_test.sh, fx_test.sh)
sh tests/host/seq_test.sh

# 2. Build host binary & run new + related scenarios (check GFX_AUDIT + screenshots!)
./build.sh --host
mkdir -p app/build/scenarios/<name>
./app/build/host/loom_host tests/scenarios/<name>.xy app/build/scenarios/<name>

# 3. Visually inspect any generated Normal & Large Type PNGs for text clipping or overlap!

# 4. Run full upstream test suite (note: drumline_test.sh's macOS instruction threshold is
#    known to vary on Apple Silicon; all audio/scenario/layout_sweep checks should pass)
sh tests/run_tests.sh

# 5. Build BOTH Standard and SD Card release images to verify linking & measure Flash/SRAM delta
cp firmware.json /tmp/fw_up.json.bak
./build.sh --card --release <ver> && UPKR="$UPKR" sh base/tests/boot_pack_test.sh "$PWD/app/build"
./build.sh --release <ver>        && UPKR="$UPKR" sh base/tests/boot_pack_test.sh "$PWD/app/build"
mv /tmp/fw_up.json.bak firmware.json
```

### 5. Push to Fork & Open Upstream Draft PR

```sh
git status --short        # ensure only intended files are staged
git push -u origin <topic-branch>

gh pr create \
  --draft \
  -R charlesvestal/fm1-loom \
  --head gabrii:<topic-branch> \
  --base main \
  --title "Suggestion: <concise summary>" \
  --body "$(cat <<'EOF'
> **[not checked by human yet, pending uploading before/after images]**

<2-3 sentence motivation framed humbly as a suggestion — happy to rework UX/implementation or drop if it doesn't fit>

## Changes
- <concise bullet 1>
- <concise bullet 2>

## Before / After
*(Before/after screenshots generated locally — pending manual upload before marking Ready for Review.)*

## Memory impact (vs `main` `<sha>`)
- **Standard (`loom.bin`):** `<±N B>` flash (`<±X.XX%>`), `<±N B>` SRAM
- **SD Card (`loom-card.bin`):** `<±N B>` flash (`<±X.XX%>`), `<±N B>` SRAM

## Verification
- <unit tests / scenarios / layout_sweep / Standard & SD Card release builds + UPKR>
EOF
)"
```

*(Clean up the temporary worktree later with `git worktree remove /Users/gab/side/fm1-<topic>` once merged or closed.)*

## Contributing to `charlesvestal/fm1-base` (Submodule PRs)

When a change lives inside `base/` (for example build-pipeline changes in `base/tools/build.py` such as cross-unit `-flto`, compiler flags, or platform/BLE drivers):

1. **Sync `gabrii/fm1-base:main` and branch from `upstream/main`** inside a clean `fm1-loom` worktree so you can validate both `fm1-base` unit tests and full `LOOM-8` Standard/SD Card builds together:
   ```sh
   gh repo sync gabrii/fm1-base -b main
   git fetch upstream --tags
   git worktree add -b test-base-<topic> /Users/gab/side/fm1-base-<topic> upstream/main
   cd /Users/gab/side/fm1-base-<topic>
   git submodule update --init --recursive --reference /Users/gab/side/fm1-loom-controller/base
   git -C base remote add fork git@github.com:gabrii/fm1-base.git 2>/dev/null || true
   git -C base fetch origin
   git -C base checkout -b <topic-branch> origin/main
   ```
2. **Verify at both layers:**
   - Run `fm1-base`'s own suite: `sh base/tests/run_tests.sh`.
   - Run LOOM-8's full build & test suite (`sh tests/run_tests.sh`, Standard & SD Card `--release`, UPKR `boot_pack_test.sh`, and `verify_opt.py` / `verify_hw.py` for optimization PRs) with `base/` checked out at `<topic-branch>`.
3. **Push to `gabrii/fm1-base` and open a Draft PR against `charlesvestal/fm1-base:main`:**
   ```sh
   git -C base push -u fork <topic-branch>
   gh pr create --draft -R charlesvestal/fm1-base --head gabrii:<topic-branch> --base main \
     --title "Suggestion: <concise summary>" --body "<short summary + memory impact + verification>"
   ```
4. **Never bump `base` to a fork commit in an upstream `charlesvestal/fm1-loom` PR** — wait for the `fm1-base` PR to merge upstream first (or, if carrying it temporarily on our own fork, merge it into `gabrii/fm1-base:loom-control` via a fork PR and point `gabrii/fm1-loom-control:loom-control`'s `base` gitlink there).
5. *(Note: `base/bsp/` is a second-level submodule pointing to `hugelton/felucca-bsp`; changes under `base/bsp/` belong to `felucca-bsp` rather than `fm1-base`.)*
