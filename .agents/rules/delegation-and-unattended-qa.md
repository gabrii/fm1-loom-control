---
trigger: always_on
---

# Fork & Upstream Workflow Rules: Delegation, PR Discipline & Unattended FM-1 QA

## 1. Tiered Subagent Delegation & Main-Agent Ownership

Split work by complexity using **fresh single-use cheaper subagents** rather than running long mechanical command loops in the main thread or reusing stale long-lived workers:

- **Cheaper models** *(in **Antigravity**, use `flash`; in **Claude Code**, use **Haiku** for simple QA, builds, test sweeps, screenshot/size collection, flashing, and verification, and **Sonnet** for routine code edits and localized test authoring)*:
  - Run builds (`--host`, `--card`, `--release`, Gradle), test suites, `verify_opt.py` / `verify_hw.py`, screenshot collages (`tools/make_before_after.py`), size deltas (`tools/pr_size_delta.py`), APK installs, FM-1 flashing/restoring, routine edits, and local git commits.
- **Main / stronger model** *(main model in Antigravity; **Opus** in Claude Code)*:
  - Owns architecture, planning, root-cause diagnosis, **complex cross-stack state-machine / protocol work** (or C/IR optimization authoring) when warranted or requested directly by the user.
  - **Mandatory Main-Agent Review & Sign-Off:** Before anything is pushed or published, the main/stronger agent MUST personally inspect and sign off on every subagent's exact `git diff`, test outputs, memory deltas, and generated before/after screenshots.
  - **Main-Agent PR Ownership:** All PR authoring, framing, opening, and editing (titles, bodies, claims, and upstream interactions) MUST be performed by the main/stronger agent itself — never delegated to a cheaper subagent.

## 2. Fork vs. Upstream PR Discipline

- **Own fork (`gabrii/fm1-loom-control` & `gabrii/fm1-base`):**
  - Never push directly to `loom-control` — always open a PR targeting `loom-control` (even when self-merging right away, so every batch of changes keeps clean PR context/history).
  - Never commit accidental `app/web/install/firmware.json` or `app/web/install/card/firmware.json` rewrites produced by `./build.sh --release` unless explicitly publishing a release.
  - Keep personal fork-only UX tweaks documented in `README.md` (`Firmware UX Enhancements (Non-LCP)`), and keep firmware LCP, Android app, Visual Guide, tests, and `README.md` in sync.
- **Upstream (`charlesvestal/fm1-loom` & `charlesvestal/fm1-base`):**
  - Always branch from `upstream/main` in a clean dedicated worktree — never include fork files (`app/controller.*`, `tools/perf/`, `tools/make_before_after.py`, `tools/pr_size_delta.py`, `clients/`, `.agents/`, `.claude/`, `FM1B_AUTO_RESTORE`).
  - Open new PRs as **Draft** (`--draft`) prefixed with `> **[not checked by human yet, pending uploading before/after images]**` (or `pending human review` for non-visual fixes) until the user reviews and uploads images.
  - Frame feature/UX PRs humbly as `Suggestion:` (explicitly open to alternative UX/implementation or deferral); frame fixes cleanly as `Bugfix:`.
  - Always include exact **Standard + SD Card Flash/SRAM/cache_ram size deltas** (`tools/pr_size_delta.py`), paired single-image **Before / After** PNGs for UI changes (`tools/make_before_after.py`), zero bare `#N` commit references (which auto-link unrelated GitHub issues), and no status-comment spam when force-updating an existing PR.

## 3. Zero-`SEL` Unattended FM-1 Backup, Restore & Flash-Wear Minimization

- **Never ask the user to press physical `SEL` on the FM-1** to confirm USB backup restores during QA, optimization, or flashing loops.
- Always use `build/hw_qa/loom-restorer.fwsc` (built from this fork with `-DFM1B_AUTO_RESTORE=1`, auto-built/cached by `tools/perf/verify_hw.py`) exclusively for loading factory packs and restoring user backups over USB without human intervention.
- Keep tested stock, candidate, and release firmwares **100% unmodified** (never enable `FM1B_AUTO_RESTORE` in release builds or upstream PRs), and never pass `--no-auto-restorer` unless explicitly asked.
- **Session-scoped backup:** Run `tools/perf/verify_hw.py backup-user` **once** at campaign start (refuses to overwrite an existing backup unless `--force` is passed so real user projects can never be clobbered); pass `--no-backup` on all intermediate runs; run `tools/perf/verify_hw.py restore-user` **once** at campaign end.
- **Single-flash tier escalation:** Default to `--tier deep` for pre-PR and release sign-off. When changes are risky or uncertain, escalate **on the same flash** before switching firmware:
  `flash stock -> --tier quick -> --no-flash --resume --tier deep`, then `flash candidate -> --tier quick -> --no-flash --resume --tier deep`, then offline `compare`. Never ping-pong `stock quick -> cand quick -> stock deep -> cand deep`.
- Use `base/tools/fm1_install.py --info` to inspect USB connection & running firmware identity (not `fm1_remote.py --info`), and `base/tools/fm1_remote.py crashes` to verify zero saved crashes after flashing.
