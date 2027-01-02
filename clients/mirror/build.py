#!/usr/bin/env python3
# SPDX-License-Identifier: MPL-2.0
"""The screen mirror's core for the companion app: the FM-1's pages (app/pages.c) built for each place the app runs in
(core/core.c). The app's own builds call it (../shared/build.gradle.kts); by hand:

  python3 clients/mirror/build.py android ios web jvm test     (or some of them)

into clients/mirror/build/:
  android/ABI/libmirror_{std,card}.so   Android, called through JNI (jni.c)
  ios/{device,simulator}/libmirror.a    iPhone and iPad, and the simulator; core/api.h
  web/mirror_{std,card}.wasm            a browser, and the release's for every app whose own version is another (../../tools/release_list.py)
  jvm/libmirror_{std,card}.dylib        this computer's Java (.so on Linux): the app's tests
  test/mirror_{std,card}.dylib          tests/mirror: with the list played back as pixels (gfx_play.h)
  app/mirror_{std,card}.dylib           tests/mirror: the same of what the app shows of it (core/plat_mir.h MIR_APP)
  steps/mirror_{std,card}.wasm          tests/mirror: the browser's, its small signs in steps as test's are

std and card: the firmware's two editions, whose pages differ.

Android, iPhone and jvm get libwasmcore beside them (wasm/wcore.h): wasm3 (wasm3/), an interpreter for a release's .wasm.

Needs: clang and LLD (Apple's clang does; LLD comes with the firmware's own toolchain, ~/.pi32v2-llvm, or $LLD), the
Python with Pillow that builds the firmware (found by itself, or $PYTHON), base/ (git submodule update --init), and for
Android and jvm a JDK ($JAVA_HOME; Gradle's own does). No Android NDK, no Emscripten: the core calls no C library."""
import ast
import fcntl
import glob
import hashlib
import json
import os
import platform
import re
import shutil
import subprocess
import sys
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
OUT = HERE / "build"
MAC = platform.system() == "Darwin"
EDITIONS = ("std", "card")

# what the firmware's builds define that its pages or its structures depend on (base/tools/build.py, from app/fm1.toml
# and tools/card_conf.py). One missing here moves MIR_ID or the drawing: tests/mirror says so
DEFS = ("PLAT_HOST MIR_CORE GFX_LIST APP_CANVAS_PX=57600u FM1B_BACKUP=1 FM1B_CPU2=1 FM1B_USB_HOST=1 FM1B_RES=1 "
        "FM1B_LCD_PANEL=1 FM1B_CACHE_RAM=6 FM1B_UAC_CH=10 FM1B_UAC_2CH=1 FM1B_BLE=1 FM1B_BLE_CENTRAL=1 FM1B_UAC=1 "
        "FM1B_UAC_OUT=0 SMP_FACT_MOVED").split()           # (the last: without the factory samples, as on the FM-1)
EDITION_DEFS = {
    "std": "FM1B_SD_WAKE=1 FM1B_APP_END=0x97000u FL_APP_END=0x97000u".split(),
    "card": ('FM1B_SD=1 FM1B_CARD_FILES=1 FM1B_MAPPS=1 FM1B_USB_DRIVE=1 FM1B_CARDS=1 CS_NSLOT=100 CS_NFIX=68 CS_NLEAN=48 '
             'CS_SAMPLES="/samples" CS_DIR="/FM1/FM-1_16" CS_LOWER_RATES=1 CS_BG=1 FM1B_APP_END=0xae000u '
             'FL_APP_END=0xae000u').split(),
}
UNITS = ["clients/mirror/core/core.c", "clients/mirror/core/smp.c",
         *(f"app/dsp/{u}.c" for u in "synth drumline digisophie fx efx bench".split()),
         "app/seq/pattern.c", "app/seq/seq.c"]
