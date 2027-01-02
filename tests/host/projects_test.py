#!/usr/bin/env python3
# SPDX-License-Identifier: MPL-2.0
"""Single projects over SysEx (app/projio.c, docs/PROJECT-TRANSFER.md) against the firmware in the simulator, on the
FM-1's own store (fm1-base host/nor_store.c) and, for the card build, a card: no project lost or mixed, whatever goes
wrong and whenever.
   tests/host/projects_test.py NAME_host_nor OUTDIR [--full] [TEST ..]
--full: with a card, after a power cut at each write another at every write of the next start, not at each 23rd; and more
noise and bad links (half an hour)."""
import os, random, shutil, struct, subprocess, sys, zlib
from concurrent.futures import ThreadPoolExecutor
from loom_projects import *
from projects_sim import *

ARGS = [a for a in sys.argv[1:] if a != "--full"]
BIN, OUT, ONLY = ARGS[0], os.path.abspath(ARGS[1]), ARGS[2:]
FULL = "--full" in sys.argv
SD = "card" in os.path.basename(BIN)
HERE = os.path.dirname(os.path.abspath(__file__))
FIX = HERE + "/../fixtures"
PROJ = "/FM1/FM-1_16/PROJ"
JOURNAL = 0xE1000                       # (fm1-base device/backup.c RS_REC)
NAMES = names_pack([(3, 48213, 0x5A214C10, b"/samples/kicks/909 long.wav"), (17, 912344, 0x5A214C11, b"/samples/loops/break 2.wav"),
                    (31, 7, 0x5A214C12, b"/" + b"n" * 238), (128, 0, 0, b"/samples/piano/upright.sfz"), (135, 0, 0, b"/a.sfz")])
NONE8 = [b""] * 8
bad = 0


def check(what, ok):
    global bad
    bad += not ok
    print(("  ok   " if ok else "  FAIL ") + what, flush=True)


def refused(fn):
    try:
        fn()
    except Refused as e:
        return CODES[e.rc]
    except Lost:
        return "LOST"
    return None


class Place:
    """a folder with an FM-1's flash and card in it"""
    n = 0

    def __init__(self, base=None, name=None):
        Place.n += 1
        self.dir = f"{OUT}/{name or Place.n}"
        os.makedirs(self.dir, exist_ok=True)
        self.nor, self.card = self.dir + "/nor", self.dir + "/card" if SD else None
        for a, b in ((base and base.nor, self.nor), (base and base.card, self.card)):
            if b and a:
                shutil.copyfile(a, b)
            elif b and os.path.exists(b):
                os.remove(b)
        if SD and not base:
            with open(self.card, "wb") as f:
                f.truncate(8 << 20)
            subprocess.run(["mformat", "-i", self.card, "-v", "TEST", "::"], check=True)

    def sim(self, **env):
        return Sim(BIN, self.dir, self.nor, self.card, env)

    def script(self, lines, **env):
        """a run that isn't talked to: (its exit code, the frames it sent, what it printed)"""
        p, e = self.dir + "/run.xy", {k: v for k, v in os.environ.items() if not k.startswith("FM1B_")}
        open(p, "w").write("\n".join(lines) + "\nsysex_out\n")
        e.update(FM1B_NOR=self.nor, **{k: str(v) for k, v in env.items()})
        if SD:
            e["FM1B_SD_IMAGE"] = self.card
        r = subprocess.run([BIN, p, self.dir], capture_output=True, text=True, env=e)
        return r.returncode, [bytes.fromhex(x.split("<")[1]) for x in r.stdout.split("\n") if x.startswith("  sysex<")], r.stdout

    def done(self):
        shutil.rmtree(self.dir, ignore_errors=True)

    def files(self):
        """the names in the card's projects' folder"""
        if not SD:
            return []
        r = subprocess.run(["mdir", "-b", "-i", self.card, "::" + PROJ], capture_output=True, text=True).stdout
        return [x.rsplit("/", 1)[1] for x in r.split()]


def raw(sim, slot, out):
    """the slot's seven objects as they are saved, read past projio.c: the flash's, or the card's files"""
    sim.do(f"storesave {out}/store.bin")
    o = store_read(f"{out}/store.bin")
    if not SD:
        return o[2 + 7 * slot:9 + 7 * slot]
    r = []
    for k in range(7):
        f = f"{out}/part.bin"
        if os.path.exists(f):
            os.remove(f)
        if subprocess.run(["mcopy", "-n", "-i", sim.card, f"::{PROJ}/S{slot + 1}K{k}", f], capture_output=True).returncode:
            r.append(b"")
            continue
        b = open(f, "rb").read()
        assert struct.unpack_from("<I", b)[0] == zlib.crc32(b[4:]), "a file's sum"
        r.append(b[4:])
    return r


# ---- what the tests start from: slot 1 a small project, slot 2 a big one and open, slot 3 empty; and projects to send
def make():
    p = Place(name="base")
    with p.sim() as s:
        a = App(s.wire)
        s.do("projnew", "bpm 97", "wait 20", "patnoise 3", "wait 20", "projsave 1", "wait 100")
        new = a.read(0)[1]
        s.do("projnew", "bpm 88", "wait 20", "projsave 1", "wait 100")
        tiny = a.read(0)[1]
    p = Place(name="base")
    with p.sim() as s:
        a = App(s.wire)
        s.do("projnew", "bpm 120", "wait 20", "projsave 1", "wait 20", "projnew")
        for bpm, seed in ((50, 5), (60, 6), (70, 8), (133, 7)):   # (older copies of it in the flash too, in any order)
            s.do(f"bpm {bpm}", "wait 20", f"patnoise {seed}", "wait 20", "projsave 2", "wait 20")
        if SD:
            m = a.stat(0)["mark"]
            s.do("wait 2100")
            a.write(0, a.read(0)[1][:7] + [names_pack([(5, 9, 9, b"/samples/old.wav")])], m)
        old = [a.read(k)[1] for k in range(3)]
    if SD:
        new[7] = NAMES
    return p, old, new, tiny


