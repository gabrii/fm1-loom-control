#!/usr/bin/env python3
# SPDX-License-Identifier: MPL-2.0
"""What SPOOL-8 has more than LOOM-8, in a project read and replaced over SysEx (app/projio.c, projects_test.py): steps of
five to eight notes, FOLLOWS "chord" and tartan's "notes", byte for byte; and the Live Control Protocol (app/controller.c)
on the same link meanwhile.   projects_fork_test.py NAME_host_nor OUTDIR"""
import os, random, shutil, subprocess, sys
from projects_sim import Sim, store_read
from loom_projects import *

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
BIN, OUT = os.path.abspath(sys.argv[1]), os.path.abspath(sys.argv[2])
SD = "card" in os.path.basename(BIN)
bad = 0


def check(what, ok):
    global bad
    bad += not ok
    print(("  ok   " if ok else "  FAIL ") + what, flush=True)


def sim(name):
    d = f"{OUT}/{name}"
    shutil.rmtree(d, ignore_errors=True)
    os.makedirs(d)
    card = d + "/card" if SD else None
    if SD:
        with open(card, "wb") as f:
            f.truncate(8 << 20)
        subprocess.run(["mformat", "-i", card, "-v", "TEST", "::"], check=True)
    s = Sim(BIN, d, d + "/nor", card)
    s.do("wait 300")
    return s, d


def own(p):
    return bytes(x & OWN.get(i, 255) for i, x in enumerate(p))


def same(got, want):
    return own(got[0]) == own(want[0]) and got[1:] == want[1:]