# the firmware's parts under the GPL, whose terms an app from a store can't keep: the compiler reads the app's own file in
# the place of each (clang -ivfsoverlay), so that the firmware's sources stay as they are. Another one fails the build (no_gpl)
STAND_INS = {"app/dsp/bass303.h": "clients/mirror/core/bass303.h", "app/dsp/d909.h": "clients/mirror/core/d909.h"}
OVERLAY = OUT / "overlay.json"
# the functions of app/mirror.h that the core alone calls, never a page: their reads say nothing of one (and cost a good part of a frame)
UNTRACED = "clients/mirror/core/untraced.txt"
FLAGS = ["-Oz", "-std=gnu99", "-w", "-ffp-contract=off", "-fvisibility=hidden", "-ffunction-sections", "-fdata-sections", "-fno-common",
         # (core/guard.h: a text written past its place on the stack is found out, "-fstack-protector-strong")
         # the loads traced (core/api.c), the copies too (core/trace.h): none made by the compiler out of a loop
         "-fsanitize-coverage=func,trace-loads", f"-fsanitize-coverage-ignorelist={UNTRACED}", "-fno-builtin", "-fno-vectorize",
         "-fno-slp-vectorize",
         "-D_FORTIFY_SOURCE=0", "-fstack-protector-strong", "-include", "clients/mirror/core/trace.h"]
INCS = ["clients/mirror/core", "base/device", "base/include", "base/lib", "app"]
BARE = ["-ffreestanding", "-nostdlibinc", "-isystem", "clients/mirror/inc"]     # (a target without a C library)

# the interpreter: wasm3 without what a core has no use for, and with no more of the C stack than the smallest thread that calls it has
# (an iPhone's queue: 512 KB)
WASM3 = [f"clients/mirror/wasm3/m3_{u}.c" for u in "bind code compile core env exec function info module parse validate".split()]
WCORE = [*WASM3, "clients/mirror/wasm/wcore.c"]
WASM3_FLAGS = ["-std=gnu11", "-w", "-DNDEBUG", "-Iclients/mirror/wasm3", "-Iclients/mirror/wasm",
               *(f"-Dd_m3{x}" for x in ("HasPosixHost=0 GuardedMemory=0 HasMultiMemory=0 HasMemory64=0 HasExceptionHandling=0 HasCompactImports=0 "
                                        "VerboseErrorMessages=0 MaxNativeStack=262144").split())]
# what it calls of Android's C library, which is linked through stand-ins with these names alone, as there is no NDK (wasm/bionic has the
# declarations): one that isn't here, or in no Android, fails the build and not the app
BIONIC = {"libc": "calloc free malloc memcmp memcpy memmove memset realloc strcmp strncmp".split(),
          "libm": "ceil ceilf floor floorf rint rintf trunc truncf".split()}

ABIS = {"arm64-v8a": ["--target=aarch64-linux-android30"], "x86_64": ["--target=x86_64-linux-android30"],
        "armeabi-v7a": ["--target=armv7a-linux-androideabi30", "-mthumb", "-mcpu=cortex-a7"]}


def fail(why):
    raise SystemExit(f"mirror: {why}")


def run(cmd, **kw):
    r = subprocess.run([str(c) for c in cmd], cwd=ROOT, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, **kw)
    if r.returncode:
        fail(f"{' '.join(str(c) for c in cmd[:2])}... failed\n{r.stdout[-4000:]}")
    return r.stdout


def python():
    """a Python that can draw the fonts, as the firmware's build needs"""
    home = str(Path.home())
    for p in [os.environ.get("PYTHON"), sys.executable, shutil.which("python3"), str(ROOT / "base/.venv/bin/python"),
              *sorted(glob.glob(home + "/.pyenv/versions/*/bin/python"), reverse=True), "/opt/homebrew/bin/python3",
              "/usr/local/bin/python3", "/usr/bin/python3"]:
        if p and Path(p).exists() and subprocess.run(
                [p, "-c", "from PIL import features; assert features.check('raqm')"], capture_output=True,
                env=gen_env("std")).returncode == 0:
            return p
    fail("no Python with Pillow and raqm, which the firmware's build needs too (BUILDING.md); PYTHON=... names one")


