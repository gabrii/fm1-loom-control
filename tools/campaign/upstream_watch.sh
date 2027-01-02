#!/bin/bash
# SPDX-License-Identifier: MPL-2.0
# upstream_watch.sh OWNER/REPO#NUMBER...: waits, in the background, until one of these pull requests is merged or closed, or gets a comment, a
# review or a check that fails; then says which and ends. Asks GitHub every 10 minutes (EVERY). Needs gh, signed in
set -u
[ $# -gt 0 ] || { echo "usage: upstream_watch.sh OWNER/REPO#NUMBER..." >&2; exit 2; }
look() {
  gh pr view "${1##*#}" -R "${1%#*}" --json state,comments,reviews,statusCheckRollup --jq '"\(.state), \(.comments | length) comments, " +
    "\(.reviews | length) reviews, \([.statusCheckRollup[]? | .conclusion // .state | select(. == "FAILURE" or . == "ERROR" or . == "TIMED_OUT")] | length) checks failed"' \
    2> /dev/null
}
D=$(mktemp -d) || exit 2; trap 'rm -rf "$D"' EXIT
for p in "$@"; do
  f=$D/${p//[\/#]/_}
  until look "$p" > "$f" && [ -s "$f" ]; do echo "$p: no answer from GitHub, asked again" >&2; sleep "${RETRY:-30}"; done
  echo "$p: $(cat "$f")"
done
while sleep "${EVERY:-600}"; do
  for p in "$@"; do
    f=$D/${p//[\/#]/_}; n=$(look "$p")
    [ -n "$n" ] && [ "$n" != "$(cat "$f")" ] && { echo "CHANGED $p: $(cat "$f") -> $n"; exit 0; }
  done
done
