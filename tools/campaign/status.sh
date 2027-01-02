#!/bin/bash
# SPDX-License-Identifier: MPL-2.0
# status.sh [--cpu]: the campaign at a look: the FM-1, each slot, who waits, and when each agent last did something. --cpu: also how idle the
# Mac is (takes 3 s): from 30% on there is room for one more suite (slots/suites), below it there isn't
set -u
C=$(cd "${CAMPAIGN_DIR:-$(dirname "$0")/..}" && pwd); now=$(date +%s)
mins() { echo $(( (now - $1) / 60 )); }
# (run/SLOT: the process, the start and the command of the job that is in it)
job() { read -r pid t what 2> /dev/null < "$C/run/$1" && kill -0 "$pid" 2> /dev/null && echo "$(mins "$t") min: $what"; }
short() { sed "s#$C#CAMPAIGN#g" | cut -c1-170; }
echo "$(date '+%T') load $(sysctl -n vm.loadavg)"
[ "${1:-}" = --cpu ] && top -l 2 -s 3 -n 0 | awk '/CPU usage/ { l = $0 } END { print l }'
if j=$(job fm1); then echo "FM-1 BUSY $j" | short
else
  echo "FM-1 FREE for $(mins "$(stat -f %m "$C/fm1.log")") min; last: $(tail -1 "$C/fm1.log")" | short
  next=$(grep -m1 '^- \[ \]' "$C/fm1_queue.md") && echo "     next in fm1_queue.md: ${next#- \[ \] }" | short
fi
for s in $(cat "$C"/slots/* | tr ' ' '\n' | grep -v '^fm1$' | sort -un); do
  j=$(job "$s") && echo "slot $s $j" | short || echo "slot $s FREE"
done
for q in fm1 express builds suites; do
  for w in "$C/queue/$q"/*; do
    kill -0 "${w##*-}" 2> /dev/null && echo "waits for $q $(mins "$(stat -f %m "$w")") min: $(head -1 "$w")" | short
  done
done
while read -r name file || [ -n "$name" ]; do
  t=$(stat -L -f %m "$file" 2> /dev/null) && echo "$name: last step $(mins "$t") min ago" || echo "$name: no file $file"
done < "$C/agents"
exit 0
