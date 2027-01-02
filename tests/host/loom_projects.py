#!/usr/bin/env python3
# SPDX-License-Identifier: MPL-2.0
"""LOOM-8's projects over SysEx, the app's side: docs/PROJECT-TRANSFER.md written out, to read beside it or to start an app
from. Nothing but Python's own library, and no MIDI: App gets wire(frame), which sends the bytes F0 .. F7 and returns the
frames that came back before the time was up. projects_test.py runs it against the firmware in the simulator."""
import struct, zlib

HEAD = bytes([0x7D, 0x46, 0x4C, 0x2A])
HELLO, STAT, GET, BEGIN, DATA, END, DROP = range(7)
CODES = "OK FRAME ARG NONE ORDER CRC BUSY PLAYING UNSAVED CHANGED ROOM CARD FORMAT BAD FLASH DENIED HALF".split()
OK, FRAME, ARG, NONE, ORDER, CRC, BUSY, PLAYING, UNSAVED, CHANGED, ROOM, CARD, FORMAT, BAD, FLASH, DENIED, HALF = range(17)
D = 192                         # the data bytes of a DATA or of a GET's answer, at most (HELLO tells it)
NPART = 8                       # parts 0 .. 6 the project's objects, 7 LOOM-8 SD's sample names
SHARED = 126                    # the "slot" of the user presets and kits
# the settings' bytes that are the FM-1's own or change as a project is opened: {offset: the bits that count}
OWN = {25: 0, 26: 0, 27: 0, 29: 0, 32: 0x0F, 33: 0, 34: 0x03, 35: 0x78, 36: 0, 37: 0, 38: 0, 39: 0, 41: 0}


def num(v, k):
    """v in k bytes of seven bits, the lowest first"""
    return bytes((v >> 7 * i) & 127 for i in range(k))


def rdnum(b, at, k):
    return sum(b[at + i] << 7 * i for i in range(k))


def pack(d):
    """bytes as SysEx carries them: before each seven, a byte of their top bits"""
    o = bytearray()
    for g in range(0, len(d), 7):
        c = d[g:g + 7]
        o.append(sum((x >> 7) << j for j, x in enumerate(c)))
        o += bytes(x & 127 for x in c)
    return bytes(o)


def unpack(b):
    o = bytearray()
    for g in range(0, len(b), 8):
        c = b[g:g + 8]
        o += bytes(x | ((c[0] >> j) & 1) << 7 for j, x in enumerate(c[1:]))
    return bytes(o)


def frame(op, tag, body=b""):
    b = bytes([op, tag]) + bytes(body)
    return b"\xF0" + HEAD + b + bytes([-sum(b) & 127]) + b"\xF7"


def parse(f):
    """(op, tag, body) of a frame; None: not one of these, or damaged"""
    b = f[5:-1]
    if f[:5] != b"\xF0" + HEAD or f[-1:] != b"\xF7" or len(b) < 3 or max(b) > 127 or sum(b) & 127:
        return None
    return b[0], b[1], b[2:-1]


def table(parts):
    """each part's length and CRC-32; an empty part's are 0 and 0"""
    return [(len(p), zlib.crc32(p) if p else 0) for p in parts]


def mark(parts):
    """what tells two saved projects apart; 0: none there"""
    if not parts[0]:
        return 0
    b = bytearray(parts[0])
    for at, keep in OWN.items():
        b[at] &= keep
    m = zlib.crc32(bytes(b))
    for _, c in table(parts)[1:]:
        m = zlib.crc32(struct.pack("<I", c), m)
    return m or 1


def names_pack(recs):
    """part 7 of [(number, size, date, path)]: 0 .. 31 a sample's, 128 .. 135 an instrument's, in that order"""
    return b"".join(struct.pack("<BIIB", w, size, date, len(p)) + p for w, size, date, p in recs)


def names_unpack(b):
    o, at = [], 0
    while at < len(b):
        w, size, date, n = struct.unpack_from("<BIIB", b, at)
        o.append((w, size, date, b[at + 10:at + 10 + n]))
        at += 10 + n
    return o


class Lost(Exception):
    """no answer: the link, or a LOOM-8 from before these messages"""


class Refused(Exception):
    def __init__(self, op, rc):
        self.op, self.rc = op, rc
        Exception.__init__(self, f"operation {op}: {CODES[rc] if rc < len(CODES) else rc}")


