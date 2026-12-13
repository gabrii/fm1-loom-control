#!/usr/bin/env python3
"""End-to-end restricted Lua 5.1 TouchOSC v0.8 simulator + live loom_host LCP v1 test suite."""
import os
import re
import subprocess
import tempfile
import xml.etree.ElementTree as ET
import zlib

from lupa.lua51 import LuaRuntime

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
HOST_BIN = os.path.join(ROOT, "app", "build", "host", "loom_host")
TOSC_PATH = os.path.join(ROOT, "tools", "loom_control", "LOOM-Control-v0.8.tosc")

BANNED_LUA_TOKENS = ("pcall", "xpcall", "bit32", "os.", "io.", "debug.", "require(", "dofile(", "loadfile(")


class TouchOSCSandbox:
    """Loads the REAL v0.8 .tosc XML + Lua script into a TouchOSC-restricted Lua 5.1 VM."""

    def __init__(self, tosc_path: str):
        raw = open(tosc_path, "rb").read()
        self.xml_bytes = zlib.decompress(raw)
        xml_root = ET.fromstring(self.xml_bytes)
        root_el = xml_root.find("node")
        assert root_el is not None

        self.now_ms = 1000
        self.tx_apc = []
        self.tx_loom = []
        self.apc_pads = {}    # note -> (mode, color)
        self.apc_btns = {}    # note -> val
        self.prints = []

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
                "id": el.attrib["ID"],
                "name": props.get("name", ""),
                "type": el.attrib.get("type", ""),
                "frame": props.get("frame", (0, 0, 0, 0)),
                "visible": props.get("visible", True),
                "interactive": props.get("interactive", False),
                "vals": vals,
                "script": props.get("script", ""),
            }

        root_meta = parse_el(root_el)
        child_metas = {}
        ids = {root_meta["id"]}
        for ch in root_el.find("children"):
            m = parse_el(ch)
            assert m["id"] not in ids, f"Duplicate node ID {m['id']}"
            ids.add(m["id"])
            assert m["name"] and m["name"] not in child_metas, f"Bad/duplicate node name {m['name']!r}"
            # Item 6: Pure display companion — ZERO buttons, ZERO interactive controls!
            assert m["type"] != "BUTTON", f"Unexpected BUTTON node {m['name']!r} in display-only v0.8"
            assert not m["interactive"], f"Node {m['name']!r} should be non-interactive"
            child_metas[m["name"]] = m

        # Static checks: banned APIs + every referenced UI node exists
        script = root_meta["script"]
        code_only = "\n".join(re.sub(r"--.*$", "", ln) for ln in script.splitlines())
        for tok in BANNED_LUA_TOKENS:
            assert tok not in code_only, f"Forbidden Lua token {tok!r} found in root script!"

        for m in re.finditer(r'(?:setText|setColor|setTextColor|setVisible|el)\("([a-zA-Z0-9_]+)"\s*[,)]', code_only):
            nm = m.group(1)
            assert nm in child_metas, f"Lua references missing UI node {nm!r}"
        for m in re.finditer(r'(?:setText|setColor|setTextColor|setVisible|el)\("([a-zA-Z0-9_]+)"\s*\.\.\s*[tk]', code_only):
            pre = m.group(1)
            for idx in range(1, 9):
                assert f"{pre}{idx}" in child_metas, f"Lua references missing indexed node {pre}{idx}"

        # Restricted Lua 5.1 runtime matching TouchOSC's whitelisted globals
        self.lua = LuaRuntime(unpack_returned_tuples=True)
        bootstrap = self.lua.eval("""
            function()
                local function mkColor(r, g, b, a)
                    return {r = r or 0, g = g or 0, b = b or 0, a = a or 1}
                end
                local function mkRect(a, b, c, d)
                    if c == nil then return {x = 0, y = 0, w = a or 0, h = b or 0} end
                    return {x = a, y = b, w = c, h = d}
                end
                local function mkNode(name, ntype, x, y, w, h, vis, inter, vals, parent)
                    local n = {
                        name = name, type = ntype,
                        frame = {x = x, y = y, w = w, h = h},
                        visible = vis, interactive = inter,
                        color = mkColor(0, 0, 0, 1), textColor = mkColor(1, 1, 1, 1),
                        values = vals, parent = parent, _kids = {}
                    }
                    function n:findByName(k) return self._kids[k] end
                    return n
                end
                return mkColor, mkRect, mkNode
            end
        """)
        mkColor, mkRect, mkNode = bootstrap()

        g = self.lua.globals()
        allowed = {
            "error", "ipairs", "next", "pairs", "select", "tonumber", "tostring",
            "unpack", "type", "string", "table", "math", "_VERSION",
        }
        for k in list(g.keys()):
            if k not in allowed:
                g[k] = None
        assert self.lua.eval("pcall == nil and xpcall == nil and os == nil and io == nil and bit32 == nil")

        def lua_print(*args):
            self.prints.append(" ".join(str(a) for a in args))

        def lua_getMillis():
            return self.now_ms

        def lua_sendMIDI(msg_tbl, conn_tbl=None):
            bs = [int(msg_tbl[i]) & 0xFF for i in range(1, len(msg_tbl) + 1)]
            to_apc = True if conn_tbl is None else bool(conn_tbl[1])
            to_loom = True if conn_tbl is None else bool(conn_tbl[2])
            if to_apc:
                self.tx_apc.append(bs)
                if len(bs) == 3 and (bs[0] & 0xF0) == 0x90:
                    ch = bs[0] & 0x0F
                    note, val = bs[1], bs[2]
                    if note < 40:
                        self.apc_pads[note] = (ch, val)
                    else:
                        self.apc_btns[note] = val
            if to_loom:
                self.tx_loom.append(bs)

        rf = root_meta["frame"]
        self.root = mkNode("", "GROUP", rf[0], rf[1], rf[2], rf[3], True, False, self.lua.table_from(root_meta["vals"]), None)
        self.nodes = {}
        for nm, m in child_metas.items():
            f = m["frame"]
            ln = mkNode(nm, m["type"], f[0], f[1], f[2], f[3], m["visible"], m["interactive"], self.lua.table_from(m["vals"]), self.root)
            self.nodes[nm] = ln
            self.root._kids[nm] = ln

        g["print"] = lua_print
        g["getMillis"] = lua_getMillis
        g["Color"] = mkColor
        g["Rectangle"] = mkRect
        g["sendMIDI"] = lua_sendMIDI
        g["self"] = self.root
        g["root"] = self.root

        self.lua.execute(script)
        self._init = g["init"]
        self._update = g["update"]
        self._onReceiveMIDI = g["onReceiveMIDI"]

    def init(self):
        self._init()

    def tick(self, dt_ms=20):
        self.now_ms += dt_ms
        self._update()

    def text(self, name):
        return self.nodes[name]["values"]["text"]

    def rx_midi(self, bs, conn_idx):
        tbl = self.lua.table_from(bs)
        conns = self.lua.table_from([conn_idx == 1, conn_idx == 2, conn_idx == 3])
        self._onReceiveMIDI(tbl, conns)

    def apc_note(self, note, vel=127):
        self.rx_midi([0x90 if vel > 0 else 0x80, note, vel], 1)

    def apc_cc(self, cc, val):
        self.rx_midi([0xB0, cc, val], 1)

    def key_note(self, note, vel=100):
        self.rx_midi([0x90 if vel > 0 else 0x80, note, vel], 3)

    def key_cc(self, cc, val):
        self.rx_midi([0xB0, cc, val], 3)

    def drain_loom_sysex(self):
        sx = [m for m in self.tx_loom if m and m[0] == 0xF0]
        self.tx_loom = [m for m in self.tx_loom if not (m and m[0] == 0xF0)]
        return sx

    def drain_loom_midi(self):
        ms = [m for m in self.tx_loom if m and m[0] != 0xF0]
        self.tx_loom = [m for m in self.tx_loom if m and m[0] == 0xF0]
        return ms


