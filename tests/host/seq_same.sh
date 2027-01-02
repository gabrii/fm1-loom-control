#!/bin/sh
# SPDX-License-Identifier: MPL-2.0
# The sequencer plays as it did at an older commit (REF, upstream's main as last merged by default), event for event:
# tests/host/seq_same.c built against both, random projects and hands, a hash a seed compared. REF a commit of upstream's:
# what both have is compared (no chord pads, no track following in chord, a song up to the first step or chord with more
# than four notes), so after a merge with upstream/main nothing may differ (a song in some thousands does: the last key up
# of a track whose player was turned off lets its strum go at once). REF a commit of this fork's: the chord pads too.
#   sh tests/host/seq_same.sh [SEEDS] [REF]
set -eu
cd "$(dirname "$0")/../.."
CC="${CC:-cc}"
N="${1:-600}"
REF="${2:-ceddf7d4}"
D=build/host/seq_same
rm -rf "$D/ref"
mkdir -p "$D/ref/app/seq" "$D/ref/app/dsp"
for f in $(git ls-tree -r --name-only "$REF" app | grep -E '^app/([a-z]+|dsp/[a-z0-9]+)\.h$|^app/seq/'); do git show "$REF:$f" > "$D/ref/$f"; done
one() {     # one TREE OUT FLAGS..
    t="$1"; o="$2"; shift 2
    $CC -O2 -ffp-contract=off -std=gnu99 -Wall -Wextra -DPLAT_HOST -I"$t/app" -I"$t/app/seq" -I"$t/app/dsp" -Ibase/include \
        "$@" -o "$D/$o" tests/host/seq_same.c "$t/app/seq/seq.c" "$t/app/seq/pattern.c"
}
PADS=; grep -q KEY_CHORD "$D/ref/app/seq/seq.h" || PADS=-DNO_PADS
RUN=; grep -q ev_q8 "$D/ref/app/seq/seq.h" && RUN=-DSEQ_RUN     # (its timers run as this tree's)
one "$D/ref" old $PADS $RUN
one . new -DSEQ_RUN $PADS
J=4; i=0; P=$(( (N + J - 1) / J ))
while [ $i -lt $J ]; do
    { "$D/new" $((1 + i * P)) $P > "$D/new.$i" 2> "$D/new.$i.n"
      "$D/old" $((1 + i * P)) $P "$D/new.$i" > "$D/old.$i" 2> "$D/old.$i.n"; } &
    i=$((i + 1))
done
wait
for w in old new; do cat "$D/$w".[0-9] > "$D/$w.txt"; done
if ! cmp -s "$D/old.txt" "$D/new.txt"; then
    s=$(diff "$D/old.txt" "$D/new.txt" | awk '/^</ {print $2; exit}')
    echo "FAIL seq_same: $(diff "$D/old.txt" "$D/new.txt" | grep -c '^<') of $((P * J)) seeds differ; seed $s first:"
    "$D/old" "$s" 1 -v > "$D/old.v"
    "$D/new" "$s" 1 -v > "$D/new.v"
    diff "$D/old.v" "$D/new.v" | head -20
    exit 1
fi
echo "ok seq_same: $((P * J)) random songs, $(awk '{n += $3} END {print n}' "$D/new.txt") events, as at $REF"
