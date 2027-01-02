#!/bin/bash
# SPDX-License-Identifier: MPL-2.0
# heavy.sh CMD...: runs a heavy job in one of the campaign's slots: first come, first served in its queue, one job in a slot, at low priority.
# Ends with the job's exit code. The queues:
#   builds   Gradle, Xcode, a firmware's build: all that isn't one of these
#   suites   tests/run_tests.sh, tests/card/run.sh, tests/mirror/run.py: each starts its simulators on every core at once
#   express  QUEUE=express heavy.sh CMD...: a build that the FM-1 waits for
#   fm1      the FM-1 itself: fm1.sh
# slots/QUEUE lists the slots a queue may use ("1 2"), and is read at each look: a change reaches the jobs that wait already
set -u                                               # (names in small letters: what the caller exports reaches the job as it is)
campaign=$(cd "${CAMPAIGN_DIR:-$(dirname "$0")/..}" 2> /dev/null && pwd)
[ -n "$campaign" ] && [ -d "$campaign/slots" ] || { echo "heavy.sh: no campaign in ${CAMPAIGN_DIR:-$(dirname "$0")/..}: tools/campaign/init.sh makes one" >&2; exit 2; }
[ $# -gt 0 ] || { echo "usage: heavy.sh CMD..." >&2; exit 2; }
q=${QUEUE:-}
[ -n "$q" ] || case "$*" in
  *run_tests.sh*|*card/run.sh*|*mirror/run.py*) q=suites ;;
  *) q=builds ;;
esac
[ -f "$campaign/slots/$q" ] || { echo "heavy.sh: no queue $q in $campaign/slots" >&2; exit 2; }
# (a job that has a slot needs no second one: with one slot it would wait for itself. The FM-1 is another thing than a slot)
case "${CAMPAIGN_SLOT:-}/$q" in /*) ;; fm1/*) exec "$@" ;; */fm1) ;; *) exec "$@" ;; esac

mkdir -p "$campaign/queue/$q"
n=$(lockf -k "$campaign/queue/last.lock" /bin/bash -c 'n=$(($(cat "$1" 2> /dev/null || echo 0) + 1)); echo $n | tee "$1"' n "$campaign/queue/last")
ticket=$campaign/queue/$q/$(printf '%07d-%d' "$n" $$)  # (its place in the queue: by number, and whose it is)
echo "${CAMPAIGN_LABEL:-$*}" > "$ticket"
trap 'rm -f "$ticket"' EXIT
trap 'exit 130' INT TERM HUP
low="nice -n 10"; [ "$q" = fm1 ] && low=             # (MIDI has its time)
while :; do
  first=1
  for w in "$campaign/queue/$q"/*; do
    [ "$w" = "$ticket" ] && break
    kill -0 "${w##*-}" 2> /dev/null && { first=0; break; }
    rm -f "$w"                                       # (killed while it waited)
  done
  if [ $first = 1 ]; then
    for s in $(cat "$campaign/slots/$q"); do
      lockf -k -s -t 0 "$campaign/run/$s.lock" /bin/bash -c '
        ticket=$1 run=$2 low=$4; export CAMPAIGN_SLOT=$3; shift 4; unset QUEUE
        echo "$$ $(date +%s) ${CAMPAIGN_LABEL:-$*}" > "$run"; unset CAMPAIGN_LABEL; rm -f "$ticket"
        $low "$@"; r=$?
        rm -f "$run"; exit $r' job "$ticket" "$campaign/run/$s" "$s" "$low" "$@"; r=$?
      [ -e "$ticket" ] || exit $r                    # (it had its turn)
      [ $r = 75 ] || { echo "heavy.sh: slot $s can't be locked (lockf: $r)" >&2; exit $r; }
    done
  fi
  sleep "${POLL:-1}"
done
