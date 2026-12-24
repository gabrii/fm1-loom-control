---
trigger: always_on
---

# Fork Workflow Rules: Subagent Delegation & Unattended FM-1 QA

## 1. Always Coordinate & Delegate Execution to Fresh `flash` Subagents

- The main agent strictly **plans, diagnoses, reviews, signs off, and owns PR authoring**.
- Delegate execution work — implementation, builds, test suites, `verify_opt.py` / `verify_hw.py` runs, screenshot/size generation, flashing/restoring, Android APK builds, routine edits, and local git commits — to **fresh single-use `flash` subagents** (`define_subagent` + `invoke_subagent` with `Model="flash"`) rather than executing long command loops in the main thread or reusing stale long-lived workers.
- **Mandatory Main-Agent Review & Sign-Off:** Before anything is pushed or published, the main/stronger agent MUST personally inspect and sign off on every subagent's exact `git diff`, verification outputs, memory deltas, and screenshots.
- **Main-Agent PR Ownership:** All PR authoring and opening — writing PR titles/bodies, deciding framing and claims, and opening or editing PRs (especially upstream PRs) — MUST be performed by the main/stronger agent itself, never delegated to a cheaper `flash` subagent.
- Reserve stronger models strictly for complex design, root-cause diagnosis, C/IR optimization authoring, final review/sign-off, and PR authoring/publishing.

## 2. Zero-`SEL` Unattended FM-1 Backup & Restore

- **Never ask the user to press physical `SEL` on the FM-1** to confirm USB backup restores during QA, optimization, or flashing loops.
- Always use `build/hw_qa/loom-restorer.fwsc` (built from this fork with `-DFM1B_AUTO_RESTORE=1`, auto-built/cached by `tools/perf/verify_hw.py`) exclusively for loading factory packs and restoring user backups over USB without human intervention.
- Keep tested stock, candidate, and release firmwares **100% unmodified** (never set `FM1B_AUTO_RESTORE` in release builds or upstream PRs).
- Never pass `--no-auto-restorer` unless the user explicitly asks for manual `SEL` confirmation.

## 3. Session-Scoped Backup & Single-Flash Tier Escalation

- Run `tools/perf/verify_hw.py backup-user` **once** at campaign start (it refuses to overwrite an existing backup unless `--force` is passed so real user projects can never be clobbered mid-campaign); pass `--no-backup` on all intermediate runs; run `tools/perf/verify_hw.py restore-user` **once** at campaign end (zero `SEL`, restores user memory only unless `--reflash PKG` is passed).
- Default to `--tier deep` for pre-PR and release sign-off.
- When changes are risky or uncertain, escalate **on the same flash** before switching firmware:
  `flash stock -> --tier quick -> --no-flash --resume --tier deep`, then `flash candidate -> --tier quick -> --no-flash --resume --tier deep`, then offline `compare`.
- Never ping-pong `stock quick -> cand quick -> stock deep -> cand deep`.
