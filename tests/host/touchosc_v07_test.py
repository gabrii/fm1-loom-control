#!/usr/bin/env python3
"""End-to-end restricted Lua 5.1 TouchOSC simulator + live loom_host LCP v1 test suite."""
import os
import re
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET
import zlib

from lupa.lua51 import LuaRuntime

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
HOST_BIN = os.path.join(ROOT, "app", "build", "host", "loom_host")
TOSC_PATH = os.path.join(ROOT, "tools", "loom_control", "LOOM-Control-v0.7.tosc")

BANNED_LUA_TOKENS = ("pcall", "xpcall", "bit32", "os.", "io.", "debug.", "require(", "dofile(", "loadfile(")


class TouchOSCSandbox:
    """Loads the REAL .tosc XML + Lua scripts into a TouchOSC-restricted Lua 5.1 VM."""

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
                if vk == "x":
                    vals[vk] = float(vd)
                elif vk == "touch":
                    vals[vk] = (vd == "true")
                else:
                    vals[vk] = vd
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
            child_metas[m["name"]] = m

        # Static checks: banned APIs (outside comments) + every referenced UI element name exists in XML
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
        for m in re.finditer(r'"(cfg_[a-zA-Z0-9_]+)"', code_only):
            nm = m.group(1)
            if nm not in ("cfg_enc", "cfg_sens", "cfg_kit", "cfg_smet", "cfg_trace"):
                assert nm in child_metas, f"Lua references missing cfg node {nm!r}"

        # Build restricted Lua 5.1 runtime matching TouchOSC's exact whitelisted globals
        self.lua = LuaRuntime(unpack_returned_tuples=True)
        # Bootstrap native Lua node/Color/Rectangle constructors + child button compiler BEFORE stripping _G
        bootstrap = self.lua.eval("""
            function()
                local ls, sf = loadstring, setfenv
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
                    function n:notify(act, arg)
                        if onReceiveNotify then onReceiveNotify(act, arg) end
                    end
                    return n
                end
                local function compileBtn(code, nodeSelf)
                    local env = { self = nodeSelf }
                    local fn, err = ls(code)
                    if not fn then error(err) end
                    sf(fn, env)
                    fn()
                    return env.onValueChanged
                end
                return mkColor, mkRect, mkNode, compileBtn
            end
        """)
        mkColor, mkRect, mkNode, compileBtn = bootstrap()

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
        self.btn_handlers = {}
        for nm, m in child_metas.items():
            f = m["frame"]
            ln = mkNode(nm, m["type"], f[0], f[1], f[2], f[3], m["visible"], m["interactive"], self.lua.table_from(m["vals"]), self.root)
            self.nodes[nm] = ln
            self.root._kids[nm] = ln
            if m["script"]:
                for tok in BANNED_LUA_TOKENS:
                    assert tok not in m["script"], f"Forbidden token {tok!r} in button {nm}"
                fn = compileBtn(m["script"], ln)
                assert fn is not None, f"Button {nm} missing onValueChanged"
                self.btn_handlers[nm] = fn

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
        self._onReceiveNotify = g["onReceiveNotify"]

    def init(self):
        self._init()

    def tick(self, dt_ms=20):
        self.now_ms += dt_ms
        self._update()

    def rx_midi(self, bs, conn_idx):
        tbl = self.lua.table_from(bs)
        conns = self.lua.table_from([conn_idx == 1, conn_idx == 2, conn_idx == 3])
        self._onReceiveMIDI(tbl, conns)

    def text(self, name):
        return self.nodes[name]["values"]["text"]

    def tap_button(self, name):
        node = self.nodes[name]
        assert node["visible"], f"Tapped hidden button {name}"
        assert node["interactive"], f"Tapped non-interactive button {name}"
        node["values"]["x"] = 1.0
        self.btn_handlers[name]("x")
        node["values"]["x"] = 0.0
        self.btn_handlers[name]("x")

    def apc_note(self, note, vel=127):
        self.rx_midi([0x90 if vel > 0 else 0x80, note, vel], 1)

    def apc_cc(self, cc, val):
        self.rx_midi([0xB0, cc, val], 1)

    def key_note(self, note, vel=100):
        self.rx_midi([0x90 if vel > 0 else 0x80, note, vel], 3)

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
            assert j != -1, f"unterminated SysEx at offset {i}"
            frames.append(list(raw[i : j + 1]))
            i = j + 1
        else:
            i += 1
    return frames


