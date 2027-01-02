#!/usr/bin/env python3
# SPDX-License-Identifier: MPL-2.0
"""The screen mirror against the FM-1's own screen: every scenario runs in the simulator with the companion app's core
linked to it (app/host_mirror.h), and the two pictures are compared after each frame that waits for nothing, pixel for
pixel. They may differ while something moves: a wave that runs on its own, a flash that fades, a change that the FM-1
draws a moment after the mirror does. Two that stay different while neither moves are a fault: the page reads a value that
the app doesn't get (app/mirror.h), or the core did not draw again.

  python3 tests/mirror/run.py                    after ./build.sh --host (the core is built here), and with the samples
                                                 that tests/run_tests.sh makes in build/gen
  python3 tests/mirror/run.py lfoview beat       these scenarios only
  python3 tests/mirror/run.py --card             the SD card edition (./build.sh --card --host), tests/card's too

  python3 tests/mirror/run.py --rate 96 --lag 1  over a link as slow as Bluetooth's (and --rate 48 --lag 2: half as fast):
                                                 how long the pages wait for their values, and how long after a page is
                                                 turned it is there; no picture may stay wrong
  python3 tests/mirror/run.py --rate 96 --drop 20:3
                                                 and one message in 20 lost, both ways (3: which ones): it has to heal

What a page reads that the FM-1 never sends is named too, even where both screens happen to look the same. In a scenario
`usb unplug` and `usb plug` close the app and open it anew: it starts from nothing. The mirror's own (mirror*.xy) also fail
by what they expect: one that ends up on another page would compare nothing of what it is for.

The app has a header, knobs and lists of its own and shows the rest: the core built so (build.py app) runs too, and its
page and what the FM-1 says in the header are compared in the same way.

The app draws the small type whatever the FM-1 is set to: each scenario runs with the FM-1 in either, for one picture.

Then all of it over a link as slow as Bluetooth's, where values come late: the core has to come back from every frame, and
the browser's build (32-bit) goes through the same messages and has to draw the same lists (replay.mjs; needs node), and once
more in the interpreter that the other apps have for a release's (wcore_check.c, which gives it files that are no core too). Then
random values (fuzz.c): it may draw what it likes, but not take the app down with it. Last, a few random players (walk.py,
which has thousands more, and cuts one that fails down to the lines it takes).
A page that differs: SPOOL_MIRROR_SHOT=a.ppm SPOOL_MIRROR_PAGE=N SPOOL_MIRROR_STUCK=1 with the scenario draws both."""
import argparse
import bisect
import collections
import importlib.util
import os
import platform
import re
import shutil
import struct
import subprocess
import sys
import tempfile
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
WORK = int(os.environ.get("MIRROR_JOBS", 9))           # simulators at once
WALKS = 60                                           # random players (~15 s)
WAIT_MS = 400                                        # the longest a page may lack a value (its link has no delay here)
TYPE_MS = 300                                        # as long may the FM-1's two types be drawn apart (a change on its way)
SLOW_B, LOST_MS = 5000, 1000                         # the fullest page's bytes (Steps with 256 of them, mirrorseqbig); how long
                                                     # one lost message takes to be noticed and to come again
LIST_PX = 40                                         # the list's 1/64 pixels, played back
HEAL_MS = 3000                                       # a message lost: noticed within two seconds, or three (host_mirror.h STUCK_MS)
FAR_MS = 1600                                        # the longest a pixel may be one that the FM-1 did not show there within seven
                                                     # frames: a dial that runs on its own does, one at another place of its turn
                                                     # does not (the header's meter falls for up to 1.5 s from what it was as the
                                                     # app opened, which has it from there on)
LEVEL_MS = 100                                       # the longest a track's level, a pad hit may be another there (host_mirror.h hm_levels)
# what the pages read that no chunk has and need not have: the core sets it itself. The drawing's state, what it keeps
# from frame to frame (a function's own statics too: any), the list's rows, names built as they are shown; the core's own;
# tables made at the start; the meters (a message of their own); a sample's count and size, only told apart by their changes
OWN = set("""
    LFONT_L LFONT_M band_open bot_short cv_h cv_oy cv_w cv_y1 dk_at gl_at gl_n gl_pen gl_run gl_runc kn_of loom_track lparam lpname
    duck_at lst lt_f lt_on mix_db mv_dot mv_sus pad_lvl pic_f pic_lvl status_peak setup_f tl_ng tl_gpos tl_glvl bt_note amp_ef amp_names amp_nm amp_p mid_names mid_p
    mir_large mir_lg mir_ms mir_nwt mir_smp miss stale tracing app_ms ctl smp_gen
    dk_ring eknob eknob_ready smp_wt_far synth_wt cd_key cd_mask cd_n cd_nt lock_par
    eng_peak status_peak ui_ghost ui_peak user_bytes user_n synth_ms""".split())


