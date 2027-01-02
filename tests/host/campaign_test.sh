#!/bin/bash
# SPDX-License-Identifier: MPL-2.0
# tools/campaign: the queue's order, a slot opened while a job waits, a waiting job that was killed, exit codes, the FM-1's turns and log, the
# alarm. With a campaign folder of its own; no build and no FM-1. Each step waits for what it needs, not for a time.
set -u
cd "$(dirname "$0")/../.."
command -v lockf > /dev/null || { echo "  skip campaign (no lockf: macOS has it)"; exit 0; }
T=$(mktemp -d); export POLL=0.1
unset CAMPAIGN_DIR CAMPAIGN_SLOT CAMPAIGN_LABEL QUEUE
trap 'kill $(cat "$T"/pid.* 2> /dev/null) 2> /dev/null; rm -rf "$T"' EXIT
C=$(tools/campaign/init.sh "$T/a campaign") || exit 1
B=$C/bin; FAIL=0
ok() { if [ "$1" = "$2" ]; then echo "  ok   $3"; else echo "FAIL $3: $1, not $2"; FAIL=1; fi; }
until_() { for _ in $(seq 300); do eval "$1" && return 0; sleep 0.1; done; echo "FAIL waited 30 s for: $1"; exit 1; }
waiting() { ls "$C/queue/$1" 2> /dev/null | wc -l | tr -d ' '; }
in_slot() { [ -e "$C/run/$1" ] && grep -q "$2" "$C/run/$1"; }
# job NAME [CODE]: says that it began, ends when the file go.NAME is there
cat > "$T/job" <<'J'
#!/bin/bash
echo "+$1" >> "$T/out"; until [ -e "$T/go.$1" ]; do sleep 0.1; done; echo "-$1" >> "$T/out"; exit ${2:-0}
J
chmod +x "$T/job"; export T
start() { "$B/heavy.sh" "$T/job" "$@" & echo $! > "$T/pid.$1"; }
out() { tr '\n' ' ' < "$T/out" | sed 's/ $//'; }

# one slot: one after the other, in the order they came
echo 1 > "$C/slots/builds"
start a; a=$!; until_ 'in_slot 1 "job a"'
start b 3; b=$!; until_ '[ $(waiting builds) = 1 ]'
start c 75; c=$!; until_ '[ $(waiting builds) = 2 ]'
touch "$T/go.b" "$T/go.c" "$T/go.a"
wait $a; ra=$?; wait $b; rb=$?; wait $c; rc=$?
ok "$(out)" "+a -a +b -b +c -c" "one slot: one at a time, in order"
ok "$ra $rb $rc" "0 3 75" "the job's own exit code"

# a slot opened later reaches the job that waits already; a full queue doesn't hold up another
: > "$T/out"; start d; until_ 'in_slot 1 "job d"'; start e; until_ '[ $(waiting builds) = 1 ]'
( QUEUE=express "$B/heavy.sh" true ); ok $? 0 "a build for the FM-1 has a slot of its own"
echo "1 2" > "$C/slots/builds"; until_ '[ "$(out)" = "+d +e" ]'
ok "$(cat "$C/run/2" | cut -d" " -f3- | sed "s#$T/##")" "job e" "a slot opened while a job waits"
touch "$T/go.d" "$T/go.e"; wait
echo 1 > "$C/slots/builds"

# a job killed while it waits blocks nobody; one that leaves a program behind gives its slot back
: > "$T/out"; start f; until_ 'in_slot 1 "job f"'; start g; g=$!; until_ '[ $(waiting builds) = 1 ]'; start h; until_ '[ $(waiting builds) = 2 ]'
kill -9 $g; wait $g 2> /dev/null; touch "$T/go.f" "$T/go.h"; wait
ok "$(out) $(waiting builds)" "+f -f +h -h 0" "a job killed while it waited"
"$B/heavy.sh" /bin/bash -c 'sleep 60 > /dev/null 2>&1 & echo $! > "$T/pid.daemon"'
"$B/heavy.sh" true & l=$!; until_ '! kill -0 $l 2> /dev/null'; ok "$(kill -0 "$(cat "$T/pid.daemon")" && echo there)" there "a program left behind keeps no slot"
# a job that calls heavy.sh itself doesn't wait for its own slot
"$B/heavy.sh" "$B/heavy.sh" true; ok $? 0 "a job inside a job"
ok "$("$B/heavy.sh" /bin/bash -c 'echo "$CAMPAIGN_SLOT" tests/run_tests.sh')" "3 tests/run_tests.sh" "a suite goes to the suites' slot"

