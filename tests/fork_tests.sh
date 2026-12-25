# SPDX-License-Identifier: MPL-2.0
# LOOM-8 Control's own tests (the fork's), run by tests/run_tests.sh with its run(), $PY, $CC, $B and $OUT, once the
# simulator is built. The Android app's: (cd clients/android && ./gradlew testDebugUnitTest)
run controller "$PY" tests/host/controller_test.py
run controller-ble sh -c "$CC -O2 -Wall -Wextra -Ibase/include -Ibase/bt/ble -Ibase/device -o $OUT/controller_ble_test \
    tests/host/controller_ble_test.c && $OUT/controller_ble_test"
if "$PY" -c 'import lupa.lua51' 2>/dev/null; then
    # the TouchOSC v0.9 template against this firmware (v0.7's and v0.8's speak the header retired in a880206: not run)
    run touchosc "$PY" tests/host/touchosc_v09_test.py
    run touchosc-e2e "$PY" tests/host/e2e_integration_test.py
else
    echo "  skip touchosc, touchosc-e2e (no lupa: pip install lupa)"
fi
