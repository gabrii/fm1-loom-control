#!/usr/bin/env python3
# SPDX-License-Identifier: MPL-2.0
"""What the simulator gives the companion app in every scenario, and what the app's native core makes of it, for the cores on a device:
the app's own and a release's .wasm, each through the app's own code (clients/shared, MirrorReplayTest). Every frame's list and every
request has to be the same there, word for word.

  tests/mirror/record.py FOLDER          after ./build.sh --host and ./build.sh --card --host: std-usb.rec, std-ble.rec, card-usb.rec
                                         and card-ble.rec, both editions, with values that come at once and as slowly as over Bluetooth;
                                         and ...-one.rec, where one core has all the scenarios, as the app's own has one link after
                                         another (as_app.c)
  MIRROR_RECORDINGS=FOLDER ./gradlew TEST --tests '*MirrorReplayTest*'
                                         plays them (in clients/android), with :shared:testAndroidHostTest for TEST on this computer,
                                         :shared:iosSimulatorArm64Test in the iPhone simulator, :shared:wasmJsBrowserTest in a browser.
                                         No other test before it: the app's own core would have that one's picture
  tests/mirror/on_android.py             the same on an Android emulator

A file: for each scenario its length (32 bits) and its recording (app/host_mirror.h, SPOOL_MIRROR_REC)."""
import os
import struct
import subprocess
import sys
import tempfile
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
CORES = ROOT / "clients/mirror/build"
SPEEDS = {"usb": {}, "ble": {"SPOOL_MIRROR_RATE": "96", "SPOOL_MIRROR_LAG": "1"}}


def record(sim, core, scenario, env, tmp):
    out = Path(tmp) / scenario.stem
    out.mkdir()
    rec = out / "rec"
    subprocess.run([sim, scenario, out], cwd=ROOT, capture_output=True, timeout=600,
                   env={**os.environ, "SPOOL_MIRROR": str(core), "SPOOL_MIRROR_REC": str(rec), "SPOOL_MIRROR_OUT": str(out / "counts"), **env})
    return rec.read_bytes() if rec.exists() else b""


def main():
    if len(sys.argv) != 2 or sys.argv[1].startswith("-"):
        raise SystemExit(__doc__)
    folder = Path(sys.argv[1]).resolve()
    folder.mkdir(parents=True, exist_ok=True)
    subprocess.run([sys.executable, ROOT / "clients/mirror/build.py", "app", "jvm"], check=True, stdout=subprocess.DEVNULL)
    end = "dylib" if sys.platform == "darwin" else "so"
    failed = False
    for ed, sim in (("std", "loom_host"), ("card", "loom-card_host")):
        with tempfile.TemporaryDirectory() as tmp:
            tmp, files = Path(tmp), []
            for speed, env in SPEEDS.items():
                (tmp / speed).mkdir()
                with ThreadPoolExecutor(int(os.environ.get("MIRROR_JOBS", 7))) as ex:
                    recs = list(ex.map(lambda f: record(ROOT / "app/build/host" / sim, CORES / f"app/mirror_{ed}.{end}", f, env, tmp / speed),
                                       sorted((ROOT / "tests/scenarios").glob("*.xy"))))
                files += [tmp / f"{speed}.rec", folder / f"{ed}-{speed}.rec", folder / f"{ed}-{speed}-one.rec"]
                files[-3].write_bytes(b"".join(struct.pack("<I", len(r)) + r for r in recs if r))
            cc = ["xcrun", "clang"] if sys.platform == "darwin" else [os.environ.get("CC", "cc")]
            subprocess.run([*cc, "-O2", "-D_GNU_SOURCE", "-I", ROOT / "clients/mirror/core", "-o", tmp / "as_app", ROOT / "tests/mirror/as_app.c", "-ldl"], check=True)
            said = subprocess.run([tmp / "as_app", CORES / f"jvm/libmirror_{ed}.{end}", *files], check=True, capture_output=True, text=True).stdout
        for speed, line in zip(SPEEDS, said.splitlines()):
            n, frames, differ = map(int, line.split())
            print(f"{ed}-{speed}: {n} scenarios, {frames} frames, {differ} requests other than the simulator's core had")
            failed |= not n or differ > 0
    return int(failed)


if __name__ == "__main__":
    sys.exit(main())