def wide():
    """chords of five to eight notes, the widest and the outermost too: {(track, pattern, step): notes, low to high}"""
    r, c = random.Random(8), {(3, 1, 1): [60, 64, 67, 71, 74], (3, 1, 2): [1, 5, 8, 12, 15, 19, 22, 25], (3, 1, 3): [103, 107, 110, 114, 117, 121, 124, 127]}
    for k in range(40):
        lo = r.randrange(1, 104)
        c[2 + k % 3, 1 + k % 8, 4 + k // 3] = [lo] + sorted(r.sample(range(lo + 1, lo + 25), r.randrange(4, 8)))
    return c


def notes_ok(s, chords):
    """the steps of the first pattern, as the sequencer reads them"""
    for (t, p, i), n in chords.items():
        if p == 1:
            s.do(*(f"expect noteat {t} 1 {i} {k + 1} {x}" for k, x in enumerate(n + [0] * (8 - len(n)))))
    return True


def test_wide():
    s, d = sim("wide")
    c = wide()
    with s:
        a = App(s.wire)
        s.do("projnew", "bpm 97", "wait 20", *(f"chord {t} {p} {i} 2 " + " ".join(map(str, n)) for (t, p, i), n in c.items()),
             "param 2 brain 5", "wait 20", "projsave 1", "wait 2500")
        m, parts = a.stat(0)["mark"], a.read(0)[1]
        s.do(f"storesave {d}/store.bin")
        check("steps of five to eight notes: read as they are saved", store_read(f"{d}/store.bin")[2:9] == parts[:7] and len(parts[1]) > 100)
        # into an empty slot, which opens like the first; then back into the open one
        check("... put into another slot: the same mark, the same bytes", a.write(1, parts, 0) == m and same(a.read(1)[1], parts))
        s.do("projnew", "bpm 50", "wait 20", "projsave 1", "wait 2500", "projload 2", "wait 100")
        check("... it opens, every note there", s.value("tempo") == 97 and notes_ok(s, c) and s.value("par2.brain") == 5)
        s.do("projload 1", "wait 100")
        check("... over the open slot: it opens at once", a.write(0, parts, a.stat(0)["mark"]) == a.stat(0)["mark"] and
              a.read(0)[1][1:] == parts[1:] and s.value("tempo") == 97 and notes_ok(s, c))
    with Sim(BIN, d, d + "/nor", d + "/card" if SD else None) as s:
        a = App(s.wire)
        s.do("wait 300", "projload 2", "wait 100")
        check("... after a restart too", a.read(0)[1][1:] == a.read(1)[1][1:] == parts[1:] and notes_ok(s, c))


def test_own_modes():
    """a project that LOOM-8 saved meanwhile (scenarios/loom8modes.xy), put into another slot as it is"""
    store = store_read(ROOT + "/tests/fixtures/store_loom8_modes.bin")
    parts = store[2:9] + [b""]
    s, d = sim("modes")
    with s:
        a = App(s.wire)
        check("FOLLOWS chord and tartan's notes, as LOOM-8 kept them: taken, the same bytes", a.write(2, parts, 0) == mark(parts) and same(a.read(2)[1], parts))
        s.do("projload 3", "wait 100", "expect par1.e2 33", "expect par2.brain 5", "expect par3.e1 18", "expect par4.brain 5", "expect par5.e1 4")
        s.do("projsave 3", "wait 2500")
        p = a.read(2)[1]
        check("... saved here and put into a slot again: still there", a.write(1, p, 0) == mark(p) and same(a.read(1)[1], p))
        s.do("projload 2", "wait 100", "expect par2.brain 5", "expect par3.e1 18", "expect par4.brain 5", "expect par5.brain 2")


def test_format():
    f = [l for l in open(ROOT + "/app/app.h") if l.startswith("#define PROJ_FORMAT ")]
    newest = int(f[0].split()[2].rstrip("u"))
    s, _ = sim("format")
    with s:
        a = App(s.wire)
        s.do("projnew", "wait 20", "projsave 1", "wait 2500")
        check(f"the newest format it tells an app, {a.hello()['newest']}, is the one it saves", a.hello()["newest"] == newest == a.read(0)[1][0][4])


HELLO_LCP = bytes([0xF0, 0x7D, 0x4C, 0x50, 1, 1, 1, 0x7F, 0x7F, 30, 0xF7])   # every capability, meters each 30 ms
SELECT = lambda t: bytes([0xF0, 0x7D, 0x4C, 0x50, 1, 3, 2, t, 0xF7])


def test_lcp():
    for link in ("USB", "Bluetooth"):
        s, d = sim("lcp-" + link)
        with s:
            s.do("projnew", "bpm 97", "wait 20", "patnoise 3", "wait 20", "projsave 1", "wait 2500")
            if link == "Bluetooth":
                s.do("ble connect", "wait 1500")
                s.ble = 1
            cmd = "sysex_ble " if s.ble else "sysex "
            n = {"lcp": 0, "harmed": 0, "sent": 0, "lost": 0}

            def wire(f, ms=400):                             # LCP's own among the answers; a command of its own with each ask
                n["sent"] += 1
                q = [cmd + f.hex(), cmd + SELECT(n["sent"] % 8).hex()]
                while ms > 0:
                    got = s.frames(*(q or ["wait 5"]))
                    q = None
                    ours = [x for x in got if x[:4] == b"\xF0\x7D\x46\x4C"]
                    for x in got:
                        n["lcp"] += x[:4] == b"\xF0\x7D\x4C\x50"
                        n["harmed"] += x[-1] != 0xF7 or max(x[1:-1]) > 127 or x[:4] not in (b"\xF0\x7D\x46\x4C", b"\xF0\x7D\x4C\x50")
                    if ours:
                        return ours
                    ms -= 5
                n["lost"] += 1
                return []
            s.frames(cmd + HELLO_LCP.hex(), "wait 50")
            a = App(wire)
            m, parts = a.stat(0)["mark"], a.read(0)[1]
            ok = a.write(2, parts, 0) == m and same(a.read(2)[1], parts)
            check(f"over {link}, a controller's messages with every frame: a project read and put into another slot "
                  f"({n['sent']} asked, {n['lcp']} of LCP's between)", ok and n["lcp"] > 50 and not n["harmed"])
            s.do("wait 50")
            check(f"... every ask answered but {n['lost']}, the controller's last message done too", not n["lost"] and s.value("trk") == n["sent"] % 8 + 1)


def test_theme():
    """a theme written over one of the three (app/controller.c ctl_theme) in the middle of a project that is read, and of one
    that is put into a slot: all of each"""
    lcp = lambda *b: "sysex " + bytes([0xF0, 0x7D, 0x4C, 0x50, 1, *b, 0xF7]).hex()
    dusk = [0x1234 + 977 * i & 0xFFFF for i in range(18)] + [5 | 9 << 8] + [0x7564, 0x6B73, 0, 0, 0]          # ("dusk")
    of3 = lambda w: [b for v in w for b in (v & 127, v >> 7 & 127, v >> 14)]
    theme = [lcp(0x22, 40 + i // 3, i, *of3(dusk[i:i + 3])) for i in range(0, 24, 3)]
    read = [lcp(0x22, 50, 0x60 + k) for k in range(3)]
    s, d = sim("theme")
    with s:
        s.do("projnew", "bpm 97", "wait 20", "patnoise 3", "wait 20", "projsave 1", "wait 2500")
        seen = []
        plain = lambda f: [x for x in s.wire(f) if x[:4] == b"\xF0\x7D\x46\x4C"]
        m, parts = App(plain).stat(0)["mark"], App(plain).read(0)[1]

        def amid(slot):                                      # the link, with the theme written into slot after a few frames
            n = [0]

            def wire(f):
                n[0] += 1
                if n[0] == 6:
                    seen.extend(s.frames(lcp(1, 1, 0x7F, 0x0F, 0), "wait 20", *theme, lcp(0x22, 49, 0x40 + slot)))
                return plain(f)
            return App(wire), n
        a, n = amid(0)
        check("a theme written while a project is read: all of the project", same(a.read(0)[1], parts) and n[0] > 12)
        a, n = amid(1)
        check("... while one is put into a slot: all of it there", a.write(2, parts, 0) == m and same(App(plain).read(2)[1], parts) and n[0] > 12)
        kept = [x for x in seen if x[5:6] == b"\x41" and x[6] == 49]
        check("... and both kept", len(kept) == 2 and not any(x[8] for x in kept))
    with Sim(BIN, d, d + "/nor", d + "/card" if SD else None) as s:
        s.do("wait 300")
        slots = {x[6]: list(x[7:-1]) for x in s.frames(*read, "wait 20") if x[5:6] == b"\x5A"}
        check("... after a restart: the two slots, the third as it was, and the project",
              slots.get(0) == slots.get(1) == of3(dusk) and slots.get(2) not in (None, of3(dusk)) and same(App(s.wire).read(2)[1], parts))


if __name__ == "__main__":
    for name, fn in list(globals().items()):
        if name.startswith("test_"):
            print(name[5:])
            try:
                fn()
            except (AssertionError, Lost, Refused) as e:
                check(f"{name[5:]}: {type(e).__name__}: {str(e)[-1500:]}", False)
    print(f"{bad} bad" if bad else "all ok")
    sys.exit(bool(bad))