BASE, OLD, NEW, TINY = make()
MARK = [mark(x) for x in OLD]


def wrong(got, want):
    """the parts that are others (the settings without what is the FM-1's own)"""
    def own(p):
        return bytes(x & OWN.get(i, 255) for i, x in enumerate(p))
    return [k for k in range(8) if (own(got[k]) != own(want[k]) if not k else got[k] != want[k])]


# ---- 1. the documented exchange, byte for byte
def test_vectors():
    d, ask, want = Place(BASE), [], []
    newest = None
    for l in open(FIX + "/projects_tiny.txt"):
        if l[0] in "<>":
            (ask if l[0] == ">" else want).append(bytes.fromhex(l[2:]))
    with d.sim() as s:
        newest = App(s.wire).hello()["newest"]
        for q, w in zip(ask, want):
            if SD and q[5] == HELLO:                    # (the edition, the slots, a card)
                continue
            g = s.wire(q)
            if w[5] == HELLO | 64:                      # (the newest format is this build's)
                b = bytearray(w[5:-2])
                b[-1] = newest
                w = w[:5] + bytes(b) + bytes([-sum(b) & 127, 0xF7])
            if g != [w]:
                check(f"vectors: {q.hex(' ')}: {g[0].hex(' ') if g else None}, not {w.hex(' ')}", False)
                break
        else:
            check(f"vectors: {len(ask)} requests, answered byte for byte", True)
    d.done()


# ---- read and written
def test_plain():
    d = Place(BASE)
    with d.sim() as s:
        s.card, a = d.card, App(s.wire)
        h = a.hello()
        check(f"hello {h}", (h["version"], h["sd"], h["slots"], h["open"], h["max"], h["parts"], h["writes"]) ==
              (1, int(SD), 16 if SD else 3, 1, D, 8, 1))
        for k in (0, 1):
            check(f"slot {k + 1} read: what is saved there", a.read(k)[1][:7] == raw(s, k, d.dir) and a.stat(k)["mark"] == MARK[k])
        m = a.write(0, NEW, MARK[0])
        check("slot 1 replaced: the mark the app works out, its parts as sent", m == mark(NEW) and not wrong(a.read(0)[1], NEW))
        r = raw(s, 0, d.dir)
        check("... and as they are saved; the save count 1, not the slot used last", not wrong(r + [NEW[7]], NEW) and r[0][36:40] == b"\1\0\0\0")
        check("... said on the screen, the open one untouched", s.value("projslot") == 2 and s.value("tempo") == 133 and a.stat(1)["mark"] == MARK[1])
        s.do("projload 1", "wait 20")
        check("... and it opens", s.value("tempo") == 97 and s.value("dirty") == 0)
        s.do("projload 2", "wait 20")
        m = a.stat(0)["mark"]
        check("slot 1 emptied", a.write(0, NONE8, m) == 0 and not a.stat(0)["there"] and not any(raw(s, 0, d.dir)))
        check("... filled again", a.write(0, NEW, 0) == mark(NEW))
        check("the open slot is not emptied", refused(lambda: a.write(1, NONE8, a.stat(1)["mark"])) == "ARG")
        m = a.write(1, NEW, a.stat(1)["mark"])
        st = a.stat(1)
        check("the open slot replaced: it opens at once", s.value("tempo") == 97 and st["mark"] == m and st["open"] and not st["unsaved"] and
              st["parts"][1:] == table(NEW)[1:])
        s.do("projnew", "bpm 77", "wait 20", "projsave 1", "wait 2100")
        check("saved on the FM-1: the samples' names it had are gone with it" if SD else "saved on the FM-1", a.stat(0)["bpm"] == 77 and
              not [x for x in names_unpack(a.read(0)[1][7]) if x[0] < 128])   # (the instruments' stay with a new project)
        sh = a.stat(SHARED)
        check("presets and kits: read, not written", len(a.read(SHARED)[1]) == 8 and sh["mark"] == 0 and refused(lambda: a.write(SHARED, NEW, 0)) == "ARG")
    with d.sim() as s:
        a = App(s.wire)
        check("after a restart as before it", a.stat(0)["bpm"] == 77 and a.read(1)[1][1:] == NEW[1:])
    d.done()


# ---- 2, 3. the power cut at every write, and at every write of the next start
def frames_of(d, slot, parts, old):
    """the frames of a whole write, and the flash's and the card's writes it takes"""
    f = []
    with d.sim() as s:
        a = App(lambda x: (f.append(x), s.wire(x))[1])
        n0, c0 = s.value("nor_ops"), s.value("sd_writes") if SD else 0
        m = a.write(slot, parts, old)
        s.do("wait 20")
        return f, m, s.value("nor_ops") - n0, (s.value("sd_writes") if SD else 0) - c0


def state(d, **env):
    """the next power-on: (exit code, the slots' marks, what it printed)"""
    rc, f, text = d.script(["wait 300"] + [x for k in range(3) for x in ("sysex " + frame(STAT, k + 1, [k]).hex(), "wait 250")], **env)
    m = {p[2][1]: rdnum(p[2], 7, 5) if not p[2][2] & 8 else -1 for p in map(parse, f) if p and p[0] == STAT | 64 and not p[2][0]}
    return rc, m, text


def clean(d):
    """nothing left over: the journal erased, no half-received file"""
    return open(d.nor, "rb").read()[JOURNAL:JOURNAL + 4096] == b"\xFF" * 4096 and "PUT" not in d.files()


