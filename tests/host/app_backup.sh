#!/bin/sh
# SPDX-License-Identifier: MPL-2.0
# The companion app's backup vectors (tests/host/app_backup_vectors.mjs): made again from the website's code, both
# simulators' files and the firmware's backup.c, and compared with what the app's tests have; --write replaces it
set -e
cd "$(dirname "$0")/../.."
PY="${PYTHON:-python3}" CC="${CC:-cc}" B="$(mktemp -d "${TMPDIR:-/tmp}/app-backup.XXXXXX")"
OUT=clients/shared/src/commonTest/kotlin/com/gabrii/spool8/backup/BackupVectors.kt
[ -x app/build/host/loom_host ] || ./build.sh --host >/dev/null
[ -x app/build/host/loom-card_host ] || ./build.sh --card --host >/dev/null
dev() { "$CC" -std=gnu99 -Wall -Wextra -Wno-unused-function -O2 -Iapp -Ibase/include -Ibase/lib -Ibase/device -Ibase/bsp/chip \
    "$@" tests/host/backup_device.c; }
dev -o "$B/device"
dev -DRS_POOL_ROOM=2u -o "$B/device_no_room"
mkdir -p build/gen
"$PY" tests/card/make_image.py build/gen/card.img >/dev/null
app/build/host/loom_host tests/scenarios/app_backup_make.xy "$B" >"$B/log" 2>&1 || { cat "$B/log"; exit 1; }
app/build/host/loom-card_host tests/card/app_backup.xy "$B" >"$B/log" 2>&1 || { cat "$B/log"; exit 1; }
node tests/host/app_backup_vectors.mjs "$B/device" "$B/device_no_room" "$B/app.loom8" "$B/sd.loom8" "$B/nocard.loom8" "$B/new.kt" "$PY"
if [ "$1" = --write ]; then mkdir -p "$(dirname "$OUT")"; cp "$B/new.kt" "$OUT"; else cmp "$B/new.kt" "$OUT"; fi
rm -rf "$B"
echo "app backup vectors: ok"