def run_host_exchange(host_cmds, use_ble=True):
    """Run loom_host with a scripted command list and return emitted SysEx byte arrays."""
    with tempfile.TemporaryDirectory(prefix="loom_tosc_") as td:
        syx_path = os.path.join(td, "out.syx")
        xy_path = os.path.join(td, "test.xy")
        with open(xy_path, "w") as f:
            f.write(f"sysex_log {syx_path}\n" + "\n".join(host_cmds) + "\n")
        r = subprocess.run([HOST_BIN, xy_path, td], capture_output=True, text=True, timeout=20)
        if r.returncode != 0:
            raise AssertionError(f"loom_host failed ({r.returncode}):\n{r.stdout}\n{r.stderr}")
        raw = open(syx_path, "rb").read() if os.path.exists(syx_path) else b""
        return parse_sysex_stream(raw), r.stdout


def to_host_sx(frame, use_ble=True):
    if use_ble:
        return "blesx " + "".join(f"{b:02X}" for b in frame)
    return "sysex " + " ".join(f"{b:02X}" for b in frame)


class LiveSession:
    """Replays accumulated host commands so TouchOSC Lua interacts with real loom_host firmware."""

    def __init__(self, tosc: TouchOSCSandbox, use_ble=True):
        self.tosc = tosc
        self.use_ble = use_ble
        self.script = ["wait 1100", "ble connect", "wait 40"] if use_ble else ["wait 40"]
        self.seen_out = 0

    def sync(self, extra_host_cmds=None, wait_ms=320):
        # Forward any pending SysEx sent by TouchOSC Lua into loom_host
        for f in self.tosc.drain_loom_sysex():
            self.script.append(to_host_sx(f, self.use_ble))
        if extra_host_cmds:
            self.script.extend(extra_host_cmds)
        if wait_ms > 0:
            self.script.append(f"wait {wait_ms}")
        frames, stdout = run_host_exchange(self.script, self.use_ble)
        new_frames = frames[self.seen_out:]
        self.seen_out = len(frames)
        for f in new_frames:
            self.tosc.rx_midi(f, 2)
        self.tosc.tick(20)
        return new_frames, stdout


def pad_note_of(row0, col0):
    # row0=0..4 top-to-bottom, col0=0..7 left-to-right -> APC physical note 0..39
    return (4 - row0) * 8 + col0


def test_t01_handshake_and_snapshot():
    tosc = TouchOSCSandbox(TOSC_PATH)
    sess = LiveSession(tosc, use_ble=True)
    tosc.init()
    tosc.tick(20)
    assert "LINKING" in tosc.nodes["link_status"]["values"]["text"]
    frames, _ = sess.sync(wait_ms=400)
    assert len(frames) >= 25, f"Expected full snapshot over BLE, got {len(frames)} frames"
    assert tosc.nodes["link_status"]["values"]["text"] == "● LINKED · LCP v1 · v0.30", tosc.nodes["link_status"]["values"]["text"]
    assert tosc.nodes["scene_now"]["values"]["text"] == "SCENE  S01", tosc.nodes["scene_now"]["values"]["text"]
    # T1 is kit, T2..T8 are synths
    assert tosc.nodes["trk_badge1"]["values"]["text"] == "KIT"
    # Active scene S1 (row 0, col 0 -> note 32) bright white (mode 6, color 3); S2 empty -> off (0, 0)
    assert tosc.apc_pads[pad_note_of(0, 0)] == (6, 3), tosc.apc_pads[pad_note_of(0, 0)]
    assert tosc.apc_pads[pad_note_of(0, 1)] == (0, 0), tosc.apc_pads[pad_note_of(0, 1)]
    # Side button 1 (82) lit solid for Scenes Page A
    assert tosc.apc_btns[82] == 1 and tosc.apc_btns[83] == 0
    print("  [PASS] T01: BLE handshake + full snapshot + UI + grayscale scene LEDs")
    return tosc, sess