def cut_case(job):
    slot, frames, good, others, which, n, torn, parts, old = job
    d, r = Place(BASE, f"cut-{slot}-{which}-{n}-{torn}-{'e' if not any(parts) else ''}{int(old != 0)}"), dict(old=0, new=0, starts=0, err=[])
    torn = {"FM1B_NOR_TORN": "1"} if torn else {}
    try:
        rc, _, text = d.script(["wait 300", f"{which}_cut {n}"] + [x for f in frames for x in ("sysex " + f.hex(), "wait 3")] + ["wait 40"], **torn)
        if rc != 75:
            r["err"].append(f"{which} {n}: no cut ({rc}) {text[-300:]}")
            return r
        was = Place(d, os.path.basename(d.dir) + "-was")
        cuts = [(None, 0)]
        for w in ("NOR", "SD") if SD else ("NOR",):
            k = 0
            while True:                                 # (and again, at each write of the start after)
                e = Place(was, os.path.basename(d.dir) + "-again")
                rc, _, _ = state(e, **{f"FM1B_{w}_CUT": k}, **torn)
                if rc != 75:
                    e.done()
                    break
                cuts.append((w, k))
                k += 1 if FULL or not SD else 23
        for w, k in cuts:
            e = Place(was, os.path.basename(d.dir) + "-again")
            if w:
                state(e, **{f"FM1B_{w}_CUT": k}, **torn)
            rc, m, text = state(e)
            r["starts"] += 1
            if rc or len(m) != 3 or m[slot] not in good or any(m[o] != v for o, v in others.items()) or not clean(e):
                r["err"].append(f"{which} {n}, then {w} {k}: rc {rc}, {m} {clean(e)} {e.files()}")
                if len(r["err"]) > 3:
                    return r
            r["new" if m.get(slot) in good[1:] else "old"] += 1
            if (w, k) == (None, 0):                     # the app back: it finishes, or finds it done
                with e.sim() as s:
                    a = App(s.wire)
                    if m.get(slot) == good[0]:
                        a.write(slot, parts, good[0])
                    if any(k or slot != 1 for k in wrong(a.read(slot)[1], parts)):   # (the open one's settings: tidied)
                        r["err"].append(f"{which} {n}: sent again, not the same")
                    if any(parts):
                        s.do(f"projload {slot + 1}", "wait 20")
                        if s.value("tempo") != 97 or s.value("projslot") != slot + 1:
                            r["err"].append(f"{which} {n}: it does not open")
            e.done()
        was.done()
    except Exception as x:
        r["err"].append(f"{which} {n}: {type(x).__name__} {str(x)[-400:]}")
    d.done()
    return r


def test_cuts():
    with ThreadPoolExecutor(os.cpu_count() or 4) as pool:
        for what, slot, parts in (("another slot", 0, NEW), ("the open slot", 1, NEW), ("an empty slot", 2, NEW), ("a slot emptied", 0, NONE8)):
            d = Place(BASE)
            frames, m, nops, cops = frames_of(d, slot, parts, MARK[slot])
            d.done()
            good = [MARK[slot], m, mark(parts)]
            others = {k: MARK[k] for k in range(3) if k != slot}
            jobs = [(slot, frames, good, others, "nor", n, t, parts, MARK[slot]) for n in range(nops) for t in (0, 1)]
            jobs += [(slot, frames, good, others, "sd", n, 0, parts, MARK[slot]) for n in range(cops)]
            rs = list(pool.map(cut_case, jobs))
            err = [e for r in rs for e in r["err"]]
            old, new = sum(r["old"] for r in rs), sum(r["new"] for r in rs)
            for e in err[:6]:
                print("      ", e)
            check(f"{what}: the power cut at each of {nops} writes of the flash{f' and {cops} of the card' if SD else ''}, then at the next start's: "
                  f"{old + new} times on, {old} the old one, {new} the new one, never another; nothing left over", not err and old and new)


