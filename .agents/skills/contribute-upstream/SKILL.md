---
name: contribute-upstream
description: >-
  Prepare and open clean, idiomatic upstream Pull Requests to charlesvestal/fm1-loom
  or its base/ submodule (charlesvestal/fm1-base via gabrii/fm1-base) from a clean
  worktree off upstream/main, with paired single-image before/after screenshots and
  exact Standard/SD Card memory deltas. Use when the user asks to contribute a
  feature, UX suggestion, bug fix, or optimization upstream.
---

# Contribute Upstream to `charlesvestal/fm1-loom` (and `fm1-base`)

Use this skill whenever opening a feature, UX suggestion, bug fix, or optimization PR against `charlesvestal/fm1-loom:main` or `charlesvestal/fm1-base:main`.

> **Execution, Review & PR Ownership:**
> - **Cheaper subagents** *(Antigravity: `flash`; Claude Code: **Haiku** for builds, test sweeps, screenshot/size collection, and flashing; **Sonnet** for routine code edits)* execute mechanical implementation, verification, and asset generation in fresh single-use workers.
> - **Mandatory Main-Agent Review & Sign-Off:** The main/stronger model *(Antigravity main model; Claude Code **Opus**)* MUST personally inspect and sign off on every subagent's exact `git diff`, test outputs, memory deltas, and before/after screenshots before anything is pushed or published.
> - **Main-Agent PR Ownership:** All PR authoring, framing, opening, and editing MUST be performed by the main/stronger model itself — never delegated to a cheaper subagent.
>
> For real-FM-1 QA, use `tools/perf/verify_hw.py` (`backup-user` once at start, `restore-user` once at end via zero-`SEL` `build/hw_qa/loom-restorer.fwsc`, `--tier deep` or same-flash `quick -> deep`). Never enable `FM1B_AUTO_RESTORE` in release builds or upstream PRs.

## Core Principles

1. **Always branch from `upstream/main` in a clean worktree** — never from `loom-control` and never include fork files (`app/controller.*`, `tools/perf/`, `tools/make_before_after.py`, `tools/pr_size_delta.py`, `clients/`, `.agents/`, `.claude/`, or fork `.gitmodules` changes pointing `base` to `gabrii/fm1-base`).
2. **Keep code simple, small, and idiomatic — never overengineer:**
   - Read surrounding code in `app/pages.c`, `app/ui.c`, `app/seq/seq.c`, and `app/project.c` first and mirror Charles Vestal's exact style (compact static tables, minimal helper layers, concise inline comments, no unnecessary abstractions).
   - Avoid project format bumps (`PROJ_FORMAT`) whenever existing reserved bytes or backward-compatible enum values work cleanly.
   - Check memory impact carefully (`.text`, `.bss`, `.spare`, `.cache_ram`, stack depth).