def parse_sysex_stream(raw: bytes):
    frames = []
    i = 0
    while i < len(raw):
        if raw[i] == 0xF0:
            j = raw.find(b"\xF7", i + 1)
            assert j != -1
            frames.append(list(raw[i : j + 1]))
            i = j + 1
        else:
            i += 1
    return frames


def run_host_exchange(host_cmds):
    with tempfile.TemporaryDirectory(prefix="loom_v08_") as td:
        syx_path = os.path.join(td, "out.syx")
        xy_path = os.path.join(td, "test.xy")
        with open(xy_path, "w") as f:
            f.write(f"sysex_log {syx_path}\n" + "\n".join(host_cmds) + "\n")
        r = subprocess.run([HOST_BIN, xy_path, td], capture_output=True, text=True, timeout=20)
        if r.returncode != 0:
            raise AssertionError(f"loom_host failed ({r.returncode}):\n{r.stdout}\n{r.stderr}")
        raw = open(syx_path, "rb").read() if os.path.exists(syx_path) else b""
        return parse_sysex_stream(raw), r.stdout


class LiveSession:
    def __init__(self, tosc: TouchOSCSandbox):
        self.tosc = tosc
        self.script = ["wait 1100", "ble connect", "wait 40"]
        self.seen_out = 0

    def sync(self, extra_host_cmds=None, wait_ms=320, post_host_cmds=None):
        for f in self.tosc.drain_loom_sysex():
            self.script.append("blesx " + "".join(f"{b:02X}" for b in f))
        if extra_host_cmds:
            self.script.extend(extra_host_cmds)
        if wait_ms > 0:
            self.script.append(f"wait {wait_ms}")
        if post_host_cmds:
            self.script.extend(post_host_cmds)
        frames, stdout = run_host_exchange(self.script)
        new_frames = frames[self.seen_out:]
        self.seen_out = len(frames)
        for f in new_frames:
            self.tosc.rx_midi(f, 2)
        self.tosc.tick(20)
        return new_frames, stdout