def tool(name, *more):
    for p in [*more, shutil.which(name), *glob.glob(str(Path.home() / ".pi32v2-llvm/current/bin" / name))]:
        if p and Path(p).exists():
            return str(p)
    return None


def clang():
    if MAC:
        return ["xcrun", "clang"]
    return [os.environ.get("CLANG") or tool("clang") or fail("no clang")]


def lld(flavor):
    p = tool("ld.lld", os.environ.get("LLD")) or fail("no ld.lld (the firmware's toolchain has it: BUILDING.md; or LLD=...)")
    d = OUT / "tools"
    d.mkdir(parents=True, exist_ok=True)
    if not (d / flavor).exists():                    # (LLD goes by the name it is called by)
        try:
            (d / flavor).symlink_to(p)
        except FileExistsError:
            pass
    return d / flavor


def gen_env(ed):
    e = {**os.environ, "LOOM_RELEASE": "1", "XY_BENCH": "0", "LOOM_CARD": "1" if ed == "card" else ""}
    conf = (ROOT / "app/fm1.toml").read_text()
    full = re.search(r"^font_full = (\[.*?\])", conf, re.M | re.S)
    e["FM1_FONT_FULL"] = " ".join(ast.literal_eval(full[1])) if full else ""
    for k in ("trim", "pack"):
        e["FM1_FONT_" + k.upper()] = "1" if re.search(rf"^font_{k} = true", conf, re.M) else ""
    if MAC:                                          # (Pillow's raqm loads FriBiDi as it runs: base/tools/build.py)
        e["DYLD_FALLBACK_LIBRARY_PATH"] = ":".join(["/opt/homebrew/lib", "/usr/local/lib", "/usr/lib"])
    return e


def digest(paths, *more):
    h = hashlib.sha256(repr(more).encode())
    for p in sorted(paths):
        h.update(str(p.relative_to(ROOT)).encode() + b"\0" + p.read_bytes())
    return h.hexdigest()


def sources(*dirs, ext=(".c", ".h", ".py", ".toml", ".tsv", ".ttf", ".otf", ".wav", ".json", ".xy")):
    skip = {"build", "web", "__pycache__", ".venv", ".toolchain"}
    return [p for d in dirs for p in (ROOT / d).rglob("*")
            if p.suffix in ext and p.is_file() and not skip & set(p.relative_to(ROOT).parts)]


def generate():
    """the headers the firmware's build generates (app/fm1.toml gen: fonts, texts, names), an edition each"""
    if not (ROOT / "base/tools/gen_font.py").is_file():
        fail("no fm1-base in base/ (git submodule update --init --recursive)")
    OUT.mkdir(exist_ok=True)
    with open(OUT / "lock", "w") as lock:            # (Gradle builds for several places at once)
        fcntl.flock(lock, fcntl.LOCK_EX)
        want = json.dumps({"version": 0, "roots": [{"type": "file", "name": str(ROOT / f), "external-contents": str(ROOT / own)}
                                                   for f, own in STAND_INS.items()]}, indent=1)
        if not OVERLAY.is_file() or OVERLAY.read_text() != want:
            OVERLAY.write_text(want)
        generate_missing()


def generate_missing():
    want = digest(sources("app", "tools", "base/tools"), 1)
    todo = [ed for ed in EDITIONS if not (OUT / ed / "gen/stamp").is_file() or (OUT / ed / "gen/stamp").read_text() != want]
    if not todo:
        return
    py = python()
    gens = ast.literal_eval(re.search(r"^gen = (\[.*?\])\n", (ROOT / "app/fm1.toml").read_text(), re.M | re.S)[1])

    def one(ed):
        d = OUT / ed / "gen"
        d.mkdir(parents=True, exist_ok=True)
        run([py, "base/tools/gen_font.py", d / "felucca_font.h"], env=gen_env(ed))
        for g in gens:                               # (in turn: some read another's)
            run([py, *(str((ROOT / "app" / a).resolve()) if a.endswith(".py") else a.replace("{gen}", str(d))
                       for a in g.split())], env=gen_env(ed))
        run([py, HERE / "gen_res.py", d / "mir_res.h"], env=gen_env(ed))
        (d / "stamp").write_text(want)

    with ThreadPoolExecutor(2) as ex:
        list(ex.map(one, todo))