def unknown_reads(core, files):
    """the names of what was read, by scenario, that no chunk has and OWN does not list"""
    nm = subprocess.run(["nm", "-n", core], capture_output=True, text=True, check=True).stdout
    sy = [(int(q[0], 16), q[2][1:]) for q in map(str.split, nm.splitlines()) if len(q) == 3]
    at, base = [a for a, _ in sy], next(a for a, n in sy if n == "mir_frame")
    out = collections.defaultdict(lambda: (set(), set()))
    for name, f in files:
        for v in f.read_text().split():
            v = (int(v, 16) + base) & (1 << 64) - 1
            i = bisect.bisect_right(at, v) - 1
            n = re.sub(r"(\.\d+)+$", "", sy[i][1])   # (a structure of the file's that the compiler took apart: lfo_run.0)
            if (n not in OWN or n == "lst" and v - at[i] < 8) and "." not in n:   # (lst: its rows alone are the core's)
                out[n][0].add(v - at[i])
                out[n][1].add(name)
    return out


def interpreter(o, *flags):
    """wcore_check.c and the interpreter, as build.py has it for the apps; and arm_check"""
    spec = importlib.util.spec_from_file_location("mirror_build", ROOT / "clients/mirror/build.py")
    b = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(b)
    subprocess.run([*b.clang(), *b.WASM3_FLAGS, *flags, "-o", o, "tests/mirror/wcore_check.c", *b.WCORE, "-lm", "-lpthread"], cwd=ROOT, check=True)
    subprocess.run([*b.clang(), "-O2", "-o", f"{o}.arm", "tests/mirror/arm_check.c"], cwd=ROOT, check=True)