def test_t02_track_select_and_held_notes(tosc: TouchOSCSandbox, sess: LiveSession):
    # Select T2 via APC bottom pad (row 4, col 1 -> note 1)
    tosc.apc_note(pad_note_of(4, 1), 127)
    tosc.apc_note(pad_note_of(4, 1), 0)
    sess.sync(wait_ms=250)
    assert tosc.nodes["inst_title"]["values"]["text"].startswith("T2  ·"), tosc.nodes["inst_title"]["values"]["text"]
    assert tosc.nodes["p_name7"]["values"]["text"] == "SUSTAIN", tosc.nodes["p_name7"]["values"]["text"]
    assert tosc.apc_pads[pad_note_of(4, 1)][0] == 6  # T2 bright selected

    # Hold C4 on APC piano keyboard -> must go to T2 (ch 2)
    tosc.drain_loom_midi()
    tosc.key_note(60, 110)
    ms = tosc.drain_loom_midi()
    assert ms == [[0x91, 60, 110]], f"Expected Note On ch2, got {ms}"

    # Switch track directly on FM-1 hardware (turn ALGO +3: T2 -> T5) while C4 is STILL held!
    sess.sync(["turn ALGO 3"], wait_ms=250)
    assert tosc.nodes["inst_title"]["values"]["text"].startswith("T5  ·"), tosc.nodes["inst_title"]["values"]["text"]

    # Play E4 (goes to ch 5) and release C4 (MUST release on ch 2!)
    tosc.key_note(64, 95)
    tosc.key_note(60, 0)
    tosc.key_note(64, 0)
    ms = tosc.drain_loom_midi()
    assert ms == [[0x94, 64, 95], [0x81, 60, 0], [0x84, 64, 0]], f"Bad note pairing: {ms}"

    # Select Aux track COND (turn ALGO +4: T5 -> T6 -> T7 -> T8 -> COND): UI shows AUX while keyboard stays on T5!
    sess.sync(["turn ALGO 3", "wait 60", "turn ALGO 1"], wait_ms=200)
    assert "AUX: COND" in tosc.nodes["inst_title"]["values"]["text"], tosc.nodes["inst_title"]["values"]["text"]
    tosc.key_note(62, 100)
    tosc.key_note(62, 0)
    ms = tosc.drain_loom_midi()
    # After turn ALGO 3 (T5->T8) then ALGO 1 (T8->COND), last playable instrument is T8 (ch 8 = 0x97)!
    assert ms == [[0x97, 62, 100], [0x87, 62, 0]], f"Aux keys should follow T8: {ms}"

    # Phone touch button selects T3
    tosc.tap_button("trk_bg3")
    sess.sync(wait_ms=250)
    assert tosc.nodes["inst_title"]["values"]["text"].startswith("T3  ·"), tosc.nodes["inst_title"]["values"]["text"]

    # APC Left (66) -> T2
    tosc.apc_note(66, 127)
    sess.sync(wait_ms=250)
    assert tosc.nodes["inst_title"]["values"]["text"].startswith("T2  ·"), tosc.nodes["inst_title"]["values"]["text"]
    print("  [PASS] T02: Bidirectional track & aux sync + zero-stuck-note pairing")


def test_t03_preset_and_kit_step(tosc: TouchOSCSandbox, sess: LiveSession):
    before = tosc.nodes["inst_title"]["values"]["text"]
    # APC Down (65) = next preset on T2
    tosc.apc_note(65, 127)
    sess.sync(wait_ms=250)
    after = tosc.nodes["inst_title"]["values"]["text"]
    assert after != before, f"Preset did not change: {before} -> {after}"
    assert tosc.nodes["scene_now"]["values"]["text"] == "SCENE  S01"

    # Phone button Prev preset
    tosc.tap_button("btn_preset_prev")
    sess.sync(wait_ms=250)
    assert tosc.nodes["inst_title"]["values"]["text"] != after

    # Kit step on T1
    tosc.tap_button("trk_bg1")
    sess.sync(wait_ms=250)
    k0 = tosc.nodes["inst_title"]["values"]["text"]
    tosc.tap_button("btn_preset_next")
    sess.sync(wait_ms=250)
    k1 = tosc.nodes["inst_title"]["values"]["text"]
    assert k1 != k0, f"Kit did not change: {k0} -> {k1}"
    print(f"  [PASS] T03: Synth preset & drum kit stepping ({k0} -> {k1})")