def read_by(o):
    """the files an object was compiled from"""
    files = re.split(r"(?<!\\)\s+", o.with_suffix(".d").read_text().split(":", 1)[1].replace("\\\n", " "))
    return [ROOT / f.replace("\\ ", " ") for f in files if f]


def no_gpl(o):
    """nothing under the GPL went into an object"""
    for f in read_by(o):
        if re.search(r"SPDX-License-Identifier:.*GPL", f.read_text(errors="replace")[:2000]):
            fail(f"{f} is under the GPL, and the app can't be: a stand-in for it in STAND_INS (clients/mirror/build.py)")


def objects(ed, name, flags, extra=(), units=()):
    """an edition's units compiled for a target; those whose sources changed"""
    base = [*clang(), *FLAGS, *(f"-D{x}" for x in (*DEFS, *EDITION_DEFS[ed])), *(f"-I{i}" for i in INCS),
            f"-I{OUT / ed / 'gen'}", "-ivfsoverlay", str(OVERLAY), *flags]
    return changed(OUT / ed / "obj" / name, [
        (u, [*base, *(["-DPLAT_WEB"] if u.endswith("core.c") else []), f"-Iclients/mirror", f"-I{Path(u).parent}"])
        for u in (*UNITS, *units, *extra)])


def changed(d, units):
    """units' objects in d, and how to compile those whose sources or command changed"""
    d.mkdir(parents=True, exist_ok=True)
    jobs, objs = [], []
    for u, cc in units:
        o = d / (Path(u).stem + ".o")
        cmd = [*cc, "-MMD", "-c", u, "-o", str(o)]
        objs.append(o)
        line, dep = o.with_suffix(".cmd"), o.with_suffix(".d")
        if o.exists() and line.is_file() and line.read_text() == repr(cmd) and dep.is_file():
            if all(f.is_file() and f.stat().st_mtime <= o.stat().st_mtime for f in (OVERLAY, ROOT / UNTRACED, *read_by(o))):
                continue
        jobs.append((cmd, line))
    return objs, jobs


def compile_all(jobs):
    def one(j):
        cmd, line = j
        line.unlink(missing_ok=True)
        run(cmd)
        no_gpl(Path(cmd[-1]))
        line.write_text(repr(cmd))

    with ThreadPoolExecutor(min(7, os.cpu_count() or 2)) as ex:
        list(ex.map(one, jobs))


def jdk():
    homes = [os.environ.get("JAVA_HOME")]
    if MAC:
        homes.append(subprocess.run(["/usr/libexec/java_home"], capture_output=True, text=True).stdout.strip())
    homes += ["/Applications/Android Studio.app/Contents/jbr/Contents/Home", "/usr/lib/jvm/default-java"]
    for h in homes:
        if h and (Path(h) / "include/jni.h").is_file():
            return ["-isystem", f"{h}/include", "-isystem", str(next((Path(h) / "include").glob("*/jni_md.h")).parent)]
    fail("no JDK with include/jni.h: JAVA_HOME=...")


def wcore(name, flags, units=(), cc=None):
    """the interpreter's units compiled for a target"""
    return changed(OUT / "wcore" / name, [(u, [*(cc or clang()), "-O3", "-fvisibility=hidden", "-ffunction-sections", "-fdata-sections",
                                               *WASM3_FLAGS, *flags]) for u in (*WCORE, *units)])


LINK_SO = ["-shared", "--gc-sections", "-z", "defs", "-z", "max-page-size=16384", "-z", "relro", "-z", "now", "--hash-style=gnu",
           "--build-id=sha1", "-s"]


