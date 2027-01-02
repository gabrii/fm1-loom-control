# SPDX-License-Identifier: MPL-2.0
# SPOOL-8's own tests (the fork's), run by tests/run_tests.sh with its run(), $PY, $CC, $B and $OUT, once the
# simulator is built. The companion app's: (cd clients/android && ./gradlew testDebugUnitTest :shared:iosSimulatorArm64Test)
run controller "$PY" tests/host/controller_test.py
run controller-ble sh -c "$CC -O2 -Wall -Wextra -Ibase/include -Ibase/bt/ble -Ibase/device -o $OUT/controller_ble_test \
    tests/host/controller_ble_test.c && $OUT/controller_ble_test"
# what the fork has more than LOOM-8 in a project sent over SysEx, and LCP on the same link meanwhile
run projects-fork "$PY" tests/host/projects_fork_test.py $B/host/loom_host_nor $OUT/projects-fork
run app-core sh -c "$CC -O2 -Wall -Wextra -Iclients/mirror/core -Ibase/include -o $OUT/app_core_test tests/host/app_core_test.c \
    app/dsp/bass303.c && $OUT/app_core_test"
# the companion app's screen mirror against the FM-1's screen (its core is built with clang: clients/mirror/build.py)
if command -v clang >/dev/null; then run mirror "$PY" tests/mirror/run.py; fi
if command -v node >/dev/null; then run installer-page node tests/host/installer_page_test.mjs; fi
# the scripts of a campaign over several agents (tools/campaign): the queue, the FM-1's turns, the alarm
if command -v lockf >/dev/null; then run campaign tests/host/campaign_test.sh; else echo "  skip campaign (no lockf: macOS has it)"; fi