def test_t04_encoders_shift_and_engines(tosc: TouchOSCSandbox, sess: LiveSession):
    # On T1 (kit): E2/E3 are REL_ONLY FX offsets
    assert tosc.nodes["p_badge2"]["values"]["text"] == "REL", tosc.nodes["p_badge2"]["values"]["text"]
    assert tosc.nodes["p_val2"]["values"]["text"] == "rel"
    tosc.apc_cc(49, 2)  # E2 +2
    sess.sync(wait_ms=150)

    # Switch to T2 (synth) and test E1 (Level), E7 (Sustain), phone +1, and momentary Shift layer
    tosc.tap_button("trk_bg2")
    sess.sync(wait_ms=250)
    lvl0 = tosc.nodes["p_sub1"]["values"]["text"]
    tosc.apc_cc(48, 125)  # E1 signed -3
    sess.sync(wait_ms=150)
    assert tosc.nodes["p_sub1"]["values"]["text"] != lvl0, "Level did not update"

    sus0 = tosc.nodes["p_sub7"]["values"]["text"]
    tosc.tap_button("plus7")
    sess.sync(wait_ms=150)
    assert tosc.nodes["p_sub7"]["values"]["text"] != sus0, "Sustain touch +1 did not update"

    # Hold APC Shift (note 98) -> immediate switch to Shift layer (S1..S8)
    tosc.apc_note(98, 127)
    tosc.tick(20)
    assert tosc.nodes["p_num1"]["values"]["text"] == "S1"
    assert "SHIFT" in tosc.nodes["layer_title"]["values"]["text"]
    cut0 = tosc.nodes["p_sub1"]["values"]["text"]
    tosc.apc_cc(48, 4)  # S1 Cutoff +4
    sess.sync(wait_ms=150)
    assert tosc.nodes["p_sub1"]["values"]["text"] != cut0, "Shift Cutoff edit failed"
    # Release Shift -> immediate return to primary E1..E8
    tosc.apc_note(98, 0)
    tosc.tick(20)
    assert tosc.nodes["p_num1"]["values"]["text"] == "E1"

    # Switch T2 to acid engine (EG_ACID = 10) -> Shift S7 (Glide) must show N/A & refuse turns
    sess.sync(["param 2 0 10"], wait_ms=250)
    tosc.tap_button("btn_shift_ui")
    tosc.tick(20)
    assert tosc.nodes["p_val7"]["values"]["text"] == "N/A", tosc.nodes["p_val7"]["values"]["text"]
    tosc.drain_loom_sysex()
    tosc.apc_cc(54, 1)  # E7 while Shift on acid -> disabled, no SysEx!
    assert tosc.drain_loom_sysex() == [], "Disabled acid glide should not send PARAM_DELTA"

    # Switch T2 to midi engine (EG_MIDI = 9) -> primary E1..E8 show CC names, Shift unavailable
    sess.sync(["param 2 0 9"], wait_ms=250)
    assert tosc.nodes["p_val1"]["values"]["text"] == "N/A"  # Shift still on -> N/A on MIDI
    tosc.tap_button("btn_shift_ui")
    tosc.tick(20)
    assert tosc.nodes["p_val1"]["values"]["text"] != "N/A"
    print("  [PASS] T04: Encoders, Sustain, Shift layer, Kit REL offsets, Acid/MIDI descriptors")