def android_wcore():
    todo = []
    for abi, target in ABIS.items():
        objs, jobs = wcore(f"android-{abi}", [*target, "-ffreestanding", "-nostdlibinc", "-isystem", "clients/mirror/wasm/bionic", "-fPIC",
                                              "-fno-emulated-tls", "-fno-stack-protector", "-fno-math-errno", *jdk()],
                           ["clients/mirror/wasm/jni.c", *(["clients/mirror/wasm/arm.c"] if abi == "armeabi-v7a" else [])])

        def link(abi=abi, target=target, objs=objs):
            d, libs = OUT / "wcore" / f"android-{abi}", []
            for lib, names in BIONIC.items():
                (d / f"{lib}.c").write_text("".join(f"void {n}(void) {{}}\n" for n in names))
                run([*clang(), *target, "-ffreestanding", "-fno-builtin", "-w", "-fPIC", "-c", d / f"{lib}.c", "-o", d / f"{lib}.o"])
                run([lld("ld.lld"), "-shared", "-soname", f"{lib}.so", "-o", d / f"{lib}.so", d / f"{lib}.o"])
                libs.append(d / f"{lib}.so")
            o = OUT / "android" / abi / "libwasmcore.so"
            o.parent.mkdir(parents=True, exist_ok=True)
            run([lld("ld.lld"), *LINK_SO, "-soname", o.name, "-o", o, *objs, *libs])
        todo.append((jobs, link))
    return todo


def jvm_wcore():
    objs, jobs = wcore("jvm", ["-fPIC", *jdk()], ["clients/mirror/wasm/jni.c"])

    def link():
        o = OUT / "jvm" / ("libwasmcore" + (".dylib" if MAC else ".so"))
        o.parent.mkdir(parents=True, exist_ok=True)
        run([*clang(), *(["-dynamiclib", "-Wl,-dead_strip"] if MAC else ["-shared", "-Wl,--gc-sections"]), "-o", o, *objs, "-lm"])
    return [(jobs, link)]


def ios_wcore():
    todo = []
    for name, (sdk, target) in IOS.items():
        cc = ["xcrun", "--sdk", sdk, "clang", "-target", target]
        objs, jobs = wcore(f"ios-{name}", ["-fvisibility=default"], cc=cc)

        def link(name=name, cc=cc, objs=objs):           # (one object, whose own names are wcore.h's alone)
            d, o = OUT / "wcore" / f"ios-{name}", OUT / "ios" / name / "libwasmcore.a"
            o.parent.mkdir(parents=True, exist_ok=True)
            run([*cc, "-nostdlib", "-Wl,-r", "-Wl,-exported_symbol,_wcore_*", "-o", d / "all", *objs])
            o.unlink(missing_ok=True)
            run(["xcrun", "libtool", "-static", "-o", o, d / "all"])
        todo.append((jobs, link))
    return todo


def android(ed):
    todo = []
    for abi, target in ABIS.items():
        fl = [*target, *BARE, "-fPIC", "-fno-emulated-tls"]
        objs, jobs = objects(ed, f"android-{abi}", [*fl, *jdk(), "-DMIR_JNI"], ["clients/mirror/core/libc.c", "clients/mirror/jni.c"])

        def link(abi=abi, objs=objs):
            o = OUT / "android" / abi / f"libmirror_{ed}.so"
            o.parent.mkdir(parents=True, exist_ok=True)
            run([lld("ld.lld"), *LINK_SO, "-soname", o.name, "-o", o, *objs])
        todo.append((jobs, link))
    return todo


def web(ed, name="web", flags=()):
    # (-Os: wasm3 takes less time for it than for -Oz. -O2 reads values that a page doesn't show)
    objs, jobs = objects(ed, name, ["-Os", "--target=wasm32", "-mbulk-memory", *BARE, *flags], ["clients/mirror/core/libc.c"])

    def link():
        o = OUT / name / f"mirror_{ed}.wasm"
        o.parent.mkdir(parents=True, exist_ok=True)
        run([lld("wasm-ld"), "--no-entry", "--gc-sections", "--export-dynamic", "-z", "stack-size=131072", "-s", "-o", o, *objs])
    return [(jobs, link)]


