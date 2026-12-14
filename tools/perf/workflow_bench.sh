#!/bin/sh
# SPDX-License-Identifier: MPL-2.0
# Multi-engine, note-burst, 1-vs-2-core, drumline, FX, master, and dense 8-track sequencer
# bit-exact hash + retired-instruction benchmark suite (tools/perf/workflow_bench.c).
#   tools/perf/workflow_bench.sh [--repo PATH] [--asan]
set -eu
HARNESS_DIR="$(cd "$(dirname "$0")" && pwd)"
REPO_DIR="${LOOM_REPO:-$(cd "$HARNESS_DIR/../.." && pwd)}"
ASAN=0
while [ $# -gt 0 ]; do
    case "$1" in
        --repo)
            REPO_DIR="$(cd "$2" && pwd)"
            shift 2
            ;;
        --asan)
            ASAN=1
            shift
            ;;
        *)
            shift
            ;;
    esac
done
cd "$REPO_DIR"
CC="${CC:-cc}"
PY="${PYTHON:-python3}"
mkdir -p build/gen build/host
[ -f build/gen/wavetables.h ] || "$PY" tools/gen_wavetables.py build/gen/wavetables.h
[ -f build/gen/samples.h ] || "$PY" tools/gen_samples.py build/gen/samples.h >/dev/null
"$PY" tools/gen_presets.py build/gen/presets.h
[ -f build/gen/res909.bin ] || "$PY" tools/gen_909res.py build/gen/res909.bin >/dev/null
[ -f build/gen/breaks.bin ] || "$PY" tools/loom_samples.py build --no-factory build/gen/breaks.bin breaks >/dev/null

SRCS="$HARNESS_DIR/workflow_bench.c app/dsp/synth.c app/dsp/efx.c app/dsp/drumline.c app/dsp/d909.c \
      app/dsp/digisophie.c app/dsp/sample.c app/dsp/bass303.c app/dsp/fx.c app/seq/pattern.c app/seq/seq.c"
INCS="-Iapp/dsp -Iapp/seq -Ibase/include -Ibuild/gen -I$HARNESS_DIR -Itests/host"

if [ "$ASAN" = "1" ]; then
    export ASAN_OPTIONS=detect_leaks=0
    $CC -O1 -g -ffp-contract=off -std=gnu99 -Wall -Wextra -Wdouble-promotion -Werror \
        -fsanitize=address,undefined -fno-sanitize=shift-base -fno-sanitize-recover=all -DPLAT_HOST $INCS \
        -o build/host/workflow_bench_asan $SRCS
    build/host/workflow_bench_asan > /dev/null
    echo "workflow_bench (ASAN+UBSAN): OK"
else
    $CC -O2 -ffp-contract=off -std=gnu99 -Wall -Wextra -Wdouble-promotion -Werror \
        -DPLAT_HOST $INCS -o build/host/workflow_bench $SRCS
    build/host/workflow_bench
fi