def pad_note_of(row0, col0):
    return (4 - row0) * 8 + col0


def test_items_1_6_7_8_colors_theme_and_layout():
    tosc = TouchOSCSandbox(TOSC_PATH)
    sess = LiveSession(tosc)
    tosc.init()
    tosc.tick(20)
    frames, _ = sess.sync(wait_ms=420)
    assert len(frames) >= 26, f"Expected full snapshot incl. patterns, got {len(frames)}"

    # Exact FM-1 b/w theme: pure black background (#000000), white values, light gray names
    assert tosc.root["color"]["r"] == 0.0 and tosc.root["color"]["g"] == 0.0 and tosc.root["color"]["b"] == 0.0
    # Corrected APC colors for b/w: T1=56(pink), T2=36(teal), T3=13(yellow), T4=41(blue), T5=9(orange), T6=21(green), T7=48(violet), T8=8(tan)
    expected_apc = [56, 36, 13, 41, 9, 21, 48, 8]
    for t in range(8):
        mode, col = tosc.apc_pads[pad_note_of(4, t)]
        assert col == expected_apc[t], f"T{t+1} APC color expected {expected_apc[t]}, got {col}"

    # Left track column shows P1..P8
    assert tosc.text("trk_pat1") == "P1" and tosc.text("trk_pat2") == "P1"
    print("  [PASS] Items 1/6/7/8: Exact FM-1 b/w RGB theme, corrected APC colors, display-only layout, track pattern list")
    return tosc, sess