# the FM-1 (here a folder that only one can make): one at a time, in order, with a log
cat > "$T/fm1" <<'J'
#!/bin/bash
mkdir "$T/port" || exit 9; until [ -e "$T/go.fm1" ]; do sleep 0.1; done; rmdir "$T/port"; exit $1
J
chmod +x "$T/fm1"
"$B/fm1.sh" one "$T/fm1" 0 & x=$!; until_ '[ -d "$T/port" ]'
"$B/fm1.sh" two "$T/fm1" 4 & y=$!; until_ '[ $(waiting fm1) = 1 ]'
ok "$("$B/status.sh" | grep -cE '^FM-1 BUSY [0-9]+ min: one: |^waits for fm1 [0-9]+ min: two: |^slot 1 FREE$')" 3 "status.sh: who is on the FM-1, who waits, what is free"
touch "$T/go.fm1"; wait $x; rx=$?; wait $y; ry=$?
ok "$rx $ry" "0 4" "the FM-1: one at a time"
ok "$(cut -d' ' -f3- "$C/fm1.log" | sed "s#$T/##" | tr '\n' ' ')" "begin one: fm1 0 end one: 0 begin two: fm1 4 end two: 4 " "its log"

# no CPU used: noticed, but not one that works, nor one that waits
/bin/bash -c 'while :; do :; done' & busy=$!; echo $busy > "$T/pid.busy"
/bin/bash -c 'sleep 60; true' & still=$!; echo $still > "$T/pid.still"
echo "$busy 1 works" > "$C/run/1"; echo "$still 1 hangs" > "$C/run/2"; echo "$$ hangs, it waits" > "$C/queue/builds/9999999-$$"
export STUCK_S=3; "$B/stuck.py" "$C"; sleep 3.2
ok "$("$B/stuck.py" "$C" | grep -oE '^slot [0-9]+: no CPU|by [a-z]+')" "$(printf 'slot 2: no CPU\nby hangs')" "a job that hangs, and only that"
# the alarm: for it, for a free slot with somebody waiting, for an idle FM-1, for a quiet agent
alarm() { EVERY=0.2 "$B/watch_all.sh" "$@" | head -1; }
ok "$(alarm 99 99 99 | cut -c1-20)" "ALARM: slot 2: no CP" "the alarm: a job that hangs"
rm "$C/run/2"; echo "1 2" > "$C/slots/builds"
ok "$(alarm 99 1 99)" "ALARM: slot 2 is free and builds waits" "the alarm: a free slot and a job that waits"
rm "$C"/queue/builds/* "$C/run/1"; kill $busy $still; wait $busy $still 2> /dev/null
echo "quiet $T/out" > "$C/agents"; echo "- [x] one: done" >> "$C/fm1_queue.md"
ok "$(alarm 1 99 2 | sed 's/for .*//')" "ALARM: quiet did nothing " "the alarm: a quiet agent, but no FM-1 that has nothing to do"
echo "- [ ] two: a run" >> "$C/fm1_queue.md"
ok "$(alarm 1 99 99 | sed 's/for .*//')" "ALARM: the FM-1 is idle " "the alarm: an idle FM-1 with a run to come"
# agents whose run is at the FM-1 aren't quiet
echo "$$ $(date +%s) quiet: a run" > "$C/run/fm1"
ok "$(alarm 1 99 1 2 | sed 's/ for .*//')" "ALARM: one command holds the FM-1" "the alarm: the FM-1 held for long, its agent isn't quiet"
rm "$C/run/fm1"

# a suite whose wrapper ends with 0 though a test failed; a renewed campaign keeps its slots
"$B/suite.sh" liar "$T" /bin/bash -c 'echo "  ok   a"; echo "  FAIL b"; echo "  skip c"' > "$T/suite"; r=$?
ok "$r $(head -1 "$T/suite" | cut -d: -f2)" "1  exit 0, 1 ok, 1 failed, 1 skipped" "a suite that ends with 0 and has failures"
tools/campaign/init.sh "$C" > /dev/null; ok "$(cat "$C/slots/builds")" "1 2" "init.sh again keeps the campaign"

# upstream_watch.sh, with a gh that reads files
mkdir "$T/gh"; cat > "$T/gh/gh" <<'J'
#!/bin/bash
n=$(cat "$T/gh/n" 2> /dev/null || echo 0); echo $((n + 1)) > "$T/gh/n"; [ "$n" -lt 2 ] && echo "OPEN, 0 comments" || echo "MERGED, 0 comments"
J
chmod +x "$T/gh/gh"
ok "$(PATH="$T/gh:$PATH" EVERY=0.1 "$B/upstream_watch.sh" o/r#7 | tail -1)" "CHANGED o/r#7: OPEN, 0 comments -> MERGED, 0 comments" "a pull request that changes"
[ $FAIL = 0 ] && echo "campaign: all ok"; exit $FAIL
