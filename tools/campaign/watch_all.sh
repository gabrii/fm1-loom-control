#!/bin/bash
# SPDX-License-Identifier: MPL-2.0
# watch_all.sh [FM1_IDLE_S] [JAM_S] [AGENT_QUIET_S] [FM1_HELD_S]: waits, in the background, until something stands still; then says what, with
# status.sh's picture, and ends, which wakes the agent that started it. It is started again each time. What it ends for:
#   the FM-1 idle for 4 minutes while fm1_queue.md has an open line, or one command on it for 45
#   a slot free for 45 s while its queue has somebody waiting
#   a job that uses no CPU (stuck.py)
#   an agent that did nothing for 15 minutes, unless its run waits for the FM-1 or is on it. agents has a line for each: NAME FILE, where
#   FILE grows with all it does (the transcript or output file that its tool names)
set -u
here=$(cd "$(dirname "$0")" && pwd); C=$(cd "${CAMPAIGN_DIR:-$here/..}" && pwd)
idle=${1:-240} jam=${2:-45} quiet=${3:-900} long=${4:-2700}
start=$(date +%s); since=$start; ok=$start
say() { echo "ALARM: $*"; "$here/status.sh"; exit 0; }
free() { ! { read -r pid t what 2> /dev/null < "$C/run/$1" && kill -0 "$pid" 2> /dev/null; }; }   # (else t, what: since when, its command)
waits() { for w in "$C/queue/$1"/*; do kill -0 "${w##*-}" 2> /dev/null && return 0; done; return 1; }
while sleep "${EVERY:-10}"; do
  now=$(date +%s)
  if free fm1; then
    last=$(stat -f %m "$C/fm1.log"); [ "$last" -gt "$since" ] && since=$last
    grep -q '^- \[ \]' "$C/fm1_queue.md" || since=$now
    [ $((now - since)) -ge "$idle" ] && say "the FM-1 is idle for $((now - since)) s"
  else
    since=$now
    [ $((now - t)) -ge "$long" ] && say "one command holds the FM-1 for $(((now - t) / 60)) min: $what"
  fi
  stuck=
  for f in "$C"/slots/*; do
    q=${f##*/}; [ "$q" != fm1 ] && waits "$q" || continue
    for s in $(cat "$f"); do free "$s" && stuck="slot $s is free and $q waits"; done
  done
  [ -z "$stuck" ] && ok=$now
  [ $((now - ok)) -ge "$jam" ] && say "$stuck"
  hang=$(python3 "$here/stuck.py" "$C"); [ -n "$hang" ] && say "$hang"
  while read -r name file || [ -n "$name" ]; do
    grep -qsE "(^|^[0-9]+ [0-9]+ )$name: " "$C"/queue/fm1/* "$C/run/fm1" && continue
    t=$(stat -L -f %m "$file" 2> /dev/null || echo "$now"); [ "$t" -lt "$start" ] && t=$start
    [ $((now - t)) -ge "$quiet" ] && say "$name did nothing for $((now - t)) s"
  done < "$C/agents"
done
