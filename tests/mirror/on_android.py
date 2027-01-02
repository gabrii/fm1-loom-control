#!/usr/bin/env python3
# SPDX-License-Identifier: MPL-2.0
"""tests/mirror/record.py's recordings on an Android device or its emulator: both cores through the debug app's own classes and
libraries, without installing it. Nothing stays on the device.

  tests/mirror/on_android.py SERIAL FOLDER     after ./gradlew :app:assembleDebug :shared:compileAndroidHostTest (in clients/android)"""
import os
import subprocess
import sys
import tempfile
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
CLIENTS = ROOT / "clients"
AT = "/data/local/tmp/spool8-mirror"


def newest(folder, pattern):
    found = sorted(Path(folder).glob(pattern), key=lambda f: f.stat().st_mtime)
    if not found:
        raise SystemExit(f"on_android.py: no {pattern} in {folder}")
    return found[-1]


def main():
    if len(sys.argv) != 3:
        raise SystemExit(__doc__)
    serial, folder = sys.argv[1], Path(sys.argv[2])
    sdk = Path(os.environ.get("ANDROID_HOME", Path.home() / "Library/Android/sdk"))
    adb = lambda *a, **k: subprocess.run([sdk / "platform-tools/adb", "-s", serial, *map(str, a)], **{"check": True, **k})
    apk = newest(CLIENTS / "android/app/build/outputs/apk/debug", "*.apk")
    classes = CLIENTS / "shared/build/classes/kotlin/android/hostTest/com/gabrii/spool8"
    kotlin_test = newest(Path.home() / ".gradle/caches/modules-2/files-2.1/org.jetbrains.kotlin/kotlin-test", "*/*/kotlin-test-[0-9]*[0-9].jar")
    abi = adb("shell", "getprop", "ro.product.cpu.abi", capture_output=True, text=True).stdout.strip()
    with tempfile.TemporaryDirectory() as tmp:
        tmp = Path(tmp)
        subprocess.run([newest(sdk / "build-tools", "*/d8"), "--min-api", "26", "--output", tmp / "test.jar", "--classpath", apk,
                        *classes.glob("mirror/*.class"), *classes.glob("*.class"), kotlin_test], check=True, stderr=subprocess.DEVNULL)
        with zipfile.ZipFile(apk) as z:
            libs = [n for n in z.namelist() if n.startswith(f"lib/{abi}/")]
            z.extractall(tmp, libs)
        try:
            adb("shell", "mkdir", "-p", AT)
            adb("push", apk, f"{AT}/app.apk", stdout=subprocess.DEVNULL)
            adb("push", tmp / "test.jar", *[tmp / n for n in libs], *sorted((CLIENTS / "mirror/build/web").glob("mirror_*.wasm")),
                *sorted(folder.glob("*.rec")), AT, stdout=subprocess.DEVNULL)
            return adb("shell", f"cd {AT} && CLASSPATH={AT}/app.apk:{AT}/test.jar MIRROR_RECORDINGS={AT} app_process "
                                f"-Djava.library.path={AT} -Dmirror.cores={AT} {AT} com.gabrii.spool8.mirror.MirrorReplayMainKt", check=False).returncode
        finally:
            adb("shell", "rm", "-rf", AT)


if __name__ == "__main__":
    sys.exit(main())