def page_names():
    s = re.search(r"enum\s*\{\s*(P_ARRANGE.*?)\}", (ROOT / "app/pages.c").read_text(), re.S)
    return [n.split("=")[0].strip()[2:] for n in re.sub(r"/\*.*?\*/", "", s[1], flags=re.S).split(",") if n.strip()] if s else []


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("scenario", nargs="*")
    ap.add_argument("--card", action="store_true")
    ap.add_argument("--built", action="store_true", help="the core is built already (two editions at once: each would build it)")
    ap.add_argument("--rate", type=int, help="a link of so many bytes a frame (Bluetooth: 48 to 96), --lag frames late: how long it waits")
    ap.add_argument("--drop", help="N or N:SEED: one message in N is lost, each way; what that left wrong has to heal")
    ap.add_argument("--lag", type=int, default=1)
    a = ap.parse_args()
    ed = "card" if a.card else "std"
    sim = ROOT / f"app/build/host/loom{'-card' if a.card else ''}_host"
    assert sim.exists(), f"missing {sim}: run ./build.sh {'--card ' if a.card else ''}--host first"
    node = shutil.which("node") if not a.rate else None
    if not a.built:
        subprocess.run([sys.executable, ROOT / "clients/mirror/build.py", "test", "app", *(["steps"] if node else [])], check=True, stdout=subprocess.DEVNULL)
    core = ROOT / f"clients/mirror/build/test/mirror_{ed}.{'dylib' if platform.system() == 'Darwin' else 'so'}"
    of_app = core.parent.parent / "app" / core.name
    files = sorted((ROOT / "tests/scenarios").glob("*.xy"))
    image = multi = None
    if a.card:                                       # (tests/card's: each with a fresh card of its own, tests/card/run.sh)
        files += sorted((ROOT / "tests/card").glob("*.xy"))
    files = [f for f in files if not a.scenario or f.stem in a.scenario]
    waits, turns, late, app, app_stuck, lost = [], ([], []), [0, 0], [0] * 4, [], set()
    tot, pages, failed = [0] * 13, collections.defaultdict(lambda: [0, 0, 0, [], 0, 0, []]), []

    with tempfile.TemporaryDirectory() as tmp:
        if any(f.parent.name == "card" for f in files):
            image, multi = Path(tmp) / "card.img", Path(tmp) / "multi.img"
            subprocess.run([sys.executable, ROOT / "tests/card/make_image.py", image], check=True, stdout=subprocess.DEVNULL, cwd=ROOT)
            if any("msload" in f.read_text() for f in files):    # (with the multisamples: tests/card/run.sh has them apart)
                subprocess.run([sys.executable, ROOT / "tests/card/make_image.py", multi, "--multi", "--multi2"], check=True, stdout=subprocess.DEVNULL, cwd=ROOT)

        def one(job):                                # (rec: 0 compared, 1 recorded, "app" what the app shows compared,
                                                     # "0" / "1" the FM-1 in small, large type)
            f, rec = job
            name = f"{f.parent.name}.{f.stem}"
            out, cwd = Path(tmp) / f"{name}{f'.{rec}' if rec else ''}", ROOT
            out.mkdir(exist_ok=True)
            if f.parent.name == "card":
                cwd = out / "w"
                (cwd / "build/gen").mkdir(parents=True, exist_ok=True)
                (cwd / "build/card").mkdir(exist_ok=True)
                shutil.copy(multi if "msload" in f.read_text() else image, cwd / "build/gen/card.img")
            env = {**os.environ, "SPOOL_MIRROR": str(core), "SPOOL_MIRROR_OUT": str(out / "counts")}
            if f.stem in COSTS:
                env |= CARD_COSTS
            if rec == "app":
                env["SPOOL_MIRROR"] = str(of_app)
            if a.rate or rec is True:                # (recorded: with values that come late, as over Bluetooth)
                env |= {"SPOOL_MIRROR_RATE": str(a.rate or 96), "SPOOL_MIRROR_LAG": str(a.lag)}
            if a.drop:
                env["SPOOL_MIRROR_DROP"] = a.drop
            if rec in ("0", "1"):
                # (one load for both: by the host's own timing the overload guard cuts voices in one and not in the other)
                env = {**os.environ, "SPOOL_MIRROR": str(core), "SPOOL_MIRROR_PIC": str(out / "pic"), "LOOM_LOAD": "0"}
                lines = [x for x in f.read_text().splitlines(True) if not x.startswith("large ")]
                f = out / f.name
                f.write_text("".join([f"large {rec}\n", *lines]))
            elif rec is True:
                env["SPOOL_MIRROR_REC"] = str(Path(tmp) / (name + ".rec"))
            else:
                env["SPOOL_MIRROR_SEEN"] = str(out / "seen")
            r = subprocess.run([sim, f, out], cwd=cwd, env=env, capture_output=True, timeout=300)
            if re.search(rb"^FAIL", r.stdout + r.stderr, re.M) and rec not in ("0", "1") and f.stem.startswith("mirror") and not (a.card and f.stem in STD):
                lost.add(f.stem)
            shutil.rmtree(cwd / "build", ignore_errors=True) if cwd != ROOT else None
            if rec in ("0", "1"):
                b = (out / "pic").read_bytes() if (out / "pic").exists() else b""
                return {t: (p, h) for t, p, h in struct.iter_unpack("<III", b[:len(b) // 12 * 12]) if p < 64}
            return f, rec, (out / "counts").read_text().split("\n") if (out / "counts").exists() else None

        jobs = [(f, rec) for f in files for rec in (False, *([True] if node else []), *([] if a.rate else ["app"]))]
        with ThreadPoolExecutor(WORK) as ex:
            for f, rec, got in ex.map(one, jobs):
                if not got:
                    failed += [f.stem] if f.stem not in failed else []
                    continue
                if rec == "app":                     # (frames compared, not the same, with a message; left halfway)
                    n = list(map(int, got[0].split()))
                    app = [x + y for x, y in zip(app, (n[1], n[2], n[13], n[11]))]
                    app_stuck += [f"{p % 64}:{f.stem}" for p, _, _, _, stuck, *_ in (map(int, x.split()) for x in got[4:] if x) if stuck]
                    continue
                if rec:
                    if got[0].split()[10] == "9999" and int(got[0].split()[0]) > 60:    # (never answered, or the last link's picture given for this one's)
                        failed += [f.stem] if f.stem not in failed else []
                    late = [x + y for x, y in zip(late, (int(got[0].split()[0]), int(got[0].split()[11])))]
                    continue
                n = list(map(int, got[0].split()))[:13]
                tot = [max(x, y) if i in (3, 5, 10, 12) else x + y for i, (x, y) in enumerate(zip(tot, n))]
                waits += [(*map(int, w.split(":")), f.stem) for w in got[1].split()]
                for k in range(2):
                    turns[k].extend((*map(int, w.split(":")), f.stem) for w in got[2 + k].split())
                for line in filter(None, got[4:]):
                    p, bad, _, worst, stuck, far, far_ms = map(int, line.split())
                    q = pages[p]
                    q[0], q[1], q[2] = q[0] + bad, q[1] + stuck, max(q[2], worst)
                    q[3] += [f.stem] * (stuck > 0)
                    q[4], q[5] = max(q[4], far), max(q[5], far_ms)
                    q[6] += [f.stem] * (far_ms > FAR_MS + HEAL_MS * bool(a.drop))
        kept, typed, names = collections.defaultdict(dict), 0, page_names()
        if not a.rate:                               # the app has the small type whatever the FM-1 has: the same picture
            def types(f):                            # (not the menus': they start at the FM-1's row)
                for _ in range(3):                   # (again: a clock from outside goes by the computer's, never twice the same)
                    small, large, since, apart = one((f, "0")), one((f, "1")), 0, {}
                    both = sorted(small.keys() & large.keys())
                    for t in both:
                        since = 0 if small[t] == large[t] or names[small[t][0]] in COUNTS else since or t
                        if since and t - since > TYPE_MS:
                            apart.setdefault(small[t][0], since)
                    if not apart:
                        break
                return len(both), apart

            with ThreadPoolExecutor(WORK) as ex:
                fs = [f for f in files if f.stem not in PACED]
                for f, (n, apart) in zip(fs, ex.map(types, fs)):
                    typed += n
                    for p, t in apart.items():
                        kept[p][f.stem] = t
        frames, settled, bad, worst, lbad, lworst, waited, tx, msgs, rx, wait, halfway, level_ms = tot
        print(f"{len(files)} scenarios, {frames} frames ({waited} waiting for a value, {wait} ms at most), {settled} compared: {bad} not as the FM-1's; "
              f"the list played back at most {lworst} pixels off")
        print(f"  the FM-1 sent {tx} B in {msgs} messages, the app {rx} B")
        if halfway:                                  # (guard.h: a read outside of the core, or no end. Over a slow link a page has
                                                     # values of two moments for a while: it is drawn again when the rest is there)
            print(f"  LEFT HALFWAY: {halfway} frames")
        names = page_names()
        if a.rate:
            print(f"  {a.rate * 62.5 / 1000:.1f} KB/s, {a.lag * 16} ms each way:")
            first = [x for x in turns[1] if x[1] >= 128]
            turns = [[x for x in t if x[1] < 128] for t in turns]
            for what, w in (("waits for a value", waits), ("pages turned until they were drawn", turns[0]),
                            ("and until all of it was as it is now", turns[1]), ("first pictures of all", first)):
                w.sort()
                at = [w[int(len(w) * q)][0] for q in (.5, .9, .99)] if w else [0] * 3
                print(f"  {len(w)} {what}: half of them up to {at[0]} ms, nine of ten {at[1]}, 99 of 100 {at[2]}, the longest:")
                print("   ", ", ".join(f"{ms} ms {'list over ' if p >= 64 else ''}{names[p % 64]} ({s})" for ms, p, s in w[:-9:-1]))
        for ms, p, by in sorted(waits, reverse=True):
            if not a.rate and ms > WAIT_MS:
                print(f"  A WAIT OF {ms} ms: {'list over ' if p >= 64 else ''}{names[p % 64]} ({by})")
        if level_ms > LEVEL_MS and not a.rate:
            print(f"  A LEVEL OR A PAD'S HIT NOT AS THE FM-1'S for {level_ms} ms")
        # (on a slow link: and as long as the bytes of a full page, SLOW_B, take on it; each message lost of its about
        # twenty, LOST_MS to be noticed and to come again, and one of them lost once more)
        most = WAIT_MS + (SLOW_B * 16 // a.rate + 64 * a.lag if a.rate else 0) + (LOST_MS * (2 + 20 // int(a.drop.split(":")[0])) if a.drop else 0)
        if wait > most:
            print(f"  A WAIT OF {wait} ms, more than {most}")
        ok = lworst <= LIST_PX and (level_ms <= LEVEL_MS or bool(a.rate)) and wait <= most and (not halfway or bool(a.rate)) and not (set(failed) - NO_FILES)
        for p, (b, stuck, w, where, far, far_ms, off) in sorted(pages.items(), key=lambda x: -x[1][0]):
            name = names[p % 64] if p % 64 < len(names) else str(p % 64)
            print(f"  {'list over ' if p >= 64 else ''}{name} ({p}): {b} frames, at most {w} pixels" +
                  (f", {far} of them nowhere near, for {far_ms} ms" if far else "") + (f"; {stuck} STUCK ({' '.join(where[:6])})" if stuck else "") +
                  (f"; ELSEWHERE ALL THE WHILE ({' '.join(off[:6])})" if off else ""))
            ok &= not stuck and not off
        if not a.rate:
            print(f"  what the app shows (the page, {app[2]} times a message): {app[0]} compared, {app[1]} not as the FM-1's, {len(app_stuck)} stuck, {app[3]} left halfway")
            for x in app_stuck:
                print(f"  STUCK IN THE APP: {names[int(x.split(':')[0])]} ({x.split(':')[1]})")
            ok &= not app_stuck and not app[3] and app[0] > 0
            print(f"  {typed} pictures with the FM-1 in small and in large type: the same" + (" but" if kept else ""))
            for p, where in sorted(kept.items()):
                print(f"  THE FM-1'S TYPE SHOWS: {names[p]} ({', '.join(f'{n} at {t} ms' for n, t in list(where.items())[:4])})")
            ok &= not kept and (typed > 0 or not fs)
        if failed:
            print("  not run:", *failed)
        if lost:
            print("  NOT WHERE THEY EXPECT TO BE:", *sorted(lost))
            ok = False
        gone = [b for b in BANKS if not (ROOT / "build/gen" / b).exists()] if not a.scenario else []
        if gone:                                     # (without them the pages of the player's samples show nothing)
            print("  NO SAMPLES TO TEST WITH (tests/run_tests.sh makes them): build/gen/", *gone)
            ok &= a.card
        if platform.system() == "Darwin":            # (its symbols as this names them)
            seen = [(f.parent.name.split(".", 1)[1], f) for f in Path(tmp).glob("*/seen")]
            for lib in (core, *([] if a.rate else [of_app])):    # (what the app shows: another build, with places of its own)
                its = [(n, f) for n, f in seen if n.endswith(".app") == (lib == of_app)]
                ok &= bool(its)
                for n, (where, by) in sorted(unknown_reads(lib, its).items()):
                    ok = False
                    print(f"  READ BUT NEVER SENT: {n} at {sorted(where)[:8]} ({' '.join(sorted(by)[:4])}): a run in app/mirror.h, or OWN")
        if node:
            recs = sorted(map(str, Path(tmp).glob("*.rec")))
            wasm = ROOT / f"clients/mirror/build/steps/mirror_{ed}.wasm"
            with ThreadPoolExecutor(WORK) as ex:
                res = list(ex.map(lambda k: subprocess.run([node, ROOT / "tests/mirror/replay.mjs", wasm, *recs[k::WORK]],
                                                           capture_output=True, text=True), range(WORK if recs else 0)))
            for r in res:
                ok &= r.returncode == 0
                sys.stdout.write(r.stderr)
            n = [sum(int(r.stdout.split()[k]) for r in res if r.stdout) for k in range(3)]
            us = max([float(r.stdout.split()[3]) for r in res if r.stdout], default=0)
            print(f"  over a slow link: {late[0]} frames, {late[1]} left halfway. The browser's build: {n[1]} lists and {n[2]} requests differ; "
                  f"{us:.0f} us a frame")
            ok &= n[0] > 0 and not n[1] and not n[2]
            odd, its = Path(tmp) / "odd", Path(tmp) / "its"
            interpreter(odd, "-O1", "-g", "-DWCORE_GAS=1000000", "-fsanitize=address,undefined", "-fno-sanitize-recover=undefined")
            interpreter(its, "-O3")
            with ThreadPoolExecutor(WORK) as ex:
                res = list(ex.map(lambda j: subprocess.run(j, capture_output=True, text=True),
                                  [[f"{odd}.arm"], [odd, wasm], *([its, wasm, *recs[k::WORK]] for k in range(WORK if recs else 0))]))
            for r in res:
                ok &= r.returncode == 0
                sys.stdout.write(r.stderr[-3000:] + (r.stdout if r.returncode else ""))
            n = [[float(x) for x in r.stdout.split()] for r in res[2:] if not r.returncode]
            same = [int(sum(x[k] for x in n)) for k in range(3)]
            print(f"  in the interpreter: {same[0]} frames, {same[1]} lists and {same[2]} requests differ; {max([x[3] for x in n], default=0):.0f} us a frame")
            ok &= same[0] > 0 and not same[1] and not same[2]
    if not a.scenario and not a.rate:                # random values: native, and the browser's
        with tempfile.TemporaryDirectory() as tmp:
            cc = ["xcrun", "clang"] if platform.system() == "Darwin" else [os.environ.get("CC", "cc")]
            subprocess.run([*cc, "-O1", "-o", f"{tmp}/fuzz", ROOT / "tests/mirror/fuzz.c", "-ldl"], check=True)
            jobs = [[f"{tmp}/fuzz", core, str(k * 60), str(k * 60 + 60)] for k in range(WORK)]
            if node:
                wasm = ROOT / f"clients/mirror/build/steps/mirror_{ed}.wasm"
                jobs += [[node, ROOT / "tests/mirror/fuzz.mjs", wasm, str(k * 30), str(k * 30 + 30)] for k in range(WORK)]
            with ThreadPoolExecutor(WORK) as ex:
                res = list(ex.map(lambda j: subprocess.run(j, capture_output=True, text=True), jobs))
            left = [int(r.stdout.split()[0]) for r in res if not r.returncode]
            print(f"  random values: {sum(int(j[-1]) - int(j[-2]) for j in jobs)} sessions, {sum(left)} frames left halfway")
            for j, r in zip(jobs, res):
                if r.returncode:
                    ok = False
                    print(f"  FAILED ({r.returncode}):", *map(str, j), (r.stdout + r.stderr)[-300:])
        sys.stdout.flush()
        ok &= not subprocess.run([sys.executable, ROOT / "tests/mirror/walk.py", "--seeds", f"0:{WALKS}", *(["--card"] if a.card else [])]).returncode
    print("mirror ok" if ok else "MIRROR FAILED", flush=True)
    return 0 if ok else 1


BANKS = "user_bank.bin user_bank.syx cuts_bank.bin cuts_full.bin cuts_sizes.bin breaks.bin".split()
PACED = {"lib", "prep", "mirrorglobalcard", "mirrorsoundcard", "mirrorsoundprep",    # (a wave comes from the card as the FM-1 draws: in
                                                     # large type at another pace)
         "slicespage"}                               # (the FM-1 says a time in fewer digits there: "0.09 S")
COUNTS = {"VOICES", "STATUS"}                        # (what has sounded and tripped so far: never twice the same)
COSTS = {"prep", "mirrorsoundprep"}                  # these with what the card costs an FM-1 (tests/card/run.sh): samples take time to prepare
CARD_COSTS = dict(FM1B_HOST_LOOP_MS="25", FM1B_HOST_SD_CMD_US="1000", FM1B_HOST_SD_SECTOR_US="500", FM1B_HOST_ERASE_US="40000",
                  FM1B_HOST_SD_OPEN_US="3000", FM1B_HOST_SD_BLOCK_US="500", FM1B_HOST_SD_LEND="1")
STD = {"mirrorsoundsamples", "mirrorglobalmaster"}   # (what these expect the card edition doesn't have: a bank's samples, which are silent there,
                                                     # and the Debug page. Compared all the same)
NO_FILES = {"migrate37", "upload"}                   # (these need a file that run_tests.sh makes first)

if __name__ == "__main__":
    sys.exit(main())
