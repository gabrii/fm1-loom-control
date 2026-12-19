---
name: contribute-upstream
description: >-
  Prepare and open clean, idiomatic upstream Pull Requests to charlesvestal/fm1-loom
  from a separate worktree off upstream/main. Use when the user asks to contribute a
  feature, bug fix, or improvement upstream.
---

# Contribute Upstream to `charlesvestal/fm1-loom`

Use this skill whenever opening a feature, UX tweak, bug fix, or optimization PR against `charlesvestal/fm1-loom:main`.

## Core Principles

1. **Always branch from `upstream/main` in a clean worktree** — never from `loom-control` and never include fork files (`app/controller.*`, `tools/perf/`, `clients/`, `.agents/`).
2. **Keep code simple, small, and idiomatic — never overengineer:**
   - Read surrounding code in `app/pages.c`, `app/ui.c`, `app/seq/seq.c`, and `app/project.c` first and mirror Charles Vestal's exact style (compact static tables, e.g. `CLOCK_POS`/`CLOCK_AT`, minimal helper layers, concise inline comments, no unnecessary abstractions).
   - Avoid project format bumps (`PROJ_FORMAT`) whenever existing reserved bytes or backward-compatible enum values work cleanly.
   - Check memory impact carefully (`.text`, `.bss`, `.spare`, `.cache_ram`, stack depth).
3. **Frame PRs humbly as suggestions:**
   - Present the PR as a concrete **suggestion / possible implementation**, not a demand to merge as-is.
   - Explicitly note that you're happy for the maintainer to adjust the UX, wording, knob order, or re-implement it another way (or defer/close it if it doesn't fit their vision).
   - Title format example: `Suggestion: add "count only" mode to REC > CLICK` (or crisp descriptive title for bug fixes / optimizations).
   - **GitHub formatting gotcha:** Never write bare `#1`, `#2`, etc. to refer to commits in PR titles or descriptions — GitHub auto-links `#N` to unrelated upstream issues.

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

### 3. Verify Thoroughly Before Opening the PR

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

# 5. Build BOTH Standard and SD Card release images to verify linking & budgets
cp firmware.json /tmp/fw_up.json.bak
./build.sh --card --release <ver> && UPKR="$UPKR" sh base/tests/boot_pack_test.sh "$PWD/app/build"
./build.sh --release <ver>        && UPKR="$UPKR" sh base/tests/boot_pack_test.sh "$PWD/app/build"
mv /tmp/fw_up.json.bak firmware.json
```

### 4. Push to Fork & Open Upstream PR

```sh
git status --short        # ensure only intended files are staged
git push -u origin <topic-branch>

gh pr create \
  -R charlesvestal/fm1-loom \
  --head gabrii:<topic-branch> \
  --base main \
  --title "Suggestion: <concise summary>" \
  --body "<motivation, brief summary of the suggested approach, invitation to rework UX/implementation as preferred, and verification summary>"
```

*(Clean up the temporary worktree later with `git worktree remove /Users/gab/side/fm1-<topic>` once merged or closed.)*