def test_item_2_and_9_patterns_and_screen_mirroring(tosc: TouchOSCSandbox, sess: LiveSession):
    # Select T2 via bottom pad (row 4 col 1)
    tosc.apc_note(pad_note_of(4, 1), 127)
    tosc.apc_note(pad_note_of(4, 1), 0)
    sess.sync(wait_ms=260)
    assert tosc.text("hdr_trk_txt") == "T2"
    # Row 1 = FX > Sends (fx I, fx II, pan, level); Row 2 = ENV > Envelope (attack, decay, sustain, release)
    assert [tosc.text(f"p_name{k}") for k in range(1, 5)] == ["fx I", "fx II", "pan", "level"], [tosc.text(f"p_name{k}") for k in range(1, 5)]
    assert [tosc.text(f"p_name{k}") for k in range(5, 9)] == ["attack", "decay", "sustain", "release"], [tosc.text(f"p_name{k}") for k in range(5, 9)]

    # Item 2: Right arrow (67) switches pattern P1 -> P2 (NOT track!)
    tosc.apc_note(67, 127)
    sess.sync(wait_ms=150)
    assert tosc.text("hdr_trk_txt") == "T2"  # track stayed T2!
    assert tosc.text("trk_pat2") == "P2", tosc.text("trk_pat2")
    # Left arrow (66) switches back P2 -> P1
    tosc.apc_note(66, 127)
    sess.sync(wait_ms=150)
    assert tosc.text("trk_pat2") == "P1"

    # Item 9: Turn Row 1 K4 (level, CC 51) -> edits level AND jumps FM-1 to FX > Sends (P_SENDS)
    lvl0 = tosc.text("p_val4")
    tosc.apc_cc(51, 125)  # -3
    sess.sync(wait_ms=160, post_host_cmds=["expect page Sends"])
    assert tosc.text("p_val4") != lvl0

    # Turn Row 2 K5 (attack, CC 52) -> jumps FM-1 to ENV > Envelope (P_ENV)
    atk0 = tosc.text("p_val5")
    tosc.apc_cc(52, 4)  # +4
    sess.sync(wait_ms=160, post_host_cmds=["expect page Envelope"])
    assert tosc.text("p_val5") != atk0

    # Hold Shift (98): Row 2 shows Filter (cutoff, reso, env, keytrack)!
    tosc.apc_note(98, 127)
    tosc.tick(20)
    r2_shift = [tosc.text(f"p_name{k}") for k in range(5, 9)]
    assert r2_shift == ["cutoff", "reso", "env", "keytrack"], r2_shift
    cut0 = tosc.text("p_val5")
    tosc.apc_cc(52, 123)  # Shift + K5 = Cutoff -5 -> jumps FM-1 to Filter!
    tosc.apc_note(98, 0)
    sess.sync(wait_ms=260, post_host_cmds=["expect page Filter"])
    # After releasing Shift, because FM-1 is now on Filter, Row 2 mirrors Filter directly!
    assert [tosc.text(f"p_name{k}") for k in range(5, 9)] == ["cutoff", "reso", "env", "keytrack"]
    assert tosc.text("p_val5") != cut0
    assert "Filter" in tosc.text("r2_title")

    # Generalized screen mirror: tap EDIT on FM-1 -> Row 2 automatically mirrors Engine (wave, detune, voices, width)!
    sess.sync(["tap EDIT"], wait_ms=260, post_host_cmds=["expect page Engine"])
    eng_names = [tosc.text(f"p_name{k}") for k in range(5, 9)]
    assert eng_names == ["wave", "detune", "voices", "width"], eng_names
    assert "Engine" in tosc.text("r2_title")
    w0 = tosc.text("p_val5")
    tosc.apc_cc(52, 3)  # K5 edits `wave` directly on the mirrored Engine page!
    sess.sync(wait_ms=180)
    assert tosc.text("p_val5") != w0, "Mirrored Engine knob edit failed"

    # Touching Row 1 K1 (fx I, CC 48) triggers FM-1 back to Sends -> Row 2 resets to Envelope!
    tosc.apc_cc(48, 3)
    sess.sync(wait_ms=260, post_host_cmds=["expect page Sends"])
    assert [tosc.text(f"p_name{k}") for k in range(5, 9)] == ["attack", "decay", "sustain", "release"]
    print("  [PASS] Items 2 & 9: Pattern arrows, Sends/Env/Filter page jumps, generalized FM-1 screen mirroring")