def test_t05_t08_t09_scenes_transport_mutes(tosc: TouchOSCSandbox, sess: LiveSession):
    # Normal press on empty scene S5 (row 0, col 4 -> note 36) must NOT create
    tosc.drain_loom_sysex()
    tosc.apc_note(pad_note_of(0, 4), 127)
    tosc.tick(20)
    assert tosc.drain_loom_sysex() == [], "Plain press on empty scene must not transmit"
    assert "empty" in tosc.nodes["status_left"]["values"]["text"].lower()

    # Shift + empty pad S5 -> SCENE_CREATE
    tosc.apc_note(98, 127)
    tosc.apc_note(pad_note_of(0, 4), 127)
    tosc.apc_note(98, 0)
    sess.sync(wait_ms=200)
    assert tosc.nodes["scene_now"]["values"]["text"] == "SCENE  S05", tosc.nodes["scene_now"]["values"]["text"]
    assert tosc.apc_pads[pad_note_of(0, 4)] == (6, 3)  # S5 active white
    assert tosc.apc_pads[pad_note_of(0, 0)] == (1, 3)  # S1 existing dim white

    # Side button 1 (82) pressed while already in Scenes -> toggle to Page B (17-32)
    tosc.apc_note(82, 127)
    sess.sync(wait_ms=150)
    assert tosc.apc_btns[82] == 2  # blinking green = Page B
    assert "OFF" in tosc.nodes["scene_meta"]["values"]["text"], tosc.nodes["scene_meta"]["values"]["text"]
    # Toggle back to Page A via phone button
    tosc.tap_button("btn_scene_pg")
    sess.sync(wait_ms=150)
    assert tosc.apc_btns[82] == 1

    # T08: Transport Play (91) -> cue S1 while playing -> pulsing white (mode 9, color 3)!
    tosc.apc_note(91, 127)
    sess.sync(wait_ms=120)
    assert tosc.apc_btns[91] == 1
    tosc.apc_note(pad_note_of(0, 0), 127)  # queue S1
    sess.sync(wait_ms=120)
    assert tosc.nodes["scene_now"]["values"]["text"] == "S05 → S01", tosc.nodes["scene_now"]["values"]["text"]
    assert tosc.apc_pads[pad_note_of(0, 0)] == (9, 3), f"Expected pulsing white 0x99, got {tosc.apc_pads[pad_note_of(0, 0)]}"

    # Record while playing (93) -> latched live rec (btn LED 93 = 1)
    tosc.apc_note(93, 127)
    sess.sync(wait_ms=120)
    assert tosc.apc_btns[93] == 1

    # Tempo +1 BPM via phone button
    tosc.tap_button("btn_bpm_up")
    sess.sync(wait_ms=120)
    assert tosc.nodes["bpm_val"]["values"]["text"] == "121.0", tosc.nodes["bpm_val"]["values"]["text"]

    # Stop All Clips (81) -> stops playback & clears rec latch
    tosc.apc_note(81, 127)
    sess.sync(wait_ms=150)
    assert tosc.apc_btns[91] == 0 and tosc.apc_btns[93] == 0

    # Record while stopped (93) -> step record arm (btn LED 93 = 2)
    tosc.apc_note(93, 127)
    sess.sync(wait_ms=120)
    assert tosc.apc_btns[93] == 2 and tosc.nodes["btn_rec_cap"]["values"]["text"] == "● ARM"
    tosc.apc_note(93, 127)  # disarm
    sess.sync(wait_ms=120)
    assert tosc.apc_btns[93] == 0

    # T09: Distinct Note Mute (Shift + bottom pad T3), Mix Audio Mute, Solo
    tosc.tap_button("trk_bg3")
    sess.sync(wait_ms=200)
    tosc.apc_note(98, 127)
    tosc.apc_note(pad_note_of(4, 2), 127)  # Shift + T3 bottom pad -> note mute
    tosc.apc_note(98, 0)
    sess.sync(wait_ms=150)
    assert tosc.nodes["trk_badge3"]["values"]["text"] == "MUTE", tosc.nodes["trk_badge3"]["values"]["text"]

    tosc.tap_button("btn_mute_audio")
    sess.sync(wait_ms=150)
    assert tosc.nodes["trk_badge3"]["values"]["text"] == "MIX M", tosc.nodes["trk_badge3"]["values"]["text"]

    tosc.tap_button("btn_solo")
    sess.sync(wait_ms=150)
    assert tosc.nodes["trk_badge3"]["values"]["text"] == "SOLO", tosc.nodes["trk_badge3"]["values"]["text"]
    print("  [PASS] T05/T08/T09: Grayscale scenes, cue pulse, Page A/B, transport/rec/tempo, mutes/solo")


