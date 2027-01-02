#!/bin/sh
# SPDX-License-Identifier: MPL-2.0
# What the companion app's whole backups and projects are tested with (clients/shared's ServicesOnFirmwareTest): the
# firmware's parts that answer over USB, both editions, and a card with a project's samples on it. Into app/build/host.
#   tests/host/app_whole.sh        after tests/host/app_samples.sh && node tests/host/app_samples.mjs
set -e
cd "$(dirname "$0")/../.."
PY="${PYTHON:-python3}" CC="${CC:-cc}" OUT=app/build/host
dev() { "$CC" -std=gnu99 -Wall -Wextra -Wno-unused-function -O2 -Iapp -Ibase/include -Ibase/lib -Ibase/device -Ibase/bsp/chip \
    "$@" tests/host/backup_device.c; }
dev -o "$OUT/app_whole_flash"
dev '-DFELUCCA_ID="FM-1_16004300"' -o "$OUT/app_whole_flash_sd"
mkdir -p build/gen
"$PY" tests/card/make_image.py build/gen/app_whole_sd.img --multi > /dev/null
cp build/gen/app_whole_sd.img "$OUT/app_whole_new.img"
"$OUT/loom-card_host" tests/card/app_whole.xy "$OUT" > "$OUT/app_whole.log" 2>&1 || { cat "$OUT/app_whole.log"; exit 1; }
mv build/gen/app_whole_sd.img "$OUT/app_whole_sd.img"
echo "app_whole: ok"
