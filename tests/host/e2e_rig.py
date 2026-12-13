#!/usr/bin/env python3
# SPDX-License-Identifier: MPL-2.0
"""Full-stack virtual hardware rig emulating:
    Akai APC Key 25 MK2  <->  TouchOSC (.tosc Lua 5.1)  <->  Compiled FM-1 Firmware (loom_host)

Designed for readable, declarative end-to-end integration tests:
    "When I press this on the APC keyboard, this happens on the FM-1 (screen/LEDs/state/audio)
     AND the APC keyboard shows these exact colors/modes on these pads and buttons."
"""
import math
import os
import re
import struct
import subprocess
import tempfile
import xml.etree.ElementTree as ET
import zlib

from lupa.lua51 import LuaRuntime

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
DEFAULT_HOST = os.path.join(ROOT, "app", "build", "host", "loom_host")
DEFAULT_TOSC = os.path.join(ROOT, "tools", "loom_control", "LOOM-Control-v0.9.tosc")

# APC Key 25 MK2 RGB velocity palette -> human-readable color names
APC_COLOR_NAMES = {
    0: "off",
    3: "white",
    4: "light_red",
    5: "red",
    7: "salmon",
    8: "tan",
    9: "orange",
    12: "light_yellow",
    13: "yellow",
    16: "lime",
    17: "bright_lime",
    20: "light_green",
    21: "green",
    28: "mint",
    32: "aqua",
    33: "teal",
    36: "cyan",
    37: "sky",
    40: "light_blue",
    41: "blue",
    45: "deep_blue",
    48: "violet",
    49: "purple",
    52: "magenta",
    53: "hot_magenta",
    56: "pink",
    57: "hot_pink",
    60: "red_orange",
    96: "orange",
}

APC_PAD_MODES = {
    0: "dim10",
    1: "dim25",
    2: "dim50",
    3: "dim65",
    4: "dim75",
    5: "dim90",
    6: "bright",
    7: "pulse_slow",
    8: "pulse",
    9: "blink",
    10: "blink_fast",
}

APC_BTN_NOTES = {
    "UP": 64,
    "DOWN": 65,
    "LEFT": 66,
    "RIGHT": 67,
    "STOP_ALL_CLIPS": 81,
    "CLIP_STOP": 82,
    "SOLO": 83,
    "MUTE": 84,
    "REC_ARM": 85,
    "SELECT": 86,
    "PLAY": 91,
    "REC": 93,
    "SHIFT": 98,
}

APC_BTN_LED_NAMES = {0: "off", 1: "green", 2: "blink", 3: "white", 5: "red"}

DRUM_PAD_COORDS = {
    "Kick": (0, 0),
    "Snare": (0, 1),
    "Closed Hat": (0, 2),
    "Open Hat": (0, 3),
    "Clap": (0, 4),
    "Tom 1": (0, 5),
    "Tom 2": (0, 6),
    "Perc 1": (0, 7),
    "Perc 2": (1, 0),
    "Perc 3": (1, 1),
    "Perc 4": (1, 2),
}

NOTE_SEMI = {
    "C": 0, "C#": 1, "DB": 1, "D": 2, "D#": 3, "EB": 3, "E": 4, "F": 5,
    "F#": 6, "GB": 6, "G": 7, "G#": 8, "AB": 8, "A": 9, "A#": 10, "BB": 10, "B": 11,
}


def note_num(note) -> int:
    if isinstance(note, int):
        return note
    m = re.fullmatch(r"([A-Ga-g][#bB]?)(-?\d+)", note.strip())
    if not m:
        raise ValueError(f"Invalid note name: {note!r}")
    semi = NOTE_SEMI[m.group(1).upper()]
    octv = int(m.group(2))
    return (octv + 1) * 12 + semi


def pad_note(row: int, col: int) -> int:
    """Top row = 0, bottom row (Tracks) = 4; col = 0..7."""
    assert 0 <= row <= 4 and 0 <= col <= 7
    return (4 - row) * 8 + col


