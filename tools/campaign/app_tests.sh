#!/bin/bash
# SPDX-License-Identifier: MPL-2.0
# app_tests.sh [--quick] [WORKTREE]: the companion app's tests on Android, iPhone and browser and its debug app, in one Gradle run, then the
# commit it ran on, the numbers from the result files, and the name of each test that failed or was skipped. An older run's results are deleted
# first. Fails if a test did, if Gradle did, or if a platform ran no test. A skipped test isn't a passed one: run it with what it needs, or say
# that it didn't run. --quick: the Android tests, and the iPhone's and the browser's app only compiled. Needs ANDROID_HOME and Xcode
set -u
quick=; [ "${1:-}" = --quick ] && { quick=1; shift; }
worktree=$(cd "${1:-.}" && pwd); cd "$worktree/clients/android" || exit 2
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
if [ -n "$quick" ]; then
  suites="testAndroidHostTest"
  set -- :shared:testAndroidHostTest :app:testDebugUnitTest :app:assembleDebug :shared:compileKotlinIosSimulatorArm64 :shared:compileKotlinWasmJs
else
  suites="testAndroidHostTest iosSimulatorArm64Test wasmJsBrowserTest"
  set -- :shared:testAndroidHostTest :app:testDebugUnitTest :app:assembleDebug :shared:iosSimulatorArm64Test :shared:wasmJsBrowserTest
fi
results=$worktree/clients/shared/build/test-results
for suite in $suites; do rm -rf "${results:?}/$suite"; done
commit=$(git -C "$worktree" log -1 --format=%h 2> /dev/null)$([ -z "$(git -C "$worktree" status --porcelain -uno 2> /dev/null)" ] || echo " with changes")
log=$(mktemp) || exit 2; trap 'rm -f "$log"' EXIT
set -o pipefail
./gradlew "$@" --console=plain --continue 2>&1 | tee "$log"; r=$?
# (after a merge Kotlin's incremental compiler can break on its own cache. Only then once more, without it: any other failure is one)
if [ $r != 0 ] && grep -q "Incremental compilation failed" "$log"; then
  echo "app_tests.sh: the compiler's cache was broken: once more without it"
  ./gradlew "$@" --console=plain --continue -Pkotlin.incremental=false; r=$?
fi
echo "on $commit:"
python3 - "$results" $suites <<'P'
import glob, sys, xml.etree.ElementTree as E
bad = False
for suite in sys.argv[2:]:
    n = {"passed": 0, "FAILED": 0, "SKIPPED": 0}
    for path in glob.glob(f"{sys.argv[1]}/{suite}/*.xml"):
        for c in E.parse(path).getroot().iter("testcase"):
            how = "FAILED" if c.find("failure") is not None or c.find("error") is not None else "SKIPPED" if c.find("skipped") is not None else "passed"
            n[how] += 1
            if how != "passed":
                print(f"  {how} {suite}: {c.get('classname', '').split('.')[-1]} {c.get('name')}")
    print(f"{suite}: {n['passed']} passed, {n['FAILED']} failed, {n['SKIPPED']} skipped" + ("" if n["passed"] else ": NO TEST RAN"))
    bad |= n["FAILED"] > 0 or not n["passed"]
sys.exit(bad)
P
q=$?
[ $r != 0 ] && exit $r
exit $q
