#!/bin/bash
# SPDX-License-Identifier: MPL-2.0
# suite.sh NAME DIR CMD...: a test suite in DIR with a temporary folder of its own and its output in logs/NAME.log; then one line with the commit
# and what the log says, and each test that failed or was skipped. Fails if the suite does, and also if only its log does: a wrapper around a suite can end with 0
#   heavy.sh suite.sh transfer ../fm1-transfer sh tests/run_tests.sh
set -u
campaign=$(cd "${CAMPAIGN_DIR:-$(dirname "$0")/..}" && pwd)
[ $# -gt 2 ] || { echo "usage: suite.sh NAME DIR CMD..." >&2; exit 2; }
name=$1 log=$campaign/logs/$1.log; cd "$2" || exit 2; shift 2
export TMPDIR=$campaign/tmp/$name; mkdir -p "$TMPDIR"
commit=$(git log -1 --format=%h 2> /dev/null)$([ -z "$(git status --porcelain -uno 2> /dev/null)" ] || echo " with changes")
"$@" > "$log" 2>&1; r=$?
n() { grep -cE "$1" "$log"; }
fail='^ *(FAIL|not ok)( |$)' skip='^ *skip '
echo "$name on $commit: exit $r, $(n '^ *ok ') ok, $(n "$fail") failed, $(n "$skip") skipped: $log"
grep -E "$fail|$skip" "$log"
[ $r = 0 ] && [ "$(n "$fail")" != 0 ] && r=1
exit $r