def parse_sysex_stream(raw: bytes) -> list[list[int]]:
    frames = []
    i = 0
    while i < len(raw):
        if raw[i] == 0xF0:
            j = raw.find(b"\xF7", i + 1)
            assert j != -1, f"Unterminated SysEx at byte {i}"
            frames.append(list(raw[i : j + 1]))
            i = j + 1
        else:
            i += 1
    return frames


class APCKey25State:
    """Models the physical LED surface of the Akai APC Key 25 MK2."""

    def __init__(self):
        self.pads = {(r, c): (0, 0) for r in range(5) for c in range(8)}  # (row,col) -> (ch_mode, color_vel)
        self.btns = {n: 0 for n in APC_BTN_NOTES.values()}

    def ingest_midi(self, bs: list[int]):
        if len(bs) == 3 and (bs[0] & 0xF0) == 0x90:
            ch = bs[0] & 0x0F
            note, val = bs[1], bs[2]
            if 0 <= note < 40:
                row = 4 - (note // 8)
                col = note % 8
                self.pads[(row, col)] = (ch, val)
            else:
                self.btns[note] = val

    def pad_info(self, row: int, col: int) -> tuple[str, str, int, int]:
        ch, vel = self.pads[(row, col)]
        if vel == 0:
            return ("off", "off", ch, vel)
        col_name = APC_COLOR_NAMES.get(vel, f"v{vel}")
        mode_name = APC_PAD_MODES.get(ch, f"m{ch}")
        return (col_name, mode_name, ch, vel)

    def btn_state(self, name: str) -> str:
        val = self.btns.get(APC_BTN_NOTES[name], 0)
        return APC_BTN_LED_NAMES.get(val, f"v{val}")

    def render_ascii(self) -> str:
        side = ["CLIP_STOP", "SOLO", "MUTE", "REC_ARM", "SELECT"]
        lines = ["APC Key 25 MK2 Virtual LED Surface:"]
        for r in range(5):
            cells = []
            for c in range(8):
                cname, mname, _, _ = self.pad_info(r, c)
                if cname == "off":
                    cells.append("  .      ")
                else:
                    tag = f"{cname[:4]}/{mname[:3]}"
                    cells.append(f"{tag:9s}")
            sbtn = side[r]
            lines.append(f"  R{r+1} | " + " ".join(cells) + f" | {sbtn:9s}={self.btn_state(sbtn)}")
        lines.append(
            "  Btns: "
            + "  ".join(
                f"{b}={self.btn_state(b)}"
                for b in ("STOP_ALL_CLIPS", "PLAY", "REC", "LEFT", "RIGHT", "UP", "DOWN")
            )
        )
        return "\n".join(lines)


class TouchOSCBridge:
    """Loads the real compressed .tosc XML + restricted Lua 5.1 script."""

    def __init__(self, tosc_path: str, apc_state: APCKey25State):
        raw = open(tosc_path, "rb").read()
        xml_root = ET.fromstring(zlib.decompress(raw))
        root_el = xml_root.find("node")
        assert root_el is not None

        self.apc = apc_state
        self.now_ms = 1000
        self.tx_loom_sysex: list[list[int]] = []
        self.tx_loom_midi: list[list[int]] = []
        self.prints: list[str] = []

        def parse_el(el):
            props = {}
            for p in el.findall("./properties/property"):
                k = p.findtext("key")
                t = p.attrib.get("type")
                v = p.find("value")
                if t == "b":
                    props[k] = (v.text == "1")
                elif t == "i":
                    props[k] = int(v.text)
                elif t == "f":
                    props[k] = float(v.text)
                elif t == "s":
                    props[k] = v.text or ""
                elif t == "r":
                    props[k] = (int(v.findtext("x")), int(v.findtext("y")), int(v.findtext("w")), int(v.findtext("h")))
            vals = {}
            for ve in el.findall("./values/value"):
                vk = ve.findtext("key")
                vd = ve.findtext("default") or ""
                vals[vk] = (vd == "true") if vk == "touch" else vd
            return {
                "name": props.get("name", ""),
                "type": el.attrib.get("type", ""),
                "frame": props.get("frame", (0, 0, 0, 0)),
                "visible": props.get("visible", True),
                "interactive": props.get("interactive", False),
                "vals": vals,
                "script": props.get("script", ""),
            }

        root_meta = parse_el(root_el)
        child_metas = {parse_el(ch)["name"]: parse_el(ch) for ch in root_el.find("children")}

        self.lua = LuaRuntime(unpack_returned_tuples=True)
        mkColor, mkRect, mkNode = self.lua.eval("""
            function()
                local function mkColor(r, g, b, a) return {r = r or 0, g = g or 0, b = b or 0, a = a or 1} end
                local function mkRect(a, b, c, d)
                    if c == nil then return {x = 0, y = 0, w = a or 0, h = b or 0} end
                    return {x = a, y = b, w = c, h = d}
                end
                local function mkNode(name, ntype, x, y, w, h, vis, inter, vals, parent)
                    local n = {
                        name = name, type = ntype, frame = {x = x, y = y, w = w, h = h},
                        visible = vis, interactive = inter,
                        color = mkColor(0, 0, 0, 1), textColor = mkColor(1, 1, 1, 1),
                        values = vals, parent = parent, _kids = {}
                    }
                    function n:findByName(k) return self._kids[k] end
                    return n
                end
                return mkColor, mkRect, mkNode
            end
        """)()

        g = self.lua.globals()
        allowed = {"error", "ipairs", "next", "pairs", "select", "tonumber", "tostring", "unpack", "type", "string", "table", "math", "_VERSION"}
        for k in list(g.keys()):
            if k not in allowed:
                g[k] = None

        def lua_sendMIDI(msg_tbl, conn_tbl=None):
            bs = [int(msg_tbl[i]) & 0xFF for i in range(1, len(msg_tbl) + 1)]
            to_apc = True if conn_tbl is None else bool(conn_tbl[1])
            to_loom = True if conn_tbl is None else bool(conn_tbl[2])
            if to_apc:
                self.apc.ingest_midi(bs)
            if to_loom and bs:
                if bs[0] == 0xF0:
                    self.tx_loom_sysex.append(bs)
                else:
                    self.tx_loom_midi.append(bs)

        rf = root_meta["frame"]
        self.root = mkNode("", "GROUP", rf[0], rf[1], rf[2], rf[3], True, False, self.lua.table_from(root_meta["vals"]), None)
        self.nodes = {}
        for nm, m in child_metas.items():
            f = m["frame"]
            ln = mkNode(nm, m["type"], f[0], f[1], f[2], f[3], m["visible"], m["interactive"], self.lua.table_from(m["vals"]), self.root)
            self.nodes[nm] = ln
            self.root._kids[nm] = ln

        g["print"] = lambda *a: self.prints.append(" ".join(str(x) for x in a))
        g["getMillis"] = lambda: self.now_ms
        g["Color"] = mkColor
        g["Rectangle"] = mkRect
        g["sendMIDI"] = lua_sendMIDI
        g["self"] = self.root
        g["root"] = self.root

        self.lua.execute(root_meta["script"])
        self._init = g["init"]
        self._update = g["update"]
        self._onReceiveMIDI = g["onReceiveMIDI"]

    def init(self):
        self._init()

    def tick(self, dt_ms: int = 20):
        self.now_ms += dt_ms
        self._update()

    def rx_midi(self, bs: list[int], conn_idx: int):
        self._onReceiveMIDI(self.lua.table_from(bs), self.lua.table_from([conn_idx == 1, conn_idx == 2, conn_idx == 3]))

    def text(self, name: str) -> str:
        return self.nodes[name]["values"]["text"]

    def drain_loom(self) -> tuple[list[list[int]], list[list[int]]]:
        sx, mi = self.tx_loom_sysex, self.tx_loom_midi
        self.tx_loom_sysex, self.tx_loom_midi = [], []
        return sx, mi


class E2ERig:
    """Declarative End-to-End Hardware Emulator Rig (APC Key 25 MK2 <-> TouchOSC <-> FM-1)."""

    def __init__(self, host_bin: str = DEFAULT_HOST, tosc_path: str = DEFAULT_TOSC):
        self.host_bin = host_bin
        self.apc = APCKey25State()
        self.tosc = TouchOSCBridge(tosc_path, self.apc)
        self.script: list[str] = ["wait 1100", "ble connect", "wait 40"]
        self.seen_sysex = 0
        self.last_stdout = ""
        self.last_leds = ("." * 16, "." * 11, "")

    # ---- Synchronization with compiled FM-1 host simulator ----
    def sync(self, wait_ms: int = 180, fm1_cmds: list[str] | None = None,
             post_cmds: list[str] | None = None, read_leds: bool = False) -> str:
        sx_list, midi_list = self.tosc.drain_loom()
        for m in midi_list:
            if len(m) == 3:
                self.script.append(f"midi BLE {m[0]:02X} {m[1]:02X} {m[2]:02X}")
        for f in sx_list:
            self.script.append("blesx " + "".join(f"{b:02X}" for b in f))
        if fm1_cmds:
            self.script.extend(fm1_cmds)
        if wait_ms > 0:
            self.script.append(f"wait {wait_ms}")
        if post_cmds:
            self.script.extend(post_cmds)
        if read_leds:
            self.script.append("leds")

        with tempfile.TemporaryDirectory(prefix="loom_e2e_") as td:
            syx_path = os.path.join(td, "out.syx")
            xy_path = os.path.join(td, "rig.xy")
            with open(xy_path, "w") as fh:
                fh.write(f"sysex_log {syx_path}\n" + "\n".join(self.script) + "\n")
            env = os.environ.copy()
            env["LOOM_LOAD"] = "0"
            r = subprocess.run([self.host_bin, xy_path, td], env=env, capture_output=True, text=True, timeout=30)
            if r.returncode != 0:
                raise AssertionError(
                    f"FM-1 assertion/sim failed (rc={r.returncode}):\n{r.stdout[-1500:]}\n{r.stderr[-1000:]}\n\n"
                    + self.apc.render_ascii()
                )
            self.last_stdout = r.stdout
            raw = open(syx_path, "rb").read() if os.path.exists(syx_path) else b""
            frames = parse_sysex_stream(raw)

        new_frames = frames[self.seen_sysex:]
        self.seen_sysex = len(frames)
        for f in new_frames:
            self.tosc.rx_midi(f, 2)
        self.tosc.tick(20)

        if read_leds:
            lines = [ln for ln in self.last_stdout.splitlines() if "leds:" in ln and "white " in ln]
            if lines:
                m = re.search(r"white\s+(\S+)\s+black\s+(\S+)", lines[-1])
                if m:
                    self.last_leds = (m.group(1), m.group(2), lines[-1])
        return self.last_stdout

    def measure_audio(self, wait_ms: int = 800, setup_cmds: list[str] | None = None) -> tuple[float, float]:
        """Captures real rendered FM-1 stereo WAV over `wait_ms` and returns (rms_dbfs, peak_dbfs)."""
        sx_list, midi_list = self.tosc.drain_loom()
        for m in midi_list:
            if len(m) == 3:
                self.script.append(f"midi BLE {m[0]:02X} {m[1]:02X} {m[2]:02X}")
        for f in sx_list:
            self.script.append("blesx " + "".join(f"{b:02X}" for b in f))
        if setup_cmds:
            self.script.extend(setup_cmds)

        probe_script = list(self.script) + ["wav probe.wav", f"wait {wait_ms}", "wavstop"]
        with tempfile.TemporaryDirectory(prefix="loom_e2e_wav_") as td:
            xy_path = os.path.join(td, "probe.xy")
            with open(xy_path, "w") as fh:
                fh.write("\n".join(probe_script) + "\n")
            env = os.environ.copy()
            env["LOOM_LOAD"] = "0"
            r = subprocess.run([self.host_bin, xy_path, td], env=env, capture_output=True, text=True, timeout=30)
            if r.returncode != 0:
                raise AssertionError(f"Audio probe failed:\n{r.stdout[-1000:]}\n{r.stderr[-1000:]}")
            data = open(os.path.join(td, "probe.wav"), "rb").read()
            pcm = data[44:]
            nsamp = len(pcm) // 2
            samples = struct.unpack(f"<{nsamp}h", pcm[: nsamp * 2])
            rms = math.sqrt(sum(s * s for s in samples) / max(1, nsamp)) / 32768.0
            pk = max((abs(s) for s in samples), default=0) / 32768.0
            return (20.0 * math.log10(max(rms, 1e-12)), 20.0 * math.log10(max(pk, 1e-12)))

    def boot(self):
        self.tosc.init()
        self.tosc.tick(20)
        self.sync(wait_ms=420)

    def tick(self, ms: int = 20, step: int = 20):
        rem = ms
        while rem > 0:
            dt = min(step, rem)
            self.tosc.tick(dt)
            rem -= dt

    # ---- APC Key 25 MK2 Actions ----
    def press_pad(self, row: int, col: int):
        self.tosc.rx_midi([0x90, pad_note(row, col), 127], 1)
        self.tosc.tick(20)

    def release_pad(self, row: int, col: int):
        self.tosc.rx_midi([0x80, pad_note(row, col), 0], 1)
        self.tosc.tick(20)

    def tap_pad(self, row: int, col: int, sync_ms: int = 0):
        self.press_pad(row, col)
        self.release_pad(row, col)
        if sync_ms > 0:
            self.sync(wait_ms=sync_ms)

    def hold_pad(self, row: int, col: int, hold_ms: int = 3100):
        self.press_pad(row, col)
        self.tick(hold_ms, step=100)
        self.release_pad(row, col)

    def press_btn(self, name: str):
        self.tosc.rx_midi([0x90, APC_BTN_NOTES[name], 127], 1)
        self.tosc.tick(20)

    def release_btn(self, name: str):
        self.tosc.rx_midi([0x80, APC_BTN_NOTES[name], 0], 1)
        self.tosc.tick(20)

    def tap_btn(self, name: str, sync_ms: int = 0):
        self.press_btn(name)
        self.release_btn(name)
        if sync_ms > 0:
            self.sync(wait_ms=sync_ms)

    def turn_knob(self, knob_1_to_8: int, ticks: int, shift: bool = False):
        assert 1 <= knob_1_to_8 <= 8
        cc = 47 + knob_1_to_8
        val = ticks if ticks >= 0 else (128 + ticks)
        if shift:
            self.press_btn("SHIFT")
        self.tosc.rx_midi([0xB0, cc, val & 0x7F], 1)
        self.tosc.tick(20)
        if shift:
            self.release_btn("SHIFT")

    def press_key(self, note, vel: int = 100):
        self.tosc.rx_midi([0x90, note_num(note), vel], 3)

    def release_key(self, note):
        self.tosc.rx_midi([0x80, note_num(note), 0], 3)

    def tap_sustain(self):
        self.tosc.rx_midi([0xB0, 64, 127], 3)
        self.tosc.rx_midi([0xB0, 64, 0], 3)
        self.tosc.tick(20)

    # Semantic shortcuts
    def tap_track(self, trk_1_to_8: int, sync_ms: int = 180):
        self.tap_pad(4, trk_1_to_8 - 1, sync_ms=sync_ms)

    def tap_scene(self, slot_1_to_16: int, sync_ms: int = 0):
        i = slot_1_to_16 - 1
        self.tap_pad(i // 8, i % 8, sync_ms=sync_ms)

    def tap_pattern(self, pat_1_to_8: int, sync_ms: int = 0):
        self.tap_pad(3, pat_1_to_8 - 1, sync_ms=sync_ms)

    def press_drum(self, name: str, sync_ms: int = 180):
        r, c = DRUM_PAD_COORDS[name]
        self.press_pad(r, c)
        if sync_ms > 0:
            self.sync(wait_ms=sync_ms)

    def release_drum(self, name: str):
        r, c = DRUM_PAD_COORDS[name]
        self.release_pad(r, c)

    def tap_seq_step(self, step_1_to_16: int, sync_ms: int = 0):
        i = step_1_to_16 - 1
        self.tap_pad(2 + (i // 8), i % 8, sync_ms=sync_ms)

    # ---- FM-1 Hardware Actions ----
    def fm1_do(self, *cmds: str, wait_ms: int = 180):
        self.sync(wait_ms=wait_ms, fm1_cmds=list(cmds))

    # ---- Declarative Assertions ----
    def assert_apc_pad(self, row: int, col: int, color=None, mode=None):
        cname, mname, ch, vel = self.apc.pad_info(row, col)
        ok_c = color is None or (cname in color if isinstance(color, (tuple, list, set)) else cname == color)
        ok_m = mode is None or (mname in mode if isinstance(mode, (tuple, list, set)) else mname == mode)
        if not (ok_c and ok_m):
            raise AssertionError(
                f"APC pad (R{row+1},C{col+1}) mismatch: expected color={color!r}, mode={mode!r}; "
                f"got color={cname!r} (v={vel}), mode={mname!r} (ch={ch})\n\n{self.apc.render_ascii()}"
            )

    def assert_apc_btn(self, name: str, expected: str):
        got = self.apc.btn_state(name)
        if got != expected:
            raise AssertionError(
                f"APC button {name} LED mismatch: expected {expected!r}, got {got!r}\n\n{self.apc.render_ascii()}"
            )

    def assert_tosc(self, **expected: str):
        for node, want in expected.items():
            got = self.tosc.text(node)
            if got != want:
                raise AssertionError(f"TouchOSC node {node!r}: expected {want!r}, got {got!r}")

    def assert_fm1(self, *, page=None, track=None, scene=None, playing=None,
                   list_open=None, param=None, wait_ms: int = 40):
        checks = []
        if page is not None:
            checks.append(f"expect page {page}")
        if track is not None:
            checks.append(f"expect trk {track}")
        if scene is not None:
            checks.append(f"expect scene {scene}")
        if playing is not None:
            checks.append(f"expect playing {1 if playing else 0}")
        if list_open is not None:
            checks.append(f"expect listopen {1 if list_open else 0}")
        if param is not None:
            t, pid, val = param
            checks.append(f"expect par{t}.{pid} {val}")
        self.sync(wait_ms=wait_ms, post_cmds=checks)

    def assert_fm1_leds(self, *, white_indices=None, black_indices=None, total=None):
        self.sync(wait_ms=20, read_leds=True)
        w, b, raw = self.last_leds
        w_lit = [i for i, ch in enumerate(w) if ch != "."]
        b_lit = [i for i, ch in enumerate(b) if ch != "."]
        if white_indices is not None and w_lit != list(white_indices):
            raise AssertionError(f"FM-1 white LEDs mismatch: expected {white_indices}, got {w_lit} ({raw})")
        if black_indices is not None and b_lit != list(black_indices):
            raise AssertionError(f"FM-1 black LEDs mismatch: expected {black_indices}, got {b_lit} ({raw})")
        if total is not None and (len(w_lit) + len(b_lit)) != total:
            raise AssertionError(f"FM-1 total lit LEDs mismatch: expected {total}, got {len(w_lit)+len(b_lit)} ({raw})")