def test_item_3_and_5_transport_leds_and_sustain(tosc: TouchOSCSandbox, sess: LiveSession):
    # REC ARM (85) while stopped: arm -> solid (1), press again -> disarm (0)
    tosc.apc_note(85, 127)
    sess.sync(wait_ms=140)
    assert tosc.apc_btns[85] == 1, f"Armed REC ARM (85) should be solid (1), got {tosc.apc_btns[85]}"
    tosc.apc_note(85, 127)  # disarm
    sess.sync(wait_ms=140)
    assert tosc.apc_btns[85] == 0, f"Disarmed REC ARM (85) should be off (0), got {tosc.apc_btns[85]}"

    # REC (93) while stopped = REC + PLAY shortcut: starts playing + live recording in one click!
    tosc.apc_note(93, 127)
    sess.sync(wait_ms=140)
    assert tosc.apc_btns[85] == 2, f"Live recording REC ARM (85) should blink (2), got {tosc.apc_btns[85]}"
    assert tosc.apc_btns[86] == 1 and tosc.apc_btns[81] == 1, (
        f"BPM beat blink (86/81) should flash ON on beat 1, got 86={tosc.apc_btns[86]} 81={tosc.apc_btns[81]}"
    )

    # BPM beat blink at 120 BPM (500ms/beat, 140ms ON pulse): mid-beat OFF, next beat ON!
    tosc.tick(200)
    assert tosc.apc_btns[86] == 0 and tosc.apc_btns[81] == 0, (
        f"BPM beat blink should turn OFF mid-beat, got 86={tosc.apc_btns[86]} 81={tosc.apc_btns[81]}"
    )
    tosc.tick(300)
    assert tosc.apc_btns[86] == 1 and tosc.apc_btns[81] == 1, (
        f"BPM beat blink should flash back ON on beat 2, got 86={tosc.apc_btns[86]} 81={tosc.apc_btns[81]}"
    )

    # Press REC (93) while playing+recording -> punches out of recording (playback continues)
    tosc.apc_note(93, 127)
    sess.sync(wait_ms=140)
    assert tosc.apc_btns[85] == 0, f"Punched-out REC ARM (85) should be off (0), got {tosc.apc_btns[85]}"

    # Press REC ARM (85) while playing -> punches back into live recording (blinking)
    tosc.apc_note(85, 127)
    sess.sync(wait_ms=140)
    assert tosc.apc_btns[85] == 2, f"Live REC via 85 should blink (2), got {tosc.apc_btns[85]}"

    # Stop All Clips (81) -> stops playback & clears Rec + BPM beat blink
    tosc.apc_note(81, 127)
    sess.sync(wait_ms=140)
    assert tosc.apc_btns[85] == 0 and tosc.apc_btns[86] == 0 and tosc.apc_btns[81] == 0, (
        tosc.apc_btns[85], tosc.apc_btns[86], tosc.apc_btns[81]
    )

    # Item 5: Local latching Sustain (CC 64): click 1 = arm (blinking), click 2 = disarm (off)
    tosc.drain_loom_midi()
    tosc.key_cc(64, 127)
    tosc.key_cc(64, 0)
    tosc.tick(20)
    assert "ARMED" in tosc.text("footer_status").upper()
    tosc.key_cc(64, 127)  # 2nd click disables!
    tosc.key_cc(64, 0)
    tosc.tick(20)
    assert "OFF" in tosc.text("footer_status").upper()

    # Click 1 to arm, play C4 + release C4 -> latches ON (NO Note Off yet!)
    tosc.key_cc(64, 127)
    tosc.key_cc(64, 0)
    tosc.key_note(60, 100)
    tosc.key_note(60, 0)
    ms = tosc.drain_loom_midi()
    assert ms == [[0x91, 60, 100]], f"Expected sustained C4 without Note Off, got {ms}"

    # Click Sustain once while ON -> clears C4 (sends Note Off!) & re-arms
    tosc.key_cc(64, 127)
    tosc.key_cc(64, 0)
    ms = tosc.drain_loom_midi()
    assert ms == [[0x81, 60, 0]], f"Expected Sustain clear Note Off, got {ms}"

    # Play E4 + release E4 -> latches ON again; Stop All Clips (81) clears & disables Sustain!
    tosc.key_note(64, 95)
    tosc.key_note(64, 0)
    tosc.drain_loom_midi()
    tosc.apc_note(81, 127)
    ms = tosc.drain_loom_midi()
    assert ms == [[0x81, 64, 0]], f"Stop All Clips must clear sustained notes: {ms}"
    print("  [PASS] Items 3 & 5: Record solid-armed / blink-playing LEDs, local latching Sustain state machine")


