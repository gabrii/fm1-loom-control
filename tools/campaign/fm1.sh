#!/bin/bash
# SPDX-License-Identifier: MPL-2.0
# fm1.sh WHO CMD...: runs a command that talks to the FM-1, when it is its turn: one at a time, in the order they came. fm1.log has when each
# began and ended, and how. CMD is one script that stands on its own (.agents/skills/run-campaign/references/fm1.md)
set -u
here=$(cd "$(dirname "$0")" && pwd)
if [ "${1:-}" = --turn ]; then                       # (heavy.sh: now)
  log=$2 who=$3; shift 3
  echo "$(date '+%F %T') begin $who: $*" >> "$log"
  "$@"; r=$?
  echo "$(date '+%F %T') end $who: $r" >> "$log"
  exit $r
fi
[ $# -gt 1 ] || { echo "usage: fm1.sh WHO CMD..." >&2; exit 2; }
log=$(cd "${CAMPAIGN_DIR:-$here/..}" && pwd)/fm1.log
CAMPAIGN_LABEL="$1: ${*:2}" QUEUE=fm1 exec "$here/heavy.sh" "$here/fm1.sh" --turn "$log" "$@"