def test_t06_t07_t10_meters_drums_resilience(tosc: TouchOSCSandbox, sess: LiveSession):
    # T06: 3-segment APC meters + high-res phone bars + incremental LED diffing
    def mk_meters(seq, vals):
        return [0xF0, 0x7D, 0x4C, 0x43, 0x01, 0x4B, seq] + vals + [0xF7]

    # Verify fragmented SysEx reassembly (in case iOS BLE splits a SysEx across two callbacks)
    frag_m = mk_meters(0, [0, 0, 0, 0, 100, 0, 0, 0])
    tosc.rx_midi(frag_m[:8], 2)
    tosc.rx_midi(frag_m[8:], 2)
    tosc.tick(20)
    assert tosc.nodes["trk_mfill5"]["visible"], "Fragmented SysEx reassembly failed"

    tosc.tx_apc.clear()
    tosc.rx_midi(mk_meters(1, [0, 20, 65, 115, 0, 0, 0, 0]), 2)
    tosc.tick(20)
    # T2 (20): low lit, mid/hi off
    assert tosc.apc_pads[pad_note_of(4, 1)][0] >= 4
    assert tosc.apc_pads[pad_note_of(3, 1)] == (0, 0)
    assert tosc.apc_pads[pad_note_of(2, 1)] == (0, 0)
    # T3 (65): low + mid lit, hi off
    assert tosc.apc_pads[pad_note_of(3, 2)][0] == 3
    assert tosc.apc_pads[pad_note_of(2, 2)] == (0, 0)
    # T4 (115): all 3 segments lit
    assert tosc.apc_pads[pad_note_of(2, 3)][0] == 6
    assert tosc.nodes["trk_mfill4"]["visible"] and tosc.nodes["trk_mfill4"]["frame"]["w"] > 80
    # Re-sending identical meters must emit ZERO APC LED traffic (diff cache!)
    tosc.tx_apc.clear()
    tosc.rx_midi(mk_meters(2, [0, 20, 65, 115, 0, 0, 0, 0]), 2)
    assert tosc.tx_apc == [], f"Expected 0 redundant LED updates, got {len(tosc.tx_apc)}"

    # T07: 6-column drum mode -> always targets T1 kit, never changes selected melodic T3
    tosc.apc_note(83, 127)
    tosc.tick(20)
    assert tosc.apc_btns[83] == 1 and tosc.apc_btns[82] == 0
    assert tosc.nodes["inst_title"]["values"]["text"].startswith("T3  ·")  # melodic track untouched!
    assert tosc.apc_pads[pad_note_of(0, 6)] == (0, 0)  # col 7 inactive
    assert tosc.apc_pads[pad_note_of(1, 5)] == (0, 0)  # row 2 col 6 inactive

    tosc.drain_loom_midi()
    # Press Kick (row 0, col 0 -> note 32) and Perc 4 (row 1, col 4 -> note 28)
    tosc.apc_note(pad_note_of(0, 0), 127)
    tosc.apc_note(pad_note_of(1, 4), 127)
    assert tosc.apc_pads[pad_note_of(0, 0)] == (6, 3)  # white flash on hit
    tosc.apc_note(pad_note_of(0, 0), 0)
    tosc.apc_note(pad_note_of(1, 4), 0)
    ms = tosc.drain_loom_midi()
    assert ms == [[0x90, 36, 100], [0x90, 46, 100], [0x80, 36, 0], [0x80, 46, 0]], f"Bad drum MIDI: {ms}"

    # Remote DRUM_HITS flash & expiry
    tosc.rx_midi([0xF0, 0x7D, 0x4C, 0x43, 0x01, 0x4C, 0, 0x02, 0x00, 0xF7], 2)  # Snare hit on T1
    assert tosc.apc_pads[pad_note_of(0, 1)] == (6, 3)
    tosc.tick(120)
    assert tosc.apc_pads[pad_note_of(0, 1)] == (5, 9)  # back to resting Snare color

    # Config overlay + non-kit drum safety check (change KIT_TRACK to T2 which is midi, not kit!)
    tosc.tap_button("btn_cfg")
    tosc.tick(20)
    assert tosc.nodes["cfg_bg"]["visible"]
    tosc.tap_button("cfg_kit")
    tosc.tick(20)
    assert tosc.nodes["cfg_kit_cap"]["values"]["text"] == "KIT TRACK: T2"
    tosc.tap_button("cfg_close")
    tosc.tick(20)
    assert not tosc.nodes["cfg_bg"]["visible"]
    tosc.drain_loom_midi()
    tosc.apc_note(pad_note_of(0, 0), 127)
    assert tosc.drain_loom_midi() == [], "Non-kit track must block drum pad triggers!"
    assert "NOT A KIT" in tosc.nodes["scene_meta"]["values"]["text"]

    # T10: Disconnect watchdog clears meters & held notes; reconnect auto-resyncs
    tosc.key_note(60, 100)
    tosc.drain_loom_midi()
    tosc.drain_loom_sysex()
    tosc.tick(6500)  # triggers lightweight keepalive HELLO (no auto-snap)
    sx = tosc.drain_loom_sysex()
    assert len(sx) == 1 and sx[0][5] == 0x01 and (sx[0][7] & 8) == 0, f"Expected keepalive HELLO without AUTO_SNAP, got {sx}"
    tosc.tick(2600)  # 2nd ping
    tosc.drain_loom_sysex()
    tosc.tick(2600)  # timeout -> offline!
    assert "OFFLINE" in tosc.nodes["link_status"]["values"]["text"]
    assert not tosc.nodes["trk_mfill4"]["visible"]  # stale meter cleared!
    rel = tosc.drain_loom_midi()
    assert any(m[0] == 0x82 and m[1] == 60 for m in rel), f"Held key should release on disconnect: {rel}"

    # Reconnect via SYNC -> full snapshot restores linked state!
    tosc.tap_button("btn_sync")
    sess.sync(wait_ms=400)
    assert tosc.nodes["link_status"]["values"]["text"] == "● LINKED · LCP v1 · v0.30"

    # Stock v0.30 fallback toggle + restore
    tosc.tap_button("btn_compat")
    tosc.tick(20)
    assert "STOCK" in tosc.nodes["link_status"]["values"]["text"]
    assert tosc.nodes["p_val7"]["values"]["text"] == "N/A"  # Sustain disabled in Stock mode
    tosc.drain_loom_midi()
    tosc.apc_cc(48, 1)  # E1 -> Stock relative CC 7
    ms = tosc.drain_loom_midi()
    assert len(ms) == 1 and (ms[0][0] & 0xF0) == 0xB0 and ms[0][1] == 7 and ms[0][2] == 1
    tosc.tap_button("btn_compat")
    sess.sync(wait_ms=400)
    assert tosc.nodes["link_status"]["values"]["text"] == "● LINKED · LCP v1 · v0.30"
    print("  [PASS] T06/T07/T10: 3-seg meters, drum mode + safety, keepalive/disconnect/reconnect, Stock fallback")


def main():
    assert os.path.exists(HOST_BIN), f"Missing {HOST_BIN} — run ./build.sh --host first"
    assert os.path.exists(TOSC_PATH), f"Missing {TOSC_PATH} — run tools/loom_control/build_tosc.py first"
    print(f"Testing {TOSC_PATH} in strict TouchOSC Lua 5.1 sandbox against {HOST_BIN}...")
    tosc, sess = test_t01_handshake_and_snapshot()
    test_t02_track_select_and_held_notes(tosc, sess)
    test_t03_preset_and_kit_step(tosc, sess)
    test_t04_encoders_shift_and_engines(tosc, sess)
    test_t05_t08_t09_scenes_transport_mutes(tosc, sess)
    test_t06_t07_t10_meters_drums_resilience(tosc, sess)
    print("ALL TOUCHOSC v0.7 RESTRICTED-LUA + LIVE FIRMWARE TESTS PASSED!")


if __name__ == "__main__":
    main()