def test_item_4_held_drum_sequencer(tosc: TouchOSCSandbox, sess: LiveSession):
    # Switch to T1 (kit) and make pattern length 32 steps via FM-1 host command (Steps 2 -> length 32)
    tosc.apc_note(pad_note_of(4, 0), 127)
    tosc.apc_note(pad_note_of(4, 0), 0)
    # Use host `len 1 1 32` or press SEQ -> SELECT -> turn K1 to set 32 steps
    sess.sync(["pat 1 1 32"], wait_ms=240)

    # Enter Drums mode (Side 2 = 83)
    tosc.apc_note(83, 127)
    tosc.tick(20)
    assert tosc.apc_btns[83] == 1

    # Hold Kick pad (row 0 col 0 -> note 32)
    tosc.apc_note(pad_note_of(0, 0), 127)
    sess.sync(wait_ms=200)
    # Pattern is 32 steps (> 16): Arrow Right (67) must BLINK (2), Arrow Left (66) off (0)!
    assert tosc.apc_btns[67] == 2 and tosc.apc_btns[66] == 0, (tosc.apc_btns[66], tosc.apc_btns[67])
    # Empty step cell (row 2 col 0 = step 0) must be dim white (mode 1, color 3)
    assert tosc.apc_pads[pad_note_of(2, 0)] == (1, 3), tosc.apc_pads[pad_note_of(2, 0)]

    # Tap step 0 (row 2 col 0) while holding Kick -> toggles Kick ON -> lit in Kick color (5, mode 6)!
    tosc.apc_note(pad_note_of(2, 0), 127)
    tosc.apc_note(pad_note_of(2, 0), 0)
    sess.sync(wait_ms=160)
    assert tosc.apc_pads[pad_note_of(2, 0)] == (6, 5), tosc.apc_pads[pad_note_of(2, 0)]

    # Paginate right while STILL holding Kick (Arrow Right 67) -> Page 2 (steps 17-32)!
    tosc.apc_note(67, 127)
    sess.sync(wait_ms=160)
    # On Page 2 of 2: Arrow Left (66) BLINKS (2), Arrow Right (67) off (0)!
    assert tosc.apc_btns[66] == 2 and tosc.apc_btns[67] == 0, (tosc.apc_btns[66], tosc.apc_btns[67])
    assert "Pg 2/2" in tosc.text("footer_status"), tosc.text("footer_status")
    # Toggle step 17 (row 2 col 0 on Page 2) ON -> Kick color (5, 6)!
    tosc.apc_note(pad_note_of(2, 0), 127)
    sess.sync(wait_ms=160)
    assert tosc.apc_pads[pad_note_of(2, 0)] == (6, 5)

    # Release Kick -> arrow LEDs turn off, rows 3-4 return to meters (silent = off)
    tosc.apc_note(pad_note_of(0, 0), 0)
    tosc.tick(20)
    assert tosc.apc_btns[66] == 0 and tosc.apc_btns[67] == 0
    assert tosc.apc_pads[pad_note_of(2, 0)] == (0, 0)

    # Hold Snare pad (row 0 col 1 -> note 33) -> REMAINS on Page 2 (last used page)!
    tosc.apc_note(pad_note_of(0, 1), 127)
    sess.sync(wait_ms=180)
    assert tosc.apc_btns[66] == 2 and "Pg 2/2" in tosc.text("footer_status"), tosc.text("footer_status")
    # Toggle Snare on step 18 (row 2 col 1) -> Snare color (9, mode 6)!
    tosc.apc_note(pad_note_of(2, 1), 127)
    sess.sync(wait_ms=160)
    assert tosc.apc_pads[pad_note_of(2, 1)] == (6, 9), tosc.apc_pads[pad_note_of(2, 1)]
    tosc.apc_note(pad_note_of(0, 1), 0)
    tosc.tick(20)

    # Switch pattern with Right Arrow when NOT holding drum -> resets drum sequencer to Page 1!
    tosc.apc_note(67, 127)
    sess.sync(wait_ms=160)
    assert tosc.text("trk_pat1") == "P2"
    tosc.apc_note(pad_note_of(0, 0), 127)
    sess.sync(wait_ms=160)
    assert "Pg 1/" in tosc.text("footer_status"), tosc.text("footer_status")
    tosc.apc_note(pad_note_of(0, 0), 0)
    print("  [PASS] Item 4: Held-drum 16-step sequencer, drum-color active / dim-white empty, blinking pagination arrows, page persistence & pattern reset")


def main():
    assert os.path.exists(HOST_BIN), f"Missing {HOST_BIN}"
    assert os.path.exists(TOSC_PATH), f"Missing {TOSC_PATH}"
    print(f"Testing {TOSC_PATH} in strict TouchOSC Lua 5.1 sandbox against {HOST_BIN}...")
    tosc, sess = test_items_1_6_7_8_colors_theme_and_layout()
    test_item_2_and_9_patterns_and_screen_mirroring(tosc, sess)
    test_item_3_and_5_transport_leds_and_sustain(tosc, sess)
    test_item_4_held_drum_sequencer(tosc, sess)
    print("ALL TOUCHOSC v0.8 RESTRICTED-LUA + LIVE FIRMWARE TESTS PASSED!")


if __name__ == "__main__":
    main()
