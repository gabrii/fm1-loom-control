#!/bin/sh
# SPDX-License-Identifier: MPL-2.0
# The simulator as app_samples.c has it, both editions: app/build/host/app_samples and app_samples_sd. Built as build.sh
# --host builds the simulator, with app_samples.c in the place of its main file.
#   tests/host/app_samples.sh
set -e
cd "$(dirname "$0")/../.."
W=$(mktemp -d "${TMPDIR:-/tmp}/app_samples.XXXXXX")
trap 'rm -rf "$W"' EXIT
cat > "$W/cc" <<'CC'
#!/bin/sh
n=$#
while [ $n -gt 0 ]; do
    a=$1; shift; n=$((n - 1))
    case $a in
        */host/plat_host.c) a=tests/host/app_samples.c; set -- "$@" -Ibase;;
        */loom_host) a=app/build/host/app_samples;;
        */loom-card_host) a=app/build/host/app_samples_sd;;
    esac
    set -- "$@" "$a"
done
exec cc "$@" -w
CC
chmod +x "$W/cc"
CC="$W/cc" sh build.sh --host > /dev/null
CC="$W/cc" sh build.sh --card --host > /dev/null