def native(ed, name, flags, extra=()):
    objs, jobs = objects(ed, name, ["-fPIC", *flags], extra)

    def link():
        o = OUT / name / (f"{'lib' if name == 'jvm' else ''}mirror_{ed}" + (".dylib" if MAC else ".so"))
        o.parent.mkdir(parents=True, exist_ok=True)
        run([*clang(), *(["-dynamiclib", "-Wl,-dead_strip"] if MAC else ["-shared", "-Wl,--gc-sections"]), "-o", o, *objs])
    return [(jobs, link)]


IOS = {"device": ("iphoneos", "arm64-apple-ios16.0"), "simulator": ("iphonesimulator", "arm64-apple-ios16.0-simulator")}


def ios(ed):
    todo = []
    for name, (sdk, target) in IOS.items():
        flags = ["-target", target, *BARE]
        objs, jobs = objects(ed, f"ios-{name}", [*flags, "-DMIR_TABLE"], ["clients/mirror/core/libc.c"])

        def link(name=name, sdk=sdk, objs=objs, flags=flags):
            # one object with one name, the edition's table, so that both go into one library. The platform's functions
            # that only unreached code calls (saving, sound) get a stand-in each: an app linked without -dead_strip, as
            # one to debug is, would ask for them
            d = OUT / ed / "obj" / f"ios-{name}"
            cc = ["xcrun", "--sdk", sdk, "clang", *flags]
            run([*cc, "-nostdlib", "-Wl,-r", "-o", d / "part", *objs])
            gone = sorted(n for n in set(run(["xcrun", "nm", "-uj", d / "part"]).split()) if not n.startswith("segment$"))
            (d / "gone.c").write_text("".join(f'void g{i}(void) __asm("{n}");\nvoid g{i}(void) {{ __builtin_trap(); }}\n' for i, n in enumerate(gone)))
            run([*cc, "-w", "-c", d / "gone.c", "-o", d / "gone"])
            run([*cc, "-nostdlib", "-Wl,-r", f"-Wl,-exported_symbol,_mir_{ed}", "-o", d / "all", d / "part", d / "gone"])
        todo.append((jobs, link))
    return todo


def ios_library():
    for name in IOS:
        o = OUT / "ios" / name / "libmirror.a"
        o.parent.mkdir(parents=True, exist_ok=True)
        o.unlink(missing_ok=True)
        run(["xcrun", "libtool", "-static", "-o", o, *(OUT / ed / "obj" / f"ios-{name}" / "all" for ed in EDITIONS)])


PLAY = ["-g", "-DMIR_PLAY", *(["-mno-global-merge"] if MAC else [])]
WCORES = {"android": android_wcore, "ios": ios_wcore, "jvm": jvm_wcore}
TARGETS = {"android": android, "ios": ios, "web": web,
           "jvm": lambda ed: native(ed, "jvm", [*jdk(), "-DMIR_JNI"], ["clients/mirror/jni.c"]),
           "test": lambda ed: native(ed, "test", PLAY),
           "app": lambda ed: native(ed, "app", [*PLAY, "-DMIR_APP"]),
           "steps": lambda ed: web(ed, "steps", ["-DMIR_STEPS"])}


def main():
    want = sys.argv[1:]
    if not want or [t for t in want if t not in TARGETS and t != "gen"]:
        raise SystemExit(__doc__)
    generate()
    todo = [x for t in want if t != "gen" for ed in EDITIONS for x in TARGETS[t](ed)]
    todo += [x for t in want if t in WCORES for x in WCORES[t]()]
    compile_all([j for jobs, _ in todo for j in jobs])
    for _, link in todo:
        link()
    if "ios" in want:
        ios_library()
    for t in want:
        for f in sorted(f for name in ("*mirror*", "libwasmcore*") for f in (OUT / t).rglob(name)) if t != "gen" else []:
            print(f"  mirror  {f.relative_to(OUT)}  {f.stat().st_size:,} B")


if __name__ == "__main__":
    main()