3. **Title, tone & PR body structure:**
   - **Suggestions (`Suggestion: <concise summary>`):** Frame humbly as a concrete suggestion / possible implementation. Explicitly note that maintainers are welcome to adjust the UX, wording, layout, or reimplement another way (or close/defer if it doesn't fit their vision).
   - **Bug fixes (`Bugfix: <concise summary>`):** State the root cause, reproduction steps, and how it was discovered (e.g. if a visible LED or test exposed it).
   - **Always open as Draft (`--draft`)** until the user reviews the diff and uploads screenshots:
     - First line of body for visual PRs: `> **[not checked by human yet, pending uploading before/after images]**`
     - First line of body for non-visual PRs: `> **[not checked by human yet, pending human review]**`
   - **Keep the PR body crisp and scannable** (easy to decide on at a glance):
     1. Draft disclaimer preface.
     2. **What / Why** (2–3 concise sentences).
     3. **Changes** (3–5 short bullets referencing only key files/functions).
     4. **Before / After** (placeholder for manual upload of the single-image paired collages).
     5. **Memory impact** (exact table from `tools/pr_size_delta.py` — Standard & SD Card Flash bytes + `%`, Free SRAM, `.cache_ram` app free).
     6. **Verification** (compact list of tests/builds run).
   - **GitHub formatting gotcha:** Never write bare `#1`, `#2`, etc. to refer to commits in PR titles or descriptions — GitHub auto-links `#N` to unrelated upstream issues.
   - **Updating an existing upstream PR:** Force-push (`--force-with-lease`) and edit the PR description via `gh pr edit --body` if needed — do **not** post status comments unless the user asks to reply to a reviewer.

## Step-by-Step Workflow

### 1. Create a Clean Worktree on Latest `upstream/main`

```sh
cd /Users/gab/side/fm1-loom-controller
git fetch upstream --tags
git worktree add -b <topic-branch> /Users/gab/side/fm1-<topic> upstream/main
cd /Users/gab/side/fm1-<topic>
git submodule update --init --recursive --reference /Users/gab/side/fm1-loom-controller/base
```

*(If you also need a baseline worktree for before/after screenshots and size deltas, create a clean detached worktree at `upstream/main`, e.g. `git worktree add --detach /tmp/fm1-main upstream/main && (cd /tmp/fm1-main && git submodule update --init --recursive --reference /Users/gab/side/fm1-loom-controller/base)`.)*

### 2. Implement Minimal Changes + Docs + Tests

- Keep the diff tightly focused on the single feature or fix.
- Update `docs/MANUAL.md` (matching its crisp, direct prose style) if user-facing behavior changed.
- Add targeted unit tests (`tests/host/*_test.c`) and/or a host scenario (`tests/scenarios/<name>.xy`) exercising the feature, edge cases, and project save/reboot persistence.
- Never commit unintended edits to `app/web/install/firmware.json` or `app/web/install/card/firmware.json` after `--release` builds.

### 3. Capture Single-Image Paired Before/After Collages (`tools/make_before_after.py`)

For every visual or UI/UX PR, produce **one paired Before/After PNG per scenario** (left: `BEFORE (main)`, right: `AFTER (<short label>)`, dark `#121216` canvas, Barlow Semi Condensed headers, optional subtitle):

```sh
export PATH="/Users/gab/.pyenv/versions/3.11.5/bin:$PATH"
COLLAGE=/Users/gab/side/fm1-loom-controller/tools/make_before_after.py

# 1. Build loom_host on BOTH upstream/main (/tmp/fm1-main) and <topic-branch> (/Users/gab/side/fm1-<topic>)
(cd /tmp/fm1-main && sh build.sh --host)
(cd /Users/gab/side/fm1-<topic> && sh build.sh --host)

# 2. Run the same shot-emitting .xy scenario on both builds
mkdir -p /tmp/shots_before /tmp/shots_after /tmp/shots_pr
/tmp/fm1-main/app/build/host/loom_host /tmp/pr_shots.xy /tmp/shots_before
/Users/gab/side/fm1-<topic>/app/build/host/loom_host /tmp/pr_shots.xy /tmp/shots_after

# 3. Combine each matching pair into ONE crisp side-by-side PNG:
python3 "$COLLAGE" \
  /tmp/shots_before/01_screen.png /tmp/shots_after/01_screen.png /tmp/shots_pr/01_screen.png \
  --after-label "<short description>" \
  --subtitle "<scenario context shown under headers>"

# Or multi-row vertical progression (e.g. showing every option state N=2 / N=4):
python3 "$COLLAGE" --rows \
  /tmp/shots_before/r1.png:/tmp/shots_after/r1.png \
  /tmp/shots_before/r2.png:/tmp/shots_after/r2.png \
  --out /tmp/shots_pr/progression.png \
  --after-label "<short description>" \
  --subtitle "<progression context>"

# Or batch-pair every matching *.png across two directories:
python3 "$COLLAGE" --before-dir /tmp/shots_before --after-dir /tmp/shots_after --out-dir /tmp/shots_pr \
  --after-label "<short description>"
```

- **Visually inspect every generated PNG** (Normal & Large Type) to verify crisp rendering, legible headers, and zero text clipping/overlap before sharing clickable `file://` paths with the user for upload.

### 4. Measure Exact Standard & SD Card Memory Impact (`tools/pr_size_delta.py`)

Use `tools/pr_size_delta.py` to build both Standard and SD Card release images + run UPKR `boot_pack_test.sh` on `upstream/main` vs `<topic-branch>` (automatically restoring `firmware.json`) and emit the ready-to-paste Markdown table:

```sh
export PATH="/Users/gab/.pyenv/versions/3.11.5/bin:$PATH"
export AC79_SDK=/Users/gab/side/fm1-loom-controller/base/.toolchain/ac79-sdk
export UPKR="$HOME/.cargo/bin/upkr"

python3 /Users/gab/side/fm1-loom-controller/tools/pr_size_delta.py \
  --base /tmp/fm1-main \
  --cand /Users/gab/side/fm1-<topic> \
  --ver 0.43 \
  --base-label "main ($(git -C /tmp/fm1-main rev-parse --short HEAD))"
```

*(If you already captured the 4 release build logs, pass `--parse --base-std ... --base-card ... --cand-std ... --cand-card ...` to format the exact same table without rebuilding.)*

### 5. Run Full Upstream Verification Suite

```sh
cd /Users/gab/side/fm1-<topic>
sh tests/host/seq_test.sh
sh tests/host/chords_test.sh
sh tests/host/chordline.sh
./build.sh --host
mkdir -p /tmp/scen_check
./app/build/host/loom_host tests/scenarios/<name>.xy /tmp/scen_check
sh tests/run_tests.sh
# (Note: drumline_test.sh's macOS instruction threshold can vary on Apple Silicon;
#  all audio, scenario, and layout_sweep checks must pass.)
```

### 6. Push to Fork & Open Upstream Draft PR

```sh
cd /Users/gab/side/fm1-<topic>
git status --short        # ensure only intended files are staged (no firmware.json!)
git push -u origin <topic-branch>

gh pr create \
  --draft \
  -R charlesvestal/fm1-loom \
  --head gabrii:<topic-branch> \
  --base main \
  --title "Suggestion: <concise summary>" \
  --body "$(cat <<'EOF'
> **[not checked by human yet, pending uploading before/after images]**

<2-3 sentence motivation framed humbly as a suggestion — happy for you to adjust the UX, reimplement another way, or defer/close if it doesn't fit>

## Changes
- <concise bullet 1>
- <concise bullet 2>

## Before / After
*(Paired before/after screenshots generated locally — pending manual upload before marking Ready for Review.)*

<paste exact Markdown table from tools/pr_size_delta.py>

## Verification
- <unit tests / scenarios / layout_sweep / Standard & SD Card release builds + UPKR>
EOF
)"
```

*(Once the PR is merged or closed, remove temporary worktrees with `git worktree remove /Users/gab/side/fm1-<topic>` and `git worktree remove /tmp/fm1-main`.)*

### 7. Optional: Dogfooding an Open Upstream PR on Our Fork (`loom-control`)

When the user wants to test an open upstream PR on real hardware alongside LOOM-8 Control:
1. Branch off `origin/loom-control` in `/Users/gab/side/fm1-loom-controller` (`feat/merge-upstream-pr<N>`).
2. Merge the upstream PR branch cleanly and remove any overlapping fork-only implementation of the same feature so our fork tracks the exact upstream proposal.
3. Run fork host + LCP + Android + Standard/SD release checks, open & merge the fork PR targeting `loom-control`, and flash the FM-1.

## Contributing to `charlesvestal/fm1-base` (Submodule PRs)

When a change lives inside `base/` (e.g. `base/tools/build.py`, compiler flags, platform/BLE drivers):

1. Sync `gabrii/fm1-base:main` and branch from `upstream/main` inside a clean `fm1-loom` worktree so you can validate both `fm1-base` unit tests and full LOOM-8 Standard/SD Card builds together:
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
2. Verify at both layers: `sh base/tests/run_tests.sh`, LOOM-8 `sh tests/run_tests.sh`, `tools/pr_size_delta.py` (Standard & SD Card + UPKR), and `verify_opt.py` / `verify_hw.py` for optimization PRs.
3. Push to `gabrii/fm1-base` and open a Draft PR against `charlesvestal/fm1-base:main`:
   ```sh
   git -C base push -u fork <topic-branch>
   gh pr create --draft -R charlesvestal/fm1-base --head gabrii:<topic-branch> --base main \
     --title "Suggestion: <concise summary>" --body "<short summary + memory impact + verification>"
   ```
4. **Never bump `base` to a fork commit in an upstream `charlesvestal/fm1-loom` PR** — wait for the `fm1-base` PR to merge upstream first (or carry it temporarily on `gabrii/fm1-base:loom-control` via a fork PR).
5. *(Note: `base/bsp/` is a second-level submodule pointing to `hugelton/felucca-bsp`; changes under `base/bsp/` belong to `felucca-bsp`.)*
