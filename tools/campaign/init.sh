#!/bin/bash
# SPDX-License-Identifier: MPL-2.0
# init.sh [DIR]: makes the folder of a campaign (.agents/skills/run-campaign) and puts a copy of these scripts into its bin/, so that every
# agent calls the same ones, also in a worktree of a branch that doesn't have them. DIR: else CAMPAIGN_DIR, else build/campaign in the main
# checkout, which git ignores and all worktrees share. Run again, it only renews the scripts: queues, lists and logs stay.
# Needs: macOS (lockf, top), python3; gh for upstream_watch.sh, the app's own tools for app_tests.sh
set -eu
here=$(cd "$(dirname "$0")" && pwd)
command -v lockf > /dev/null || { echo "init.sh: needs lockf, which macOS has" >&2; exit 2; }
command -v python3 > /dev/null || { echo "init.sh: needs python3" >&2; exit 2; }
C=${1:-${CAMPAIGN_DIR:-}}
[ -n "$C" ] || C=$(dirname "$(cd "$here" && git rev-parse --path-format=absolute --git-common-dir)")/build/campaign
mkdir -p "$C"; C=$(cd "$C" && pwd)
mkdir -p "$C"/{bin,slots,queue,run,briefs,reports,logs}
for f in "$here"/*.sh "$here"/*.py; do
  [ "${f##*/}" = init.sh ] && continue
  # (a running script keeps the file it began with: bash reads on in it while it runs)
  cp "$f" "$C/bin/.new" && chmod +x "$C/bin/.new" && mv "$C/bin/.new" "$C/bin/${f##*/}"
done
new() { [ -e "$C/$1" ] || cat > "$C/$1"; }
new slots/builds <<< "1 2"
new slots/suites <<< "3"
new slots/express <<< "4 1 2"
new slots/fm1 <<< "fm1"
new agents < /dev/null
new fm1.log < /dev/null
new fm1_queue.md <<< "# What the FM-1 does next, in this order: - [ ] WHO: what it shows, how long"
rules=$here/../../.agents/skills/run-campaign/references/agent-rules.md
[ ! -f "$rules" ] || new briefs/RULES.md < <(sed "s#CAMPAIGN_DIR#$C#g" "$rules")
echo "$C"