# ---- 4. the link cut after every frame
def test_link_cut():
    d = Place(BASE)
    frames = frames_of(d, 0, NEW, MARK[0])[0]
    d.done()

    def one(i):
        d = Place(BASE)
        with d.sim() as s:
            for f in frames[:i]:
                s.wire(f)
            s.do("usb unplug", "wait 50", "usb plug", "wait 4000")
            a = App(s.wire)
            before = a.stat(0)["mark"]
            n = a.sent
            a.write(0, NEW, before)
            n = a.sent - n
            r = before in (MARK[0], mark(NEW)) and not wrong(a.read(0)[1], NEW), n
        d.done()
        return r
    with ThreadPoolExecutor(os.cpu_count() or 4) as pool:
        r = list(pool.map(one, range(len(frames))))
    check(f"the link cut after each of {len(frames)} frames: the old one there, the same BEGIN goes on and ends it",
          all(x[0] for x in r) and sum(x[1] < len(frames) for x in r) > len(frames) * 3 // 4)
    d = Place(BASE)                                      # another project comes, once the first app is silent
    with d.sim() as s:
        a = App(s.wire)
        for f in frames[:9]:
            s.wire(f)
        check("another app meanwhile: BUSY", refused(lambda: a.write(0, TINY, MARK[0])) == "BUSY" and refused(lambda: a.write(2, TINY, 0)) == "BUSY")
        s.do("wait 3100")
        check("... and after 3 s of silence its turn", a.write(2, TINY, 0) == mark(TINY) and a.stat(0)["mark"] == MARK[0])
        check("... the first one's session is over", parse(s.wire(frames[9])[0])[2][0] == NONE and a.stat(0)["mark"] == MARK[0])
    d.done()


# ---- 5. frames lost, doubled, swapped, short
def test_link_bad():
    d = Place(BASE)
    frames = frames_of(d, 2, NEW, 0)[0]
    d.done()
    d = Place(BASE)
    with d.sim() as s:
        ok, n = True, 0
        for i, f in enumerate(frames):
            for at in range(3, len(f) - 3, 3) if f[5] in (BEGIN, DATA, END) else ():   # (a packet of three bytes missing)
                g = s.frames("sysex " + (f[:at] + f[at + 3:]).hex())
                ok &= all(not parse(x) or parse(x)[2][0] != OK for x in g)
                n += 1
            if f[5] == DATA and i + 1 < len(frames) and frames[i + 1][5] == DATA:      # (the next one before it)
                ok &= parse(s.wire(frames[i + 1])[0])[2][0] == ORDER
            a = parse(s.wire(f)[0])
            ok &= a[2][0] == OK
            b = parse(s.wire(f)[0])                      # (and once more: BEGIN, DATA, END the same answer)
            ok &= a == b
        st = App(s.wire)
        check(f"each of {len(frames)} frames sent with three bytes missing ({n} times), before its turn, twice: nothing wrong taken",
              ok and not wrong(st.read(2)[1], NEW) and st.stat(0)["mark"] == MARK[0])
    d.done()

    def one(seed):
        r, d, late = random.Random(seed), Place(BASE), []
        with d.sim() as s:
            def harm(x):
                c = r.random()
                k = 1 + 3 * r.randrange(len(x) // 3 - 1)
                return [] if c < .08 else [x, x] if c < .14 else [x[:k] + x[k + 3:]] if c < .2 else [x]

            def wire(f):
                out = []
                for g in harm(f):
                    for x in s.wire(g, 100):
                        out += harm(x)
                if r.random() < .1 and out:
                    late.append(out.pop())
                elif late:
                    out.insert(0, late.pop())
                if not out:
                    s.do("wait 1500")
                return out
            App(wire, tries=14).write(0, NEW, MARK[0])
            a = App(s.wire)
            ok = not wrong(a.read(0)[1], NEW) and a.stat(1)["mark"] == MARK[1]
        d.done()
        return ok
    n = 300 if FULL else 60
    with ThreadPoolExecutor(os.cpu_count() or 4) as pool:
        r = list(pool.map(one, range(n)))
    check(f"{n} bad links, a fifth of the frames harmed each way: whole in the end", all(r))


# ---- 6. playing
def test_playing():
    d = Place(BASE)
    with d.sim() as s:
        a = App(s.wire)
        for how, on, off in (("playing", ["tap PLAY", "wait 100", "expect playing 1"], ["tap PLAY", "wait 300", "expect playing 0"]),
                             ("recording", ["press REC", "tap PLAY", "release REC", "wait 100", "expect rec 1"],
                              ["tap PLAY", "wait 300", "expect playing 0", "tap REC", "wait 100", "expect rec 0"])):
            m = a.stat(0)["mark"]
            s.do(*on)
            st, p = a.read(0)
            check(f"{how}: read, not written", st["mark"] == m == mark(p) and a.hello()["playing"] and refused(lambda: a.write(0, NEW, m)) == "PLAYING")
            s.do(*off)
            b = a.ask(BEGIN, bytes([0]) + num(m, 5) + b"".join(num(n, 2) + num(c, 5) for n, c in table(NEW)))
            s.do(*on)
            f = bytes([b[1]]) + num(0, 3) + pack(NEW[0][:D])
            x = refused(lambda: a.ask(DATA, f))
            s.do(*off)
            at, img, ends = 0, b"".join(NEW), [sum(map(len, NEW[:k + 1])) for k in range(8)]
            while at < len(img):
                n = min(D, next(e for e in ends if e > at) - at)
                at = rdnum(a.ask(DATA, bytes([b[1]]) + num(at, 3) + pack(img[at:at + n])), 1, 3)
            s.do(*on)
            y = refused(lambda: a.ask(END, [b[1], 0]))
            s.do(*off)
            check(f"{how} begun in the middle: DATA and END wait, then go on", x == y == "PLAYING" and a.ask(END, [b[1], 0])[0] == OK and
                  not wrong(a.read(0)[1], NEW))
            a.write(0, TINY, a.stat(0)["mark"])
    d.done()


# ---- 7. the open project with changes that aren't saved
def test_open():
    d = Place(BASE)
    with d.sim() as s:
        a = App(s.wire)
        s.do("bpm 140", "wait 20", "expect dirty 1")
        check("unsaved changes: told, and asked before they go", a.stat(1)["unsaved"] and a.stat(1)["mark"] == MARK[1] and
              refused(lambda: a.write(1, NEW, MARK[1])) == "UNSAVED" and s.value("tempo") == 140)
        b = a.ask(BEGIN, bytes([1]) + num(MARK[1], 5) + b"".join(num(n, 2) + num(c, 5) for n, c in table(NEW)))
        check("... the session is still there, all of it received", rdnum(b, 2, 3) == sum(map(len, NEW)))
        f = frame(END, 77, [b[1], 1])
        x, y = s.wire(f), s.wire(f)
        check("... with a yes: replaced and open; the same END again, the same answer", x == y and parse(x[0])[2][0] == OK and
              s.value("tempo") == 97 and s.value("dirty") == 0 and a.read(1)[1][1:] == NEW[1:])
        check("... and the other one as it was", a.stat(0)["mark"] == MARK[0])
    d.done()


# ---- 8. somebody at the FM-1 meanwhile
def test_person():
    def half(a, slot, parts, old, upto=1.0):
        b = a.ask(BEGIN, bytes([slot]) + num(old, 5) + b"".join(num(n, 2) + num(c, 5) for n, c in table(parts)))
        img, ends, at = b"".join(parts), [sum(map(len, parts[:k + 1])) for k in range(8)], 0
        while at < len(img) * upto:
            n = min(D, next(e for e in ends if e > at) - at)
            at = rdnum(a.ask(DATA, bytes([b[1]]) + num(at, 3) + pack(img[at:at + n])), 1, 3)
        return b[1]
    for upto in (0.5, 1.0):
        part = "half of it here" if upto < 1 else "all of it here"
        d = Place(BASE)
        with d.sim() as s:
            a = App(s.wire)
            half(a, 0, NEW, MARK[0], upto)
            s.do("bpm 111", "wait 20", "projsave 1", "wait 20")
            m = a.stat(0)["mark"]
            check(f"{part}, the same slot saved on the FM-1: that stays", m not in (MARK[0], mark(NEW)) and
                  refused(lambda: a.write(0, NEW, MARK[0])) == "CHANGED" and a.stat(0)["mark"] == m and a.stat(0)["bpm"] == 111)
        d.done()
        d = Place(BASE)
        with d.sim() as s:
            a = App(s.wire)
            half(a, 0, NEW, MARK[0], upto)
            s.do("bpm 112", "wait 20", "projsave 3", "wait 20")
            ok = a.write(0, NEW, MARK[0]) == mark(NEW) and a.stat(2)["bpm"] == 112 and a.stat(1)["mark"] == MARK[1]
            check(f"{part}, another slot saved: both there", ok)
        d.done()
        d = Place(BASE)
        with d.sim() as s:
            a = App(s.wire)
            half(a, 0, NEW, MARK[0], upto)
            s.do("projload 1", "wait 20", "expect tempo 120")
            m = a.stat(0)["mark"]
            x = refused(lambda: a.write(0, NEW, MARK[0]))
            check(f"{part}, the same slot opened: replaced, and open still; or told that it changed", (x is None and s.value("tempo") == 97 and
                  s.value("projslot") == 1) or (x == "CHANGED" and m != MARK[0] and a.stat(0)["mark"] == m))
            check("... the one that was open as it was", a.stat(1)["mark"] == MARK[1])
        d.done()
        d = Place(BASE)
        with d.sim() as s:
            a = App(s.wire)
            half(a, 0, NEW, MARK[0], upto)
            s.do("tap GLO", "tap SEL", "row PROJECT 1", "tap REC", "wait 50", "expect ask 1")
            x = refused(lambda: a.write(2, TINY, 0))
            y = refused(lambda: a.write(0, NEW, MARK[0])) if upto == 1 else "BUSY"
            s.do("tap SEL", "wait 100", "expect ask 0")
            check(f"{part}, the slot deleted on the FM-1: BUSY while it asks, then CHANGED, and gone", x == y == "BUSY" and not a.stat(0)["there"] and
                  refused(lambda: a.write(0, NEW, MARK[0])) == "CHANGED" and not a.stat(0)["there"])
            check("... and the app may fill it, asked again", a.write(0, NEW, 0) == mark(NEW))
        d.done()
    d = Place(BASE)
    with d.sim() as s:
        a = App(s.wire)
        sess = half(a, 1, NEW, MARK[1], .3)
        s.do("bpm 141", "wait 20", "expect dirty 1")
        at, ok = None, True
        for _ in range(16):                             # (8 s: autosave is due after 3)
            s.do("wait 500")
            ok &= a.ask(DATA, bytes([sess]) + num(0, 3) + pack(NEW[0][:D]))[0] == OK
        ok &= s.value("dirty") == 1
        s.do("wait 8000")
        check("autosave waits while a project comes, and saves once it has stopped coming", ok and s.value("dirty") == 0 and a.stat(1)["bpm"] == 141)
        check("... and the app's old mark is no good any more", refused(lambda: a.write(1, NEW, MARK[1], 1)) == "CHANGED" and a.stat(1)["bpm"] == 141)
    d.done()


# ---- 9. no room
def full(n):
    """a project of n whole objects, as the store sees one (its music makes no sense)"""
    k1 = struct.pack("<4I", 2, 9, 9, (3840 - 4) * (n - 1) - 12)
    return [NEW[0]] + [k1 + bytes(3840 - 16)] + [struct.pack("<I", 2) + bytes(3840 - 4)] * (n - 2) + [b""] * (7 - n) + [b""]


def test_room():
    if SD:
        d = Place(BASE)                                  # a card with no room
        with d.sim() as s:
            a = App(s.wire)
            open(d.dir + "/fill", "wb").write(bytes(7 << 20))
            s.do(f"fput {d.dir}/fill /fill1")
            k = 1
            for size in (512 << 10, 64 << 10, 16 << 10, 4 << 10):
                while True:
                    open(d.dir + "/fill", "wb").write(bytes(size))
                    try:
                        s.do(f"fput {d.dir}/fill /f{k}")
                    except AssertionError:
                        break
                    k += 1
            x = refused(lambda: a.write(0, NEW, MARK[0]))
            check(f"a full card: {x}, nothing changed", x == "FLASH" and a.stat(0)["mark"] == MARK[0] and a.stat(1)["mark"] == MARK[1])
        check("... nothing left over", clean(d))
        with d.sim() as s:
            a = App(s.wire)
            check("... nor after a restart", a.stat(0)["mark"] == MARK[0] and a.stat(1)["mark"] == MARK[1])
        d.done()
        return
    d = Place(BASE)
    with d.sim() as s:
        a = App(s.wire)
        room = 20 - sum(1 for p in OLD[0] + OLD[1] if p)
        a.write(0, full(7), MARK[0])
        room -= 7 - sum(1 for p in OLD[0] if p)
        check(f"three big projects don't fit: ROOM, nothing changed ({room} sectors free)", room < 14 and a.write(2, full(7), 0) != 0 if room >= 7 else
              refused(lambda: a.write(2, full(7), 0)) == "ROOM" and not a.stat(2)["there"] and a.stat(1)["mark"] == MARK[1])
        m = a.stat(0)["mark"]
        x = refused(lambda: a.write(0, full(7), m ^ 0))
        check(f"no room for the old one and the new one together: {x}, the old one stays", x == "ROOM" and a.stat(0)["mark"] == m and a.stat(1)["mark"] == MARK[1])
        check("... emptied first, there is", a.write(0, NONE8, m) == 0 and a.write(0, full(7), 0) != 0)
    d.done()
    d = Place(BASE)                                      # the sectors a project coming holds, wanted by SAVE
    with d.sim() as s:
        a = App(s.wire)
        a.write(0, full(7), MARK[0])
        room = 20 - 7 - sum(1 for p in OLD[1] if p)
        n = min(7, room)
        big = full(n)
        b = a.ask(BEGIN, bytes([2]) + num(0, 5) + b"".join(num(x, 2) + num(c, 5) for x, c in table(big)))
        img, at = b"".join(big), 0
        ends = [sum(map(len, big[:k + 1])) for k in range(8)]
        while at < len(img):
            k = min(D, next(e for e in ends if e > at) - at)
            at = rdnum(a.ask(DATA, bytes([b[1]]) + num(at, 3) + pack(img[at:at + k])), 1, 3)
        s.do("bpm 150", "wait 20", "projsave 2", "wait 20")
        x = refused(lambda: a.ask(END, [b[1], 0]))
        check(f"SAVE takes the sectors a project coming holds ({room} free, {n} taken): saved; END {x}", s.value("dirty") == 0 and a.stat(1)["bpm"] == 150 and
              x == "FLASH" and not a.stat(2)["there"])
        s.do("projload 1", "projload 2", "wait 20")
        check("... and it opens", s.value("tempo") == 150)
    with d.sim() as s:
        a = App(s.wire)
        check("... after a restart too", a.stat(1)["bpm"] == 150 and not a.stat(2)["there"])
    d.done()


# ---- 10. a flash that can't be written; the card pulled out
def test_flash():
    for slot in (0, 1):
        d = Place(BASE)
        f, m, n, _ = frames_of(d, slot, NEW, MARK[slot])
        d.done()

        def one(k):
            d = Place(BASE)
            with d.sim() as s:
                s.do(f"nor_fail {k}")
                rc = None
                for x in f:
                    rc = parse(s.wire(x)[0])[2][0]
                    if rc:
                        break
                s.do("wait 300")
                st = App(s.wire)
                now = refused(lambda: st.stat(slot))    # (HALF until the restart: nothing else is said of it)
                if not now:
                    now = "HALF" if st.stat(slot)["away"] else st.stat(slot)["mark"]
            _, marks, _ = state(d)
            good = {OK: (m, mark(NEW)), HALF: (MARK[slot], mark(NEW))}.get(rc, (MARK[slot],))
            ok = marks.get(slot) in good and all(marks.get(i) == MARK[i] for i in range(3) if i != slot) and clean(d)
            ok &= now in good or (rc == HALF and now == "HALF")
            d.done()
            return ok, rc, f"{k}: {CODES[rc]} {now} {marks}"
        if not n:
            continue
        with ThreadPoolExecutor(os.cpu_count() or 4) as pool:
            r = list(pool.map(one, range(n)))
        for x in [x[2] for x in r if not x[0]][:6]:
            print("      ", x)
        check(f"every write of the flash from the nth on fails, n to {n} ({'the open slot' if slot else 'another slot'}): "
              f"{ {CODES[c]: sum(x[1] == c for x in r) for c in sorted({x[1] for x in r})} }, what END says is what is there", all(x[0] for x in r))


def test_card():
    if not SD:
        return
    d = Place(BASE)
    with d.sim() as s:
        a = App(s.wire)
        s.do("sd out", "wait 300")
        s.do("cardout", "wait 20")
        st = a.stat(0)
        check("the card out: the open one is read, another isn't, none written", a.stat(1)["away"] and st["away"] and not st["there"] and
              a.get(1, 0, 0, 40) == OLD[1][0][:40] and refused(lambda: a.get(0, 0, 0, 40)) == "CARD" and
              refused(lambda: a.write(0, NEW, MARK[0])) == "CARD" and refused(lambda: a.write(1, NEW, a.stat(1)["mark"])) == "CARD" and not a.hello()["card"])
    d.done()
    frames = {}
    for slot in (0, 1):
        d = Place(BASE)
        frames[slot] = frames_of(d, slot, NEW, MARK[slot])
        d.done()

    def one(job):
        slot, n = job
        d, err, last = Place(BASE), "", None
        with d.sim() as s:                               # (every read and write fails from the nth write on, the power staying)
            f, m, _, cops = frames[slot]
            try:
                s.do(f"sd_fail {n}")
                for x in f:
                    g = s.wire(x, 60)
                    last = parse(g[0])[2][0] if g else None
                    if last not in (OK, None):
                        break
                s.do("wait 400", "expect playing 0")
                s.do("bpm 155", "wait 20") if slot else None
            except (AssertionError, PowerCut) as e:
                err = str(e)[-200:]
        with d.sim() as s:
            a = App(s.wire)
            k = [a.stat(i)["mark"] for i in range(3)]
            ok = not err and k[slot] in (MARK[slot], m, mark(NEW)) and all(k[i] == MARK[i] for i in range(3) if i != slot)
            r = a.read(slot)[1]
            ok = ok and (not wrong(r, OLD[slot]) if k[slot] == MARK[slot] else r[1:] == NEW[1:])
        ok = ok and clean(d)
        d.done()
        return ok, k[slot] == MARK[slot], f"slot {slot + 1}, {n}: {err} {last} {[hex(x) for x in k]}"
    with ThreadPoolExecutor(os.cpu_count() or 4) as pool:
        for slot in (0, 1):
            r = list(pool.map(one, [(slot, n) for n in range(0, frames[slot][3])]))
            for x in [x[2] for x in r if not x[0]][:6]:
                print("      ", x)
            check(f"the card out at each of {len(r)} writes ({'the open slot' if slot else 'another slot'}), in again at the next start: the old one "
                  f"{sum(x[1] for x in r)} times, else the new one", all(x[0] for x in r) and 0 < sum(x[1] for x in r) < len(r))


# ---- 11. formats, older projects
def test_formats():
    d = Place(BASE)
    with d.sim() as s:
        a = App(s.wire)
        h = a.hello()

        def fmt(f, magic=b"LOM8"):
            return [NEW[0][:4] + struct.pack("<I", f) + NEW[0][8:]] + NEW[1:]
        r = {f: refused(lambda: a.write(2, fmt(f), a.stat(2)["mark"])) for f in (h["oldest"] - 1, h["oldest"], 38, h["newest"], h["newest"] + 1, 0, 1 << 30)}
        check(f"formats {r}", r == {h["oldest"] - 1: "BAD", h["oldest"]: None, 38: None, h["newest"]: None, h["newest"] + 1: "FORMAT", 0: "BAD", 1 << 30: "FORMAT"})
        check("no project: BAD", refused(lambda: a.write(2, [b"\0" * 200] + NEW[1:], a.stat(2)["mark"])) == "BAD" and
              refused(lambda: a.write(2, [NEW[0], NEW[1][:12] + b"\1\2\3\4" + NEW[1][16:]] + NEW[2:], a.stat(2)["mark"])) == "BAD" and
              a.stat(2)["format"] == h["newest"])
    d.done()
    import glob
    n = k = 0
    for f in [*sorted(glob.glob(FIX + "/store_v*.bin")), FIX + "/store_eight.bin"]:   # (the last: steps of up to eight notes)
        o = store_read(f)
        for slot in range(3):
            p = (o[2 + 7 * slot:9 + 7 * slot] + NONE8)[:7] + [b""]
            if not p[0]:
                continue
            a_, b_ = Place(name="old-a"), Place(name="old-b")
            with a_.sim() as s:                          # as it was: saved in an older LOOM-8's flash
                obj = [b""] * 26
                obj[2:9] = p[:7]
                open(a_.dir + "/s.bin", "wb").write(b"".join(struct.pack("<i", len(x) or -1) + x for x in obj))
                s.do(f"storeload {a_.dir}/s.bin", "projload 1", "wait 50", f"projdump {a_.dir}/dump")
                t = s.value("tempo")
            with b_.sim() as s:                          # and as it comes over SysEx
                a = App(s.wire)
                s.do("projnew", "bpm 61", "wait 20", "projsave 1", "projnew", "projsave 2", "wait 20")
                a.write(0, p, a.stat(0)["mark"])
                at = int(s.do("projload 1", "wait 50", f"projdump {b_.dir}/dump")[-1].split()[2]) + 36
                x, y = (bytearray(open(e.dir + "/dump", "rb").read()) for e in (a_, b_))
                x[at:at + 4] = y[at:at + 4]              # (the save count)
                k += s.value("tempo") == t and x == y
                n += 1
            a_.done(), b_.done()
    check(f"{n} projects of older LOOM-8s, and one with steps of eight notes (tests/fixtures): the same once open as from its own flash", n and k == n)


# ---- 12. nonsense
def test_damaged():
    d = Place(BASE)
    with d.sim() as s:
        a = App(s.wire)

        def begin(slot, tab, old=0):
            return refused(lambda: a.ask(BEGIN, bytes([slot]) + num(old, 5) + b"".join(num(n, 2) + num(c, 5) for n, c in tab)))
        t = table(NEW[:7] + [b""])
        big = [(3840, 1)] * 7 + [(0, 0)]
        names = 32 * 249 + 8 * 241
        want = [("a slot there isn't", (16 if SD else 3, t), "ARG"), ("3,841 bytes", (2, [t[0], (3841, 1)] + t[2:]), "ARG"),
                ("a sum with no bytes", (2, t[:6] + [(0, 5), (0, 0)]), "ARG"), ("names too long", (2, t[:7] + [(names + 1, 1)]), "ARG"),
                ("no settings", (2, [(0, 0)] + t[1:]), "BAD"), ("settings alone", (2, t[:1] + [(0, 0)] * 7), "BAD"), ("a gap", (2, [t[0], t[1], (0, 0), (9, 9)] + [(0, 0)] * 4), "BAD"),
                ("70 bytes of settings", (2, [(70, 1)] + t[1:]), "BAD"), ("names alone", (2, [(0, 0)] * 7 + [(20, 1)]), "BAD" if SD else "ARG"),
                ("another's mark", (0, t, MARK[0] ^ 1), "CHANGED"), ("an empty slot's mark for a full one", (0, t, 0), "CHANGED"), ("all full", (2, big), None)]
        got = [(w, begin(*x), r) for w, x, r in want]
        check(f"tables that make no sense: {[g[1] for g in got]}", all(g == r for _, g, r in got))
        check("... nothing of it kept", [a.stat(k)["mark"] for k in range(3)] == MARK)
        s.do("wait 3100")
        check("names that make no sense are left out" if SD else "(the standard build: no names)", not SD or names_case(a))
        for n in (231, 232, 239) if SD else ():          # (a path goes whole: the card's table has 240 bytes, the last a 0)
            p = NEW[:7] + [names_pack([(k, 77 + k, 99, b"/" + bytes([97 + k]) * (n - 1)) for k in (0, 7, 31)] + [(130, 0, 0, b"/" + b"i" * 230)])]
            m = a.write(5, p, a.stat(5)["mark"])
            subprocess.run(["mcopy", "-n", "-o", "-i", d.card, "::/FM1/FM-1_16/TAB/PROJ6", d.dir + "/tab"], check=True)
            t = open(d.dir + "/tab", "rb").read()
            q = p[:7] + [p[7].replace(b"a" * (n - 1), b"a" * (n - 2) + b"b")]
            check(f"paths of {n} bytes: whole on the card and read back, in the mark to the last byte", m == mark(p) == a.stat(5)["mark"] != mark(q) and
                  a.read(5)[1][7] == p[7] and len(t) == 32 * 256 and all(t[256 * k:256 * k + 240] == (b"/" + bytes([97 + k]) * (n - 1)).ljust(240, b"\0")
                                                                        for k in (0, 7, 31)))
            check("... one whose last byte differs is another project", a.write(5, q, m) == mark(q) and a.read(5)[1][7] == q[7])
        if SD:
            a.write(4, NEW[:7] + [names_pack([(1, 1, 1, b"/" + b"x" * 239), (2, 1, 1, b"/" + b"x" * 238), (129, 0, 0, b"/" + b"y" * 231), (130, 0, 0, b"/" + b"y" * 230)])],
                    a.stat(4)["mark"])
            check("paths a byte too long are left out", [x[0] for x in names_unpack(a.read(4)[1][7])] == [2, 130])
    d.done()

    def noise(seed):
        r, d = random.Random(seed), Place(BASE)
        n, sent = 0, 0
        with d.sim() as s:
            a = App(s.wire)
            tab = b"".join(num(x, 2) + num(c, 5) for x, c in table(NEW))
            sess = 1
            for _ in range(4000 if FULL else 400):
                op = r.choice([0, 1, 1, 2, 2, 3, 3, 4, 4, 4, 4, 5, 6, 7, 40, 63, 65, 127])
                how = r.random()
                ln = {0: 0, 1: 1, 2: 6, 3: 62, 5: 2, 6: 1}.get(op, r.randrange(230)) if how < .8 else r.randrange(400)
                b = bytearray(r.randrange(128) for _ in range(ln))
                if op in (4, 5, 6) and ln and r.random() < .8:
                    b[0] = sess
                if op == 4 and ln > 4 and r.random() < .8:
                    b[1:4] = num(r.choice([0, 0, 192, 384]), 3)
                if op == 3 and r.random() < .7:
                    b = bytearray(bytes([r.randrange(3)]) + num(r.choice(MARK), 5) + tab)
                    for _ in range(r.randrange(3)):
                        b[r.randrange(6, 62)] = r.randrange(128)
                if op in (1, 2) and ln and r.random() < .8:
                    b[0] = r.choice([0, 1, 2, 126])
                f = bytearray(frame(op & 127, r.randrange(128), b))
                if r.random() < .1:
                    f[r.randrange(5, len(f) - 1)] ^= r.randrange(1, 128)
                for g in s.frames("sysex " + f.hex()):
                    n += 1
                    p = parse(g)
                    if p and p[0] == BEGIN | 64 and p[2][0] == OK:
                        sess = p[2][1]
                sent += 1
                if r.random() < .02:
                    s.do("wait 3100")
            s.do("wait 3100")
            s.frames()                                   # (the noise's last answers)
            ok = a.stat(1)["mark"] == MARK[1]            # (END never comes at the whole length: nothing is written)
            ok &= all(a.stat(k)["mark"] in (MARK[k], 0) for k in (0, 2)) and s.value("tempo") == 133
        d.done()
        return ok, n, sent
    with ThreadPoolExecutor(os.cpu_count() or 4) as pool:
        r = list(pool.map(noise, range(16)))
    check(f"{sum(x[2] for x in r)} frames of noise, {sum(x[1] for x in r)} answered: no slot lost", all(x[0] for x in r))


def names_case(a):
    rec = lambda w, p: names_pack([(w, 1, 2, p)])
    for p7, left in ((rec(3, b"/a.wav") + rec(40, b"/b.wav") + rec(130, b"/c.sfz"), [3, 130]), (rec(3, b""), []),
                     (rec(5, b"/a.wav") + rec(3, b"/b.wav") + rec(6, b"/c.wav"), None), (rec(3, b"/a.wav") + b"\x04\0\0\0\0\0\0\0\0\xFFabc", [3]),
                     (rec(3, b"/a.wav") + b"\x04\0", [3]), (bytes(300), None), (b"\xFF" * 300, None)):
        a.write(4, NEW[:7] + [p7], a.stat(4)["mark"])
        got = [x[0] for x in names_unpack(a.read(4)[1][7])]
        if left is not None and got != left:
            print("      ", p7.hex(), got)
            return False
    return True


# ---- 13. a backup put back meanwhile
def test_restore():
    d = Place(BASE)
    with d.sim() as s:
        a = App(s.wire)
        s.do(f"backup {d.dir}/b.bkp")
        b = a.ask(BEGIN, bytes([0]) + num(MARK[0], 5) + b"".join(num(n, 2) + num(c, 5) for n, c in table(NEW)))
        for at in range(0, 960, D):
            a.ask(DATA, bytes([b[1]]) + num(at, 3) + pack(NEW[0][at:at + D]))
        s.do(f"restore {d.dir}/b.bkp", "wait 300", "expect restore_rc 0")
        check("a backup put back while a project comes: the session is over, the backup's projects there",
              refused(lambda: a.ask(DATA, bytes([b[1]]) + num(960, 3) + pack(NEW[0][960:960 + min(D, len(NEW[0]) - 960)]))) == "NONE" and
              [a.stat(k)["mark"] for k in range(2)] == MARK[:2] and clean(d))
        check("... and a new one works", a.write(0, NEW, MARK[0]) == mark(NEW))
    d.done()


# ---- 14. over Bluetooth
def test_bluetooth():
    d = Place(BASE)
    with d.sim() as s:
        s.do("wait 1000", "ble connect", "wait 1500")
        a = App(s.wire)
        s.ble = 1
        check("over Bluetooth: read", a.hello()["writes"] and a.read(0)[1] == OLD[0] and a.stat(1)["mark"] == MARK[1])
        check("... and written", a.write(0, NEW, MARK[0]) == mark(NEW) and not wrong(a.read(0)[1], NEW))
        ask = lambda c, *x: s.wire(b"\xF0" + HEAD[:3] + bytes([c, *x]) + b"\xF7", 100)
        check("the commands that read answer there, those that write don't", len(ask(1)) == 1 and not any(ask(c) for c in range(2, 15)) and not ask(31, 0) and not ask(40))
        m = a.stat(2)["mark"]
        s.do("sysex_ble " + frame(STAT, 9, [0]).hex(), "wait 3", "ble disconnect", "wait 2100", "ble connect", "wait 1500")
        s.frames()
        check("the link gone with an answer on its way, and back: on as before", a.stat(2)["mark"] == m and a.hello()["version"] == 1)
        s.ble = 0
        b = a.ask(BEGIN, bytes([2]) + num(0, 5) + b"".join(num(n, 2) + num(c, 5) for n, c in table(NEW)))
        s.ble = 1
        check("one computer on the cable and one on Bluetooth: the second is told to wait", refused(lambda: a.write(0, TINY, mark(NEW))) == "BUSY")
        s.ble = 0
        check("... and the first goes on", a.write(2, NEW, 0) == mark(NEW))
    d.done()


if __name__ == "__main__":
    for name, fn in list(globals().items()):
        if name.startswith("test_") and (not ONLY or name[5:] in ONLY):
            print(name[5:])
            try:
                fn()
            except (AssertionError, Lost, Refused, PowerCut) as e:
                check(f"{name[5:]}: {type(e).__name__}: {str(e)[-1500:]}", False)
    print(f"{bad} bad" if bad else "all ok")
    sys.exit(bool(bad))
