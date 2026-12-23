---
trigger: always_on
---

# Fork Workflow Rules: Subagent Delegation & Unattended FM-1 QA

## 1. Always Coordinate & Delegate Execution to Fresh `flash` Subagents

- The main agent strictly **plans, diagnoses, reviews, and coordinates**.
- Delegate all builds, test suites, `verify_opt.py` / `verify_hw.py` runs, flashing/restoring, Android APK builds, routine edits, and git/PR mechanics to **fresh single-use `flash` subagents** (`define_subagent` + `invoke_subagent` with `Model="flash"`) rather than executing long command loops in the main thread or reusing stale long-lived workers.
- Reserve stronger models strictly for complex design, root-cause diagnosis, or C/IR optimization authoring.

## 2. Zero-`SEL` Unattended FM-1 Backup & Restore

- **Never ask the user to press physical `SEL` on the FM-1** to confirm USB backup restores during QA, optimization, or flashing loops.
- Always use `build/hw_qa/loom-restorer.fwsc` (built from this fork with `-DFM1B_AUTO_RESTORE=1`, auto-built/cached by `tools/perf/verify_hw.py`) exclusively for loading factory packs and restoring user backups over USB without human intervention.
- Keep tested stock, candidate, and release firmwares **100% unmodified** (never set `FM1B_AUTO_RESTORE` in release builds or upstream PRs).
- Never pass `--no-auto-restorer` unless the user explicitly asks for manual `SEL` confirmation.