class App:
    """one request at a time, sent again when no answer comes"""
    def __init__(self, wire, tries=6):
        self.wire, self.tries, self.tag, self.sent = wire, tries, 0, 0

    def ask(self, op, body=b"", ok=(OK,), want=None):
        """the answer's bytes from its code on; want: how many an OK has (a shorter one lost some on the way)"""
        want = want or {HELLO: 11, STAT: 12 + 7 * NPART, BEGIN: 5, DATA: 4, END: 7, DROP: 1}[op]
        self.tag = (self.tag + 1) & 127
        for _ in range(self.tries):
            self.sent += 1
            for r in self.wire(frame(op, self.tag, body)):
                p = parse(r)
                if not p or p[:2] != (op | 64, self.tag) or not p[2] or p[2][0] == FRAME:
                    continue
                if len(p[2]) != (want if p[2][0] == OK else 4 if p[2][0] in (ORDER, CRC) else 1):
                    continue
                if p[2][0] not in ok:
                    raise Refused(op, p[2][0])
                return p[2]
        raise Lost(f"operation {op}")

    def hello(self):
        b = self.ask(HELLO)
        return dict(version=b[1], sd=b[2], slots=b[3], open=b[4], playing=b[5] & 1, card=b[5] >> 1 & 1, writes=b[5] >> 2 & 1,
                    held=b[5] >> 3 & 1, max=rdnum(b, 6, 2), parts=b[8], oldest=b[9], newest=b[10])

    def stat(self, slot):
        b = self.ask(STAT, [slot])
        return dict(slot=b[1], there=b[2] & 1, open=b[2] >> 1 & 1, unsaved=b[2] >> 2 & 1, away=b[2] >> 3 & 1, format=b[3],
                    bpm=rdnum(b, 4, 2) / 10, scenes=b[6], mark=rdnum(b, 7, 5),
                    parts=[(rdnum(b, 12 + 7 * k, 2), rdnum(b, 14 + 7 * k, 5)) for k in range(NPART)])

    def get(self, slot, k, off, n):
        return unpack(self.ask(GET, bytes([slot, k]) + num(off, 2) + num(n, 2), want=1 + n + (n + 6) // 7)[1:])

    def read(self, slot):
        """(its STAT, its parts)"""
        for _ in range(3):                              # (saved on the FM-1 meanwhile: once more)
            st, parts = self.stat(slot), []
            try:
                for k, (n, c) in enumerate(st["parts"]):
                    p = b""
                    while len(p) < n:
                        p += self.get(slot, k, len(p), min(D, n - len(p)))
                    if p and zlib.crc32(p) != c:
                        break
                    parts.append(p)
            except Refused as e:
                if e.rc not in (ARG, NONE):
                    raise
            if len(parts) == NPART:
                return st, parts
        raise Refused(GET, BUSY)

    def write(self, slot, parts, old, lose=0):
        """parts instead of what slot holds (its mark: old; 0 an empty one), all of it or nothing; the new mark. lose 1: the
        open project's unsaved changes may go"""
        img, ends = b"".join(parts), []
        for p in parts:
            ends.append((ends or [0])[-1] + len(p))
        for _ in range(4):                              # (the session gone: the same BEGIN)
            b = self.ask(BEGIN, bytes([slot]) + num(old, 5) + b"".join(num(n, 2) + num(c, 5) for n, c in table(parts)))
            sess, at = b[1], rdnum(b, 2, 3)             # (at > 0: on from there)
            try:
                while at < len(img):
                    n = min(D, next(e for e in ends if e > at) - at)
                    at = rdnum(self.ask(DATA, bytes([sess]) + num(at, 3) + pack(img[at:at + n]), ok=(OK, ORDER, CRC)), 1, 3)
                b = self.ask(END, [sess, lose], ok=(OK, ORDER))
                if b[0] == OK:
                    return rdnum(b, 2, 5)
            except Refused as e:
                if e.rc != NONE:
                    raise
                st = self.stat(slot)                    # (done, and only its answer lost?)
                if st["mark"] == mark(parts) or (st["open"] and st["parts"][1:] == table(parts)[1:]):
                    return st["mark"]
        raise Lost("a whole session")
