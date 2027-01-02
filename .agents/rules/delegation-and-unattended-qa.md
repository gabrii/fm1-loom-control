---
trigger: always_on
---

# Fork & Upstream Workflow Rules: Delegation, PR Discipline & Unattended FM-1 QA

## 1. Tiered Subagent Delegation & Main-Agent Ownership

Split work by complexity using **fresh single-use cheaper subagents** rather than running long mechanical command loops in the main thread or reusing stale long-lived workers. What the user says for a task or a campaign (which model the agents run on, what may be merged) goes before these defaults. Several agents at once, sharing the FM-1 and the Mac: the skill `run-campaign`.

- **Cheaper models** *(in **Antigravity**, use `flash`; in **Claude Code**, use **Haiku** for simple QA, builds, test sweeps, screenshot/size collection, flashing, and verification, and **Sonnet** for routine code edits and localized test authoring)*:
  - Run builds (`--host`, `--card`, `--release`, Gradle), test suites, `verify_opt.py` / `verify_hw.py`, screenshot collages (`tools/make_before_after.py`), size deltas (`tools/pr_size_delta.py`), APK installs, FM-1 flashing/restoring, routine edits, and local git commits.
- **Main / stronger model** *(main model in Antigravity; **Opus** in Claude Code)*:
  - Owns architecture, planning, root-cause diagnosis, **complex cross-stack state-machine / protocol work** (or C/IR optimization authoring) when warranted or requested directly by the user.
  - **Mandatory Main-Agent Review & Sign-Off:** Before anything is pushed or published, the main/stronger agent MUST personally inspect and sign off on every subagent's exact `git diff`, test outputs, memory deltas, and generated before/after screenshots.
  - **Main-Agent PR Ownership:** All PR authoring, framing, opening, and editing (titles, bodies, claims, and upstream interactions) MUST be performed by the main/stronger agent itself — never delegated to a cheaper subagent.

## 2. Fork vs. Upstream PR Discipline

- **Own fork (`gabrii/SPOOL-8` & `gabrii/fm1-base`):**
  - Never push directly to `loom-control` — always open a PR targeting `loom-control` (even when self-merging right away, so every batch of changes keeps clean PR context/history).
  - Never commit accidental `app/web/install/firmware.json` or `app/web/install/card/firmware.json` rewrites produced by `./build.sh --release` unless explicitly publishing a release.
  - Keep personal fork-only UX tweaks documented in `README.md` (`Firmware UX Enhancements (Non-LCP)`), and keep firmware LCP, Android app, Visual Guide, tests, and `README.md` in sync.
- **Upstream (`charlesvestal/fm1-loom` & `charlesvestal/fm1-base`):**
  - Always branch from `upstream/main` in a clean dedicated worktree — never include fork files (`app/controller.*`, `tools/perf/`, `tools/make_before_after.py`, `tools/pr_size_delta.py`, `tools/campaign/`, `clients/`, `.agents/`, `.claude/`, `FM1B_AUTO_RESTORE`).
  - **Preview first:** open it as a draft on our own fork, against its `main`, and wait for the user's approval of that one. Only then open it upstream, and close the preview (its branch stays). The steps: skill `contribute-upstream`.
  - **Never mix bug fixes with new features**, and send few: one PR per repository for a batch of corrections, one for each feature.
  - **Links:** a PR that exists already is linked, not announced ("will follow"). No number, URL or `@name` of somebody else's PR, also not in a preview: GitHub shows the mention there at once. Describe it in words until the user wants the link.
  - Open new PRs as **Draft** (`--draft`) prefixed with `> **[not checked by human yet, pending uploading before/after images]**` (or `pending human review` for non-visual fixes) until the user reviews and uploads images.
  - Frame feature/UX PRs humbly as `Suggestion:` (explicitly open to alternative UX/implementation or deferral); frame fixes cleanly as `Bugfix:`.
  - Always include exact **Standard + SD Card Flash/SRAM/cache_ram size deltas** (`tools/pr_size_delta.py`), paired single-image **Before / After** PNGs for UI changes (`tools/make_before_after.py`), only as many as the body needs, zero bare `#N` commit references (which auto-link unrelated GitHub issues), and no status-comment spam when force-updating an existing PR.

## 3. Zero-`SEL` Unattended FM-1 Backup, Restore & Flash-Wear Minimization

- **Never ask the user to press physical `SEL` on the FM-1** to confirm USB backup restores during QA, optimization, or flashing loops.
- Always use `build/hw_qa/spool-restorer.fwsc` (built from this fork with `-DFM1B_AUTO_RESTORE=1`, auto-built/cached by `tools/perf/verify_hw.py`) exclusively for loading factory packs and restoring user backups over USB without human intervention.
- Keep tested stock, candidate, and release firmwares **100% unmodified** (never enable `FM1B_AUTO_RESTORE` in release builds or upstream PRs), and never pass `--no-auto-restorer` unless explicitly asked.
- **Session-scoped backup:** Run `tools/perf/verify_hw.py backup-user` **once** at campaign start (refuses to overwrite an existing backup unless `--force` is passed so real user projects can never be clobbered); pass `--no-backup` on all intermediate runs; run `tools/perf/verify_hw.py restore-user` **once** at campaign end.
- **Tier escalation, one firmware after the other:** Default to `--tier deep` for pre-PR and release sign-off. When changes are risky or uncertain, escalate before switching firmware:
  `save --pkg stock --tier quick`, then the same with `--resume --tier deep`; then both for the candidate; then offline `compare`. Pass `--pkg` both times, **never `--no-flash` for a tier that loads packs**: they are restored with the restorer's firmware, and only with `--pkg` is the tested one put back after it. Without it the run measures the restorer. Never ping-pong `stock quick -> cand quick -> stock deep -> cand deep`.
- **Never an uncapped compiler sweep:** each trial compile gets a memory cap and a time limit (`run()` in `tools/perf/size_lab/vary.py`: 4 GB, 120 s), at most 7 at once, and 4 while other agents work. Two without them took 127 GB each and froze the Mac.
- **Always silent:** no test may be heard, day or night. MASTER is set to 0 before anything can play (a song, a key, a preset's audition), again after every flash or restart (a restart gives it back to its knob), and it stays at 0 when a run ends or is stopped. `tools/perf/verify_hw.py` does this by itself as it connects; recordings over USB audio are not changed by MASTER. Any other script, or `base/tools/fm1_remote.py` by hand, starts with `master 0`, never uses `release-all` or `master pot` while something may still sound, and never runs `tools/demos/device_load.py` or `tools/measure_load.sh` unattended without it. After stopping a test half way: `verify_hw.py silence`. Only `verify_hw.py unmute` or `restore-user` gives the knob back, at the campaign's end.
- Use `base/tools/fm1_install.py --info` to inspect USB connection & running firmware identity (not `fm1_remote.py --info`), and `base/tools/fm1_remote.py crashes` to verify zero saved crashes after flashing.

## 4. Anything the User Must Type or Press: Open It for Them

- A command that waits for the user (the APK's keystore password, a login, a `sudo`) is started with `mcp__terminal__run_in_terminal` and its tab is **opened at once** with `mcp__ccd_view__show_pane` (`pane: "terminal"`, its `tab_id`). `run_in_terminal` alone leaves the panel closed: the user sees nothing and waits.
- Then one line: what to type, and the tab's link. Do it before the turn's other work, never at its end, and never only print the command.
