#!/usr/bin/env python3
# SPDX-License-Identifier: MPL-2.0
"""End-to-end host simulator tests for Live Control Protocol (LCP v1) covering T01-T11."""
import array
import io
import os
import subprocess
import sys
import tempfile
import wave
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
HOST = Path(os.environ.get("LOOM_HOST", ROOT / "app/build/host/loom_host"))   # (the card build's: loom-card_host)

HDR = bytes([0x7D, 0x4C, 0x50, 0x01])

# Commands
CMD_HELLO = 0x01
CMD_GET_STATE = 0x02
CMD_SELECT_TRACK = 0x03
CMD_PRESET_STEP = 0x04
CMD_PRESET_LOAD = 0x05
CMD_PARAM_DELTA = 0x07
CMD_PARAM_SET = 0x08
CMD_SCENE_SELECT = 0x09
CMD_SCENE_CREATE = 0x0A
CMD_SCENE_PAGE = 0x0B
CMD_TRANSPORT_SET = 0x0C
CMD_RECORD_SET = 0x0D
CMD_PANIC = 0x0E
CMD_TEMPO_SET = 0x0F
CMD_MUTE_SET = 0x10
CMD_PATTERN_SELECT = 0x11
CMD_BYE = 0x13
CMD_DRUM_STEPS_GET = 0x14
CMD_DRUM_STEP_TOGGLE = 0x15
CMD_SCENE_CLEAR = 0x16
CMD_PATTERN_CLEAR = 0x17
CMD_UI_NAV = 0x18
CMD_PATTERN_CLONE = 0x19
CMD_TRACK_STEPS_GET = 0x1A
CMD_STEP_PAD = 0x1B
CMD_BRAIN_KEY = 0x1C
CMD_CLIP_PASTE = 0x1D
CMD_PATTERN_LEN = 0x1E
CMD_MENU_ROW = 0x1F
CMD_WATCH = 0x20
CMD_VERSION = 0x21
CMD_THEME = 0x22

# Messages
MSG_HELLO_REPLY = 0x40
MSG_ACK = 0x41
MSG_BOUNDARY = 0x42
MSG_TRACK_SEL = 0x43
MSG_TRACK_INFO = 0x44
MSG_PARAM_DESC = 0x45
MSG_PARAM_STATE = 0x46
MSG_SCENE_MASK = 0x47
MSG_SCENE_STATE = 0x48
MSG_TRANSPORT = 0x49
MSG_MUTES = 0x4A
MSG_METERS = 0x4B
MSG_DRUM_HITS = 0x4C
MSG_PATTERNS = 0x4E
MSG_SONG = 0x4F
MSG_DRUM_STEPS = 0x50
MSG_PLAYHEAD = 0x51
MSG_TRACK_STEPS = 0x52
MSG_AUX_PATTERNS = 0x53
MSG_MENU = 0x54
MSG_MENU_ROW = 0x55
MSG_MENU_OPTS = 0x56
MSG_CHUNK = 0x57
MSG_MIRROR_INFO = 0x58
MSG_VERSION = 0x59
MSG_THEME = 0x5A


def s7(v: int) -> int:
    return v & 0x7F


def lcp_hex(cmd: int, req: int, *args: int) -> str:
    b = [0xF0, 0x7D, 0x4C, 0x50, 0x01, cmd, req, *args, 0xF7]
    return " ".join(f"{x:02X}" for x in b)


def parse_sysex_stream(raw: bytes) -> list[bytes]:
    frames = []
    i = 0
    while i < len(raw):
        if raw[i] == 0xF0:
            j = raw.find(b"\xF7", i + 1)
            assert j != -1, f"unterminated SysEx at offset {i}"
            frames.append(raw[i : j + 1])
            i = j + 1
        else:
            i += 1
    return frames


def decode_lcp(frame: bytes) -> dict | None:
    if len(frame) < 7 or frame[0] != 0xF0 or frame[-1] != 0xF7:
        return None
    if frame[1:5] != HDR:
        return {"raw": frame}
    msg = frame[5]
    d = frame[6:-1]
    out = {"msg": msg, "raw": d}
    if msg == MSG_HELLO_REPLY:
        out.update(req=d[0], ver=d[1], fw=(d[2], d[3]), caps=d[4] | (d[5] << 7),
                   ntrk=d[6], nscene=d[7], kit0=d[8], gen=d[9], slot=d[10], rev=d[11])
    elif msg == MSG_ACK:
        out.update(req=d[0], cmd=d[1], status=d[2], rev=d[3])
    elif msg == MSG_BOUNDARY:
        out.update(kind=d[0], req=d[1], gen=d[2], slot=d[3], rev=d[4])
    elif msg == MSG_TRACK_SEL:
        out.update(rev=d[0], ui_trk=d[1], inst_trk=d[2], dsound=d[3], page=d[4] if len(d) > 4 else None)
    elif msg == MSG_TRACK_INFO:
        nlen = d[12]
        end = 13 + nlen
        out.update(rev=d[0], trk=d[1], ch=d[2], midi_out=d[3], eng=d[4], kslot=d[5],
                   rgb=(d[6], d[7], d[8]), pkind=d[9], pid=d[10] | (d[11] << 7),
                   name=d[13 : end].decode("ascii"),
                   kit0=d[end] if len(d) > end else None)
    elif msg == MSG_PARAM_DESC:
        nlen = d[10]
        name = d[11 : 11 + nlen].decode("ascii")
        tpos = 11 + nlen
        tlen = d[tpos]
        txt = d[tpos + 1 : tpos + 1 + tlen].decode("ascii")
        out.update(rev=d[0], trk=d[1], pid=d[2], flags=d[3],
                   lo=d[4] | (d[5] << 7), hi=d[6] | (d[7] << 7), val=d[8] | (d[9] << 7),
                   name=name, txt=txt)
    elif msg == MSG_PARAM_STATE:
        tlen = d[8]
        txt = d[9 : 9 + tlen].decode("ascii")
        out.update(rev=d[0], trk=d[1], pid=d[2], flags=d[3],
                   val=d[4] | (d[5] << 7), live=d[6] | (d[7] << 7), txt=txt)
    elif msg == MSG_SCENE_MASK:
        mask = sum(d[1 + i] << (7 * i) for i in range(5))
        out.update(rev=d[0], mask=mask)
    elif msg == MSG_SCENE_STATE:
        out.update(rev=d[0], active=d[1], cued=d[2], policy=d[3], page=d[4])
    elif msg == MSG_TRANSPORT:
        out.update(rev=d[0], play=d[1], rec=d[2], rmode=d[3], cin=d[4],
                   clk=d[5], song_on=d[6], bpm_x10=d[7] | (d[8] << 7))
    elif msg == MSG_MUTES:
        note = d[1] | (d[2] << 7)
        solo = d[3] | (d[4] << 7)
        mix = [(d[5] >> 0) & 3, (d[5] >> 2) & 3, (d[5] >> 4) & 3,
               (d[6] >> 0) & 3, (d[6] >> 2) & 3, (d[6] >> 4) & 3,
               (d[7] >> 0) & 3, (d[7] >> 2) & 3]
        km = d[8] | (d[9] << 7)
        kx = d[10] | (d[11] << 7)
        out.update(rev=d[0], note=note, solo=solo, mix=mix, km=km, kx=kx)
    elif msg == MSG_METERS:
        out.update(seq=d[0], peaks=list(d[1:9]))
    elif msg == MSG_DRUM_HITS:
        out.update(trk=d[0], mask=d[1] | (d[2] << 7))
    elif msg == MSG_PATTERNS:
        u = 0
        if len(d) >= 27:
            for i in range(10):
                u |= d[17 + i] << (7 * i)
        out.update(rev=d[0], pats=list(d[1:9]), cued=list(d[9:17]), used=u)
    elif msg == MSG_SONG:
        out.update(rev=d[0], len=d[1], loop=d[2], song_on=d[3], pos=d[4], rep=d[5], scene=d[6])
    elif msg == MSG_DRUM_STEPS:
        n_m = (len(d) - 6) // 3
        masks = [d[6 + 3 * i] | (d[7 + 3 * i] << 7) | ((d[8 + 3 * i] & 3) << 14) for i in range(n_m)]
        out.update(rev=d[0], trk=d[1], sound=d[2], pg=d[3], len=d[4] | (d[5] << 7), masks=masks)
    elif msg == MSG_PLAYHEAD:
        out.update(trk=d[0], step_lo=d[1], step_hi=d[2])
    elif msg == MSG_TRACK_STEPS:
        u16 = lambda o: d[o] | (d[o + 1] << 7) | ((d[o + 2] & 3) << 14)
        out.update(rev=d[0], trk=d[1], pg=d[2], len=d[3] | (d[4] << 7),
                   steps=u16(5), tails=u16(8), held=u16(11))
    elif msg == MSG_AUX_PATTERNS:
        u = 0
        for i in range(5):
            u |= d[9 + i] << (7 * i)
        out.update(rev=d[0], pats=list(d[1:5]), cued=list(d[5:9]), used=u)
    elif msg == MSG_MENU:
        out.update(flags=d[0], gen=d[1], depth=d[2], n=d[3], sel=d[4], first=d[5] | (d[6] << 7),
                   total=d[7] | (d[8] << 7), title=d[10 : 10 + d[9]].decode("ascii"))
    elif msg == MSG_MENU_ROW:
        nlen = d[3]
        out.update(gen=d[0], row=d[1], type=d[2] & 7, off=bool(d[2] & 8), opens=bool(d[2] & 16), lst=bool(d[2] & 32), amount=bool(d[2] & 64),
                   name=d[4 : 4 + nlen].decode("ascii"), val=d[5 + nlen : 5 + nlen + d[4 + nlen]].decode("ascii"))
    elif msg == MSG_MENU_OPTS:
        names, o = [], 6
        for _ in range(d[5]):
            names.append(d[o + 1 : o + 1 + d[o]].decode("ascii"))
            o += 1 + d[o]
        out.update(gen=d[0], row=d[1], n=d[2], cur=d[3], start=d[4], names=names)
        if not d[2]:                                                    # an amount: its last place, its place
            out.update(hi=d[o] | (d[o + 1] << 7), val=d[o + 2] | (d[o + 3] << 7))
    elif msg == MSG_VERSION:
        v = 6 + d[5]
        out.update(req=d[0], build=d[1] | (d[2] << 7), interface=d[3], card=d[4], name=d[6 : v].decode("ascii"),
                   version=d[v + 1 : v + 1 + d[v]].decode("ascii"), rest=d[v + 1 + d[v]:])
    elif msg == MSG_THEME:
        assert len(d) == 73, len(d)
        out.update(slot=d[0], words=[d[i] | d[i + 1] << 7 | d[i + 2] << 14 for i in range(1, 73, 3)])
    return out


def run_scenario(script_lines: list[str], keep: dict | None = None, env: dict | None = None) -> tuple[str, list[dict]]:
    with tempfile.TemporaryDirectory(prefix="spool_ctl_") as td:
        td_path = Path(td)
        syx_path = td_path / "out.syx"
        xy_path = td_path / "test.xy"
        lines = [f"sysex_log {syx_path}", *script_lines]
        xy_path.write_text("\n".join(lines) + "\n")
        r = subprocess.run([str(HOST), str(xy_path), str(td_path)], capture_output=True, text=True, env={**os.environ, **(env or {})})
        if r.returncode != 0:
            raise AssertionError(f"loom_host failed (rc={r.returncode}):\n{r.stdout}\n{r.stderr}")
        raw = syx_path.read_bytes() if syx_path.exists() else b""
        for name in keep or ():                                          # (files the script wrote)
            keep[name] = (td_path / name).read_bytes()
        msgs = [decode_lcp(f) for f in parse_sysex_stream(raw)]
        return r.stdout, [m for m in msgs if m is not None]


def test_silent_before_hello():
    _, msgs = run_scenario([
        "wait 100",
        "midi 91 3C 64",
        "wait 100",
        "midi 81 3C 00",
        "turn ALGO 1",
        "wait 100",
    ])
    assert len(msgs) == 0, f"expected zero unsolicited SysEx before HELLO, got {len(msgs)}"
    print("  ok   silent before HELLO (zero unsolicited traffic)")


def test_t01_handshake_and_reconnect():
    # HELLO with all caps + AUTO_SNAP (0x3F = state|meters|drum_hits|auto_snap|patsong|shift)
    _, msgs = run_scenario([
        "wait 40",
        f"sysex {lcp_hex(CMD_HELLO, 1, 0x3F, 0x00, 50)}",
        "wait 250",
        "expect dirty 0",
        "usb unplug",
        "wait 60",
        "usb plug",
        "wait 40",
        f"sysex {lcp_hex(CMD_HELLO, 2, 0x3F, 0x00, 50)}",
        "wait 250",
    ])
    hellos = [m for m in msgs if m.get("msg") == MSG_HELLO_REPLY]
    assert len(hellos) == 2, f"expected 2 HELLO_REPLYs (boot + reconnect), got {len(hellos)}"
    h = hellos[0]
    assert h["ver"] == 1 and h["fw"] == (0, 48) and h["ntrk"] == 8 and h["nscene"] == 32 and h["kit0"] == 36
    bounds = [m for m in msgs if m.get("msg") == MSG_BOUNDARY]
    assert [(b["kind"], b["req"]) for b in bounds] == [(0, 1), (1, 1), (0, 2), (1, 2)]
    trks = [m for m in msgs if m.get("msg") == MSG_TRACK_INFO][:8]
    assert len(trks) == 8 and [t["trk"] for t in trks] == list(range(8))
    assert trks[0]["eng"] == 8  # T1 is EG_DRUMLINE
    assert trks[0]["kit0"] == 36  # trailing kit_note0 on drum kit
    assert trks[1]["kit0"] == 0x7F  # 0x7F on non-drum track
    assert trks[0]["rgb"] != (0, 0, 0)  # real theme RGB color reported
    pdescs = [m for m in msgs if m.get("msg") == MSG_PARAM_DESC][:8]
    assert len(pdescs) == 8 and [p["pid"] for p in pdescs] == list(range(8))
    # T1 boots on P_STEPS: slots 0..3 are Top 4 encoders (master, select, presets, algo); 4..7 always mirror current page (P_STEPS)
    assert [pdescs[i]["name"] for i in range(4)] == ["Master", "Select", "Presets", "Algorithm"]
    assert [pdescs[i]["name"] for i in range(4, 8)] == ["Pattern", "Pat Len", "Scale", "Direction"]
    assert not (h["caps"] & (1 << 5))  # CAP_SHIFT_PRM retired
    smasks = [m for m in msgs if m.get("msg") == MSG_SCENE_MASK]
    assert smasks[0]["mask"] & 1 == 1
    sstates = [m for m in msgs if m.get("msg") == MSG_SCENE_STATE]
    assert sstates[0]["active"] == 0 and sstates[0]["cued"] == 0x7F and sstates[0]["raw"][5] == 2  # default b/w theme
    assert sstates[0]["raw"][6] == 4  # the battery: the simulator's is full (3 bars, 1 more: 0 is "not read yet")
    print("  ok   T01 startup handshake, full snapshot, untouched project, reconnect")


def test_t02_t03_t04_tracks_presets_params():
    _, msgs = run_scenario([
        "wait 40",
        f"sysex {lcp_hex(CMD_HELLO, 1, 0x1F, 0x00, 67)}",
        "wait 250",
        # T02: Select T2 (index 1) from controller and jump to ENV (ADSR) + Sends via UI_NAV
        f"sysex {lcp_hex(CMD_SELECT_TRACK, 10, 1)}",
        "wait 120",
        f"sysex {lcp_hex(CMD_UI_NAV, 16, 15)}",  # UI_NAV_FX_SENDS -> P_SENDS (mirrored on Row 2!)
        "wait 120",
        "expect trk 2",
        # T03: Step preset forward on T2 (synth) and T1 (kit)
        f"sysex {lcp_hex(CMD_PRESET_STEP, 11, 1, s7(1))}",
        "wait 120",
        f"sysex {lcp_hex(CMD_PRESET_STEP, 12, 0, s7(1))}",
        "wait 120",
        # T04: On P_SENDS, Row 2 pid 7 is Level (TP_LEVEL): set to 80, then hardware edit 95 -> 110 + undo back to 95
        f"sysex {lcp_hex(CMD_PARAM_SET, 13, 1, 7, 80, 0)}",
        "wait 40",
        "expect par2.48 80",
        "param 2 level 95",
        "wait 1200",
        f"sysex {lcp_hex(CMD_PARAM_SET, 19, 1, 7, 110, 0)}",
        "wait 80",
        "expect par2.48 110",
        "undo",
        "wait 80",
        "expect par2.48 95",
        # Jump to ENV (UI_NAV 16): Row 2 pid 6 is Sustain (TP_S): set to 55 then delta +5 -> 60
        f"sysex {lcp_hex(CMD_UI_NAV, 17, 16)}",
        "wait 120",
        f"sysex {lcp_hex(CMD_PARAM_SET, 14, 1, 6, 55, 0)}",
        "wait 40",
        "expect par2.11 55",
        f"sysex {lcp_hex(CMD_PARAM_DELTA, 15, 1, 6, s7(5))}",
        "wait 40",
        "expect par2.11 60",
        "turn ALGO 3",  # T2 -> T5
        "wait 150",
        "expect trk 5",
        # Aux track selection (AUX_FX1 = 10) keeps inst_trk = 4 (T5)
        f"sysex {lcp_hex(CMD_SELECT_TRACK, 18, 10)}",
        "wait 80",
    ])
    acks = {m["req"]: m for m in msgs if m.get("msg") == MSG_ACK}
    for r in (10, 11, 12, 13, 14, 15, 16, 17, 18, 19):
        assert acks[r]["status"] == 0, f"req={r} failed: {acks[r]}"
    # Verify T2 descriptors include level (pid 7 on P_SENDS) and sustain (pid 6 on P_ENV)
    t2_descs = [m for m in msgs if m.get("msg") == MSG_PARAM_DESC and m["trk"] == 1]
    assert any(m["pid"] == 7 and m["name"] == "Level" for m in t2_descs), f"expected level on P_SENDS: {t2_descs}"
    assert any(m["pid"] == 6 and m["name"] == "Sustain" for m in t2_descs), f"expected sustain on P_ENV: {t2_descs}"
    # Verify PARAM_STATE confirmations reported 80, 95, 110, and undo back to 95 on pid 7 (level)
    p7_vals = [m["val"] for m in msgs if m.get("msg") == MSG_PARAM_STATE and m["trk"] == 1 and m["pid"] == 7]
    assert 80 in p7_vals and 95 in p7_vals and 110 in p7_vals and 95 in p7_vals[-2:], f"p7_vals={p7_vals}"
    p6_vals = [m["val"] for m in msgs if m.get("msg") == MSG_PARAM_STATE and m["trk"] == 1 and m["pid"] == 6]
    assert 55 in p6_vals and 60 in p6_vals
    # Verify kit preset step updated T1 name away from "Loom"
    t1_names = [m["name"] for m in msgs if m.get("msg") == MSG_TRACK_INFO and m["trk"] == 0]
    assert len(set(t1_names)) >= 2, f"expected T1 kit name to change on PRESET_STEP: {t1_names}"
    # Verify FM-1 hardware track change + aux selection
    sels = [(m["ui_trk"], m["inst_trk"]) for m in msgs if m.get("msg") == MSG_TRACK_SEL]
    assert (1, 1) in sels and (4, 4) in sels and (10, 4) in sels, f"sels={sels}"
    print("  ok   T02/T03/T04 bidirectional track select, aux, synth/kit preset step, mirrored Sends/ENV params & undo")


def test_t05_t08_t09_scenes_transport_mutes():
    _, msgs = run_scenario([
        "wait 40",
        f"sysex {lcp_hex(CMD_HELLO, 1, 0x3F, 0x00, 67)}",
        "wait 250",
        # T05: Empty scene safeguard (scene 3 unused -> ERR_EMPTY = 4)
        f"sysex {lcp_hex(CMD_SCENE_SELECT, 20, 3, 0)}",
        "wait 40",
        "expect scene 1",
        # Explicit create scene 3 (S4)
        f"sysex {lcp_hex(CMD_SCENE_CREATE, 21, 3, 1)}",
        "wait 80",
        "expect scene 4",
        # Scene page toggle
        f"sysex {lcp_hex(CMD_SCENE_PAGE, 22, 0x7F)}",
        "wait 40",
        # T08: Tempo set & Play with internal clock (default clock is receive, still plays internally when no ext clock)
        f"sysex {lcp_hex(CMD_TEMPO_SET, 23, 1350 & 0x7F, 1350 >> 7)}",
        "wait 40",
        "expect tempo 135",
        f"sysex {lcp_hex(CMD_TRANSPORT_SET, 24, 1)}",  # PLAY
        "wait 80",
        "expect playing 1",
        # Cue scene 0 while playing -> must report active=3, cued=0 first, then land at next bar!
        f"sysex {lcp_hex(CMD_SCENE_SELECT, 25, 0, 0)}",
        "wait 80",
        "expect scene 4",
        "wait 2200",  # > 1 bar at 135 BPM (~1.78 s)
        "expect scene 1",
        # Record latched while playing, then Stop clears latch
        f"sysex {lcp_hex(CMD_RECORD_SET, 26, 1)}",
        "wait 80",
        f"sysex {lcp_hex(CMD_TRANSPORT_SET, 27, 0)}",  # STOP
        "wait 80",
        "expect playing 0",
        # Step record arm while stopped
        f"sysex {lcp_hex(CMD_RECORD_SET, 28, 2)}",
        "wait 60",
        f"sysex {lcp_hex(CMD_RECORD_SET, 29, 0)}",
        "wait 60",
        # T09: Note mute T2, Mix audio mute T3, Solo T4, Kit sound note mute T1 snd 1, Kit sound audio mute T1 snd 2
        f"sysex {lcp_hex(CMD_MUTE_SET, 30, 0, 1, 0, 1)}",  # note mute T2
        "wait 40",
        "expect mute 2",
        f"sysex {lcp_hex(CMD_MUTE_SET, 31, 1, 2, 0, 2)}",  # mix wet-only T3
        "wait 40",
        f"sysex {lcp_hex(CMD_MUTE_SET, 32, 2, 3, 0, 1)}",  # solo T4
        "wait 40",
        f"sysex {lcp_hex(CMD_MUTE_SET, 33, 3, 0, 1, 1)}",  # kit note mute T1 snd 1
        "wait 40",
        f"sysex {lcp_hex(CMD_MUTE_SET, 34, 4, 0, 2, 1)}",  # kit audio mute T1 snd 2
        "wait 40",
        # Project reset bumps proj_gen and streams fresh snapshot
        "projnew",
        "wait 250",
    ])
    acks = {m["req"]: m for m in msgs if m.get("msg") == MSG_ACK}
    assert acks[20]["status"] == 4  # LCP_ERR_EMPTY safeguard
    assert all(acks[k]["status"] == 0 for k in (21, 22, 23, 24, 25, 26, 27, 28, 29, 30, 31, 32, 33, 34))
    masks = [m["mask"] for m in msgs if m.get("msg") == MSG_SCENE_MASK]
    assert (masks[0] & (1 << 3)) == 0 and any(m & (1 << 3) for m in masks)
    sstates = [(m["active"], m["cued"], m["page"]) for m in msgs if m.get("msg") == MSG_SCENE_STATE]
    assert any(a == 3 and c == 0 for a, c, _ in sstates), f"missing cued state before landing: {sstates}"
    assert any(a == 0 and c == 0x7F for a, c, _ in sstates[-3:]), f"missing landed state: {sstates}"
    assert any(pg == 1 for _, _, pg in sstates)
    trans = [(m["play"], m["rec"], m["bpm_x10"]) for m in msgs if m.get("msg") == MSG_TRANSPORT]
    assert any(p == 1 and r == 4 and b == 1350 for p, r, b in trans), f"missing live latched rec: {trans}"
    assert any(p == 0 and r == 1 for p, r, _ in trans), f"missing armed step rec: {trans}"
    assert trans[-1][0] == 0 and trans[-1][1] == 0
    mutes = [m for m in msgs if m.get("msg") == MSG_MUTES]
    assert any(m["note"] == 2 and m["mix"][2] == 2 and m["solo"] == (1 << 3) and m["km"] == (1 << 1) and m["kx"] == (1 << 2) for m in mutes)
    # Project new triggered fresh STATE_BOUNDARY with incremented proj_gen
    gens = [m["gen"] for m in msgs if m.get("msg") == MSG_BOUNDARY and m["kind"] == 0]
    assert len(gens) >= 2 and gens[-1] != gens[0], f"projnew did not bump proj_gen: {gens}"
    print("  ok   T05/T08/T09 scenes/cue/safeguard, transport/record/tempo, mutes/solo, projnew snapshot")


def test_armed_rec_then_play():
    """Record armed while stopped, then play: live recording, without a count-in too (as REC, then PLAY on the FM-1)."""
    _, msgs = run_scenario([
        "wait 40",
        sx(CMD_HELLO, 1, 0x3F, 0x00, 50),
        "wait 200",
        sx(CMD_SELECT_TRACK, 2, 1),
        "wait 60",
        sx(CMD_RECORD_SET, 3, 2),
        "wait 60",
        sx(CMD_TRANSPORT_SET, 4, 1),
        "wait 200",
        sx(CMD_TRANSPORT_SET, 5, 0),
        "wait 60",
    ])
    assert all(acks_of(msgs)[k] == 0 for k in (2, 3, 4, 5)), acks_of(msgs)
    trans = [(m["play"], m["rec"]) for m in msgs if m.get("msg") == MSG_TRANSPORT]
    assert (0, 1) in trans and (1, 4) in trans and trans[-1] == (0, 0), trans
    print("  ok   Record armed, then play: live recording")


def test_t06_t07_t10_meters_drums_robustness():
    _, msgs = run_scenario([
        "wait 40",
        f"sysex {lcp_hex(CMD_HELLO, 1, 0x3F, 0x00, 40)}",
        "wait 250",
        # Select T2 so T1 kit is NOT selected
        f"sysex {lcp_hex(CMD_SELECT_TRACK, 2, 1)}",
        "wait 120",
        # T06: Play loud note on T2 -> meters must spike on T2 (> 0) and later decay to 0
        "midi 91 3C 7F",
        "wait 200",
        "midi 81 3C 00",
        f"sysex {lcp_hex(CMD_PANIC, 3)}",
        "wait 2200",  # decay well past -48 dB at 24 dB/s
        # T07: Trigger T1 drum kit pads 0 (note 36=0x24) and 2 (note 38=0x26) while T2 is selected
        "midi 90 24 7F",
        "midi 90 26 7F",
        "wait 80",
        "midi 80 24 00",
        "midi 80 26 00",
        # T10: Unsupported protocol version -> ERR_UNSUP; echoed state msg -> ignored; samples.c PING still works!
        "sysex F0 7D 4C 50 02 01 09 F7",
        "sysex F0 7D 4C 50 01 48 00 00 7F 00 00 F7",
        "sysex F0 7D 4C 43 01 01 01 7F 00 50 F7",
        "sysex F0 7D 46 4C 19 F7",
        "wait 40",
        # BYE shuts off telemetry
        f"sysex {lcp_hex(CMD_BYE, 4)}",
        "wait 40",
    ])
    meters = [m["peaks"] for m in msgs if m.get("msg") == MSG_METERS]
    assert any(p[1] > 20 for p in meters), f"expected T2 meter activity, got {meters[:10]}"
    assert any(all(x == 0 for x in p) for p in meters), f"expected meters to decay cleanly to zero"
    hits = [m for m in msgs if m.get("msg") == MSG_DRUM_HITS]
    assert any(h["trk"] == 0 and (h["mask"] & 0x05) == 0x05 for h in hits), f"expected T1 drum hits (0 and 2): {hits}"
    acks = {m["req"]: m for m in msgs if m.get("msg") == MSG_ACK}
    assert acks[9]["status"] == 2  # wrong protocol version -> LCP_ERR_UNSUP
    assert acks[3]["status"] == 0 and acks[4]["status"] == 0
    # Verify samples.c PING reply F0 7D 46 4C 19 00 F7 still works
    assert any(m.get("raw") == bytes([0xF0, 0x7D, 0x46, 0x4C, 0x19, 0x00, 0xF7]) for m in msgs)
    print("  ok   T06/T07/T10 real audio meters & decay, remote T1 drum hits, error handling & samples SysEx")


def test_ble_cin_path_and_edge_cases():
    # End-to-end BLE CIN 4..7 packet reassembly via engine.c -> ccq -> midicc.c -> controller.c,
    # plus BLE disconnect cleanup, EG_ACID / EG_MIDI descriptors, ENV_HI > 127 clamping, cue cancel,
    # muted-track ghost note silence on meters, and live recording automation!
    def ble(cmd: int, req: int, *args: int) -> str:
        return "blesx " + lcp_hex(cmd, req, *args).replace(" ", "")

    _, msgs = run_scenario([
        "wait 1100",       # let simulated BLE radio become BLE_READY
        "ble connect",
        "wait 40",
        ble(CMD_HELLO, 1, 0x1F, 0x00, 40),
        "wait 250",
        # Switch T4 (trk 3) to EG_MIDI (9), select it, open EDIT -> Row 2 pid 4 is "cc ...", pid 8 -> ERR_RANGE (1), PRESET_STEP -> ERR_UNSUP (2)
        "param 4 0 9",
        ble(CMD_SELECT_TRACK, 4, 3),
        "wait 100",
        ble(CMD_UI_NAV, 2, 6),  # B_EDIT -> P_ENGINE (MIDI CC knobs 1..4 on Row 2!)
        "wait 160",
        ble(CMD_PARAM_SET, 3, 3, 8, 40, 0),    # retired pid 8 >= LCP_NPARAM -> ERR_RANGE (1)
        ble(CMD_PRESET_STEP, 5, 3, s7(1)),
        "wait 40",
        # Select T2 (trk 1, knit synth), jump to ENV (UI_NAV 16): test ENV_HI (> 127) on Attack (pid 4 = TP_A) + clamping
        ble(CMD_SELECT_TRACK, 6, 1),
        "wait 80",
        ble(CMD_UI_NAV, 20, 16),  # B_ENV -> P_ENV
        "wait 160",
        ble(CMD_PARAM_SET, 7, 1, 4, 140 & 0x7F, 140 >> 7),
        "wait 40",
        "expect par2.9 140",
        ble(CMD_PARAM_DELTA, 8, 1, 4, s7(50)),  # clamps at ENV_HI (146)
        "wait 40",
        # Cue scene 1 while playing, then cancel cue by selecting current scene 0
        ble(CMD_SCENE_CREATE, 9, 1, 0),
        "wait 40",
        ble(CMD_SCENE_SELECT, 10, 0, 0),
        "wait 40",
        ble(CMD_TRANSPORT_SET, 11, 1),  # PLAY
        "wait 80",
        ble(CMD_SCENE_SELECT, 12, 1, 0),  # cue S2
        "wait 60",
        ble(CMD_SCENE_SELECT, 13, 0, 0),  # cancel cue back to S1
        "wait 60",
        # Live record knob automation via PARAM_DELTA on mirrored Row 2 knob
        ble(CMD_RECORD_SET, 14, 1),
        "wait 40",
        ble(CMD_PARAM_DELTA, 15, 1, 4, s7(-10)),
        "wait 120",
        ble(CMD_TRANSPORT_SET, 16, 0),  # STOP
        "wait 80",
        # Muted track ghost note check: write loud note on T2 step 1, note-mute T2, play -> T2 meter stays 0
        "step 2 1 1 60 127",
        ble(CMD_MUTE_SET, 17, 0, 1, 0, 1),
        "wait 40",
        ble(CMD_TRANSPORT_SET, 18, 1),
        "wait 300",
        ble(CMD_TRANSPORT_SET, 19, 0),
        "wait 60",
        # BLE disconnect cleans up session cleanly (no errors/crashes)
        "ble disconnect",
        "wait 80",
    ])
    acks = {m["req"]: m for m in msgs if m.get("msg") == MSG_ACK}
    hellos = [m for m in msgs if m.get("msg") == MSG_HELLO_REPLY]
    assert len(hellos) == 1 and hellos[0]["req"] == 1
    assert acks[3]["status"] == 1   # retired pid 8 >= LCP_NPARAM -> ERR_RANGE
    assert acks[5]["status"] == 2   # EG_MIDI PRESET_STEP -> ERR_UNSUP
    assert acks[7]["status"] == 0 and acks[8]["status"] == 0
    # Verify EG_MIDI Row 2 knob 4 descriptor on P_ENGINE is labeled "cc ..."
    midi_d4 = [m for m in msgs if m.get("msg") == MSG_PARAM_DESC and m["trk"] == 3 and m["pid"] == 4]
    assert any(m["name"].startswith("CC ") for m in midi_d4), f"EG_MIDI pid 4 desc: {midi_d4}"
    # Verify Attack (pid 4) reached 140, clamped at ENV_HI (146 > 140), and live-rec delta -10 stepped to 136
    a_vals = [m["val"] for m in msgs if m.get("msg") == MSG_PARAM_STATE and m["trk"] == 1 and m["pid"] == 4]
    assert 140 in a_vals and max(a_vals) > 140 and 136 in a_vals, f"expected ENV_HI > 140 clamp + live-rec delta, got {a_vals}"
    # Verify cue set (active=0, cued=1) then cancelled (active=0, cued=0x7F)
    sstates = [(m["active"], m["cued"]) for m in msgs if m.get("msg") == MSG_SCENE_STATE]
    assert (0, 1) in sstates, f"missing cued S2: {sstates}"
    idx_cue = sstates.index((0, 1))
    assert (0, 0x7F) in sstates[idx_cue + 1 :], f"cue cancel did not clear cued: {sstates[idx_cue:]}"
    # Verify muted T2 never produced fake meter activity (T2 was never played unmuted in this scenario)
    meters = [m["peaks"] for m in msgs if m.get("msg") == MSG_METERS]
    assert all(p[1] == 0 for p in meters), f"muted T2 had non-zero ghost meter: {meters}"
    print("  ok   BLE CIN 4..7 path, disconnect, EG_ACID/EG_MIDI descriptors, ENV_HI clamp, cue cancel, muted-meter silence")


def test_usb_unplug_stall_and_ble_failover():
    """Verify USB unplug cleanup, 600ms deaf-host stall drop, BLE failover without starvation, and deferred HELLO_REPLY."""
    sx = lambda cmd, req, *a: f"sysex {lcp_hex(cmd, req, *a)}"
    ble = lambda cmd, req, *a: "blesx " + lcp_hex(cmd, req, *a).replace(" ", "")

    # 1. USB HELLO -> abrupt usb unplug -> usb plug -> silent (TO_USB was dropped on unplug), then fresh HELLO works
    _, msgs1 = run_scenario([
        "wait 100",
        sx(CMD_HELLO, 1, 0x3F, 0x00, 50),
        "wait 200",
        "usb unplug",
        "wait 60",
        "usb plug",
        "wait 60",
        "tap PLAY",   # would emit TRANSPORT_STATE if TO_USB were still attached
        "wait 100",
        "tap PLAY",
        "wait 60",
        sx(CMD_HELLO, 2, 0x3F, 0x00, 50),
        "wait 200",
    ])
    h1 = [i for i, m in enumerate(msgs1) if m.get("msg") == MSG_HELLO_REPLY and m["req"] == 1]
    h2 = [i for i, m in enumerate(msgs1) if m.get("msg") == MSG_HELLO_REPLY and m["req"] == 2]
    assert h1 and h2 and h1[0] < h2[0], f"missing unplug/replug HELLO_REPLY: {h1} {h2}"
    assert any(m.get("msg") == MSG_HELLO_REPLY and m["fw"] == (0, 48) for m in msgs1)
    # Between end of snapshot 1 and HELLO 2, tap PLAY must NOT have produced any TRANSPORT_STATE (TO_USB dropped!)
    e1 = [i for i, m in enumerate(msgs1) if m.get("msg") == MSG_BOUNDARY and m["kind"] == 1 and m["req"] == 1][0]
    between = [m for m in msgs1[e1 + 1 : h2[0]] if m.get("msg") == MSG_TRANSPORT]
    assert not between, f"TO_USB was not dropped on usb unplug: {between}"

    # 2. USB deaf-host stall (cable stays plugged, host stops reading) -> wait >600ms -> TO_USB auto-dropped ->
    #    BLE HELLO + SELECT_TRACK succeed without starvation while USB remains stalled!
    _, msgs2 = run_scenario([
        "wait 1100",
        sx(CMD_HELLO, 5, 0x3F, 0x00, 50),
        "wait 200",
        "usb stall",
        sx(CMD_TEMPO_SET, 6, 1250 & 0x7F, 1250 >> 7),  # queues 1 small frame into sx_out_q while stalled
        "wait 700",                                    # > 600ms CTL_USB_STALL_MS -> TO_USB auto-dropped
        "ble connect",
        "wait 20",
        ble(CMD_HELLO, 7, 0x01, 0x00, 50),
        "wait 80",
        ble(CMD_SELECT_TRACK, 8, 5),
        "wait 80",
        "ble disconnect",
        "usb read",
        "wait 40",
    ])
    assert any(m.get("msg") == MSG_HELLO_REPLY and m["req"] == 7 for m in msgs2), "BLE HELLO starved after USB stall"
    assert any(m.get("msg") == MSG_TRACK_SEL and m["inst_trk"] == 5 for m in msgs2), "BLE delta starved after USB stall"

    # 3. Fill sx_out_q completely while stalled -> fresh USB HELLO(req=10) defers HELLO_REPLY ->
    #    usb read drains sx_out_q -> HELLO_REPLY(req=10) arrives cleanly BEFORE STATE_BOUNDARY(BEGIN, req=10)
    _, msgs3 = run_scenario([
        "wait 100",
        sx(CMD_HELLO, 9, 0x3F, 0x00, 50),
        "wait 200",
        "usb stall",
        sx(CMD_GET_STATE, 11, 0x7F),
        "wait 100",
        sx(CMD_HELLO, 10, 0x3F, 0x00, 50),
        "wait 40",
        "usb read",
        "wait 300",
    ])
    h10 = [i for i, m in enumerate(msgs3) if m.get("msg") == MSG_HELLO_REPLY and m["req"] == 10]
    b10 = [i for i, m in enumerate(msgs3) if m.get("msg") == MSG_BOUNDARY and m["kind"] == 0 and m["req"] == 10]
    e10 = [i for i, m in enumerate(msgs3) if m.get("msg") == MSG_BOUNDARY and m["kind"] == 1 and m["req"] == 10]
    assert h10 and b10 and e10 and h10[0] < b10[0] < e10[0], (
        f"deferred HELLO_REPLY ordering failed: h10={h10} b10={b10} e10={e10}"
    )
    print("  ok   USB unplug cleanup, 600ms deaf-host stall drop + BLE failover, deferred HELLO_REPLY")


def test_pattern_clone():
    """Verify LCP_CMD_PATTERN_CLONE (0x19): clone steps+locks+length, switch/cue flags, overwrite guard, errors."""
    sx = lambda cmd, req, *a: f"sysex {lcp_hex(cmd, req, *a)}"
    _, msgs = run_scenario([
        "wait 100",
        "step 2 1 1 60 110",
        "step 2 1 5 64 100",
        "lock 2 1 1 cut 42",
        sx(CMD_HELLO, 1, 0x3F, 0x00, 50),
        "wait 200",
        # 1. Clone T2 P1 (idx 0) -> P3 (idx 2) with flags=1 (switch to P3)
        sx(CMD_PATTERN_CLONE, 2, 1, 0, 2, 1),
        "wait 80",
        # 2. Refuses overwrite of non-empty P3 with flags=1 -> ERR_STATE (3)
        sx(CMD_PATTERN_CLONE, 3, 1, 0, 2, 1),
        "wait 40",
        # 3. Clone from empty P5 (idx 4) -> P6 (idx 5) -> ERR_EMPTY (4)
        sx(CMD_PATTERN_CLONE, 4, 1, 4, 5, 1),
        "wait 40",
        # 4. Invalid range: src == dst -> ERR_RANGE (1)
        sx(CMD_PATTERN_CLONE, 5, 1, 0, 0, 1),
        "wait 40",
        # 5. Format error: only 2 args -> ERR_FORMAT (5)
        sx(CMD_PATTERN_CLONE, 6, 1, 0),
        "wait 40",
        # 6. Clone via active track (0x7F) with flags=0 (no switch): select T2, clone P3 -> P4 (idx 3) without switching
        sx(CMD_SELECT_TRACK, 7, 1),
        "wait 40",
        sx(CMD_PATTERN_CLONE, 8, 0x7F, 2, 3, 0),
        "wait 80",
        # 7. Overwrite non-empty P4 with flags=3 (allow overwrite + switch to P4) -> OK
        sx(CMD_PATTERN_CLONE, 9, 1, 0, 3, 3),
        "wait 80",
        # 8. While playing, clone P1 -> P5 (idx 4) with default flags (omitted = 1) -> cues P5
        sx(CMD_TRANSPORT_SET, 10, 1),
        "wait 60",
        sx(CMD_PATTERN_CLONE, 11, 1, 0, 4),
        "wait 80",
        sx(CMD_TRANSPORT_SET, 12, 0),
        "wait 40",
    ])
    acks = {m["req"]: m for m in msgs if m.get("msg") == MSG_ACK}
    assert acks[2]["status"] == 0, f"clone P1->P3 failed: {acks[2]}"
    assert acks[3]["status"] == 3, f"expected ERR_STATE on overwrite: {acks[3]}"
    assert acks[4]["status"] == 4, f"expected ERR_EMPTY on empty src: {acks[4]}"
    assert acks[5]["status"] == 1, f"expected ERR_RANGE on src==dst: {acks[5]}"
    assert acks[6]["status"] == 5, f"expected ERR_FORMAT on short args: {acks[6]}"
    assert acks[8]["status"] == 0, f"clone active trk flags=0 failed: {acks[8]}"
    assert acks[9]["status"] == 0, f"clone overwrite flags=3 failed: {acks[9]}"
    assert acks[11]["status"] == 0, f"clone while playing failed: {acks[11]}"

    pats = [m for m in msgs if m.get("msg") == MSG_PATTERNS]
    # After clone P1->P3 (flags=1), T2 (idx 1) has P1 and P3 used and active pat == 2
    assert any(p["pats"][1] == 2 and (p["used"] >> (1 * 8 + 2)) & 1 for p in pats), f"P3 not active/used: {pats}"
    # After clone P3->P4 (flags=0), P4 is used while active pat stays 2
    assert any(p["pats"][1] == 2 and (p["used"] >> (1 * 8 + 3)) & 1 for p in pats), f"P4 not cloned without switch: {pats}"
    # After overwrite flags=3, active pat == 3
    assert any(p["pats"][1] == 3 for p in pats), f"P4 not switched on flags=3: {pats}"
    # While playing, clone P1->P5 cues P5 (cued[1] == 4) and marks P5 used
    assert any(p["cued"][1] == 4 and (p["used"] >> (1 * 8 + 4)) & 1 for p in pats), f"P5 not cued while playing: {pats}"
    print("  ok   LCP_CMD_PATTERN_CLONE (0x19): steps/locks copy, flags=0/1/3, playing cue, overwrite & error guards")


def test_ui_nav_global_arp():
    # P_FX1 = 19, P_PLAYERS = 24, P_CHORDS = 42, P_WEAVE = 27, P_MIX = 28, P_SENDS = 18, P_ENV = 10, P_LFO = 22
    sx = lambda cmd, req, *a: f"sysex {lcp_hex(cmd, req, *a)}"
    _, msgs = run_scenario([
        "wait 100",
        sx(CMD_HELLO, 1, 0x1F, 0x00, 50),
        "wait 200",
        sx(CMD_SELECT_TRACK, 2, 1),         # synth track T2
        "wait 60",
        sx(CMD_UI_NAV, 3, 5),               # op=5 -> B_ARP (P_PLAYERS=24)
        "wait 80",
        sx(CMD_UI_NAV, 4, 1),               # op=1 -> next Arp view (P_CHORDS=42)
        "wait 80",
        sx(CMD_UI_NAV, 13, 1),              # op=1 -> the next (P_WEAVE=27)
        "wait 80",
        sx(CMD_UI_NAV, 5, 14),              # op=14 -> UI_NAV_GLO_MIX (P_MIX=28)
        "wait 80",
        sx(CMD_UI_NAV, 6, 1),               # op=1 -> next Global view (P_FX1=19)
        "wait 80",
        sx(CMD_UI_NAV, 10, 15),             # op=15 -> UI_NAV_FX_SENDS (P_SENDS=18)
        "wait 80",
        sx(CMD_UI_NAV, 8, 6),               # op=6 -> B_EDIT (P_ENGINE=4)
        "wait 80",
        sx(CMD_UI_NAV, 11, 16),             # op=16 -> UI_NAV_ENV (P_ENV=10)
        "wait 80",
        sx(CMD_UI_NAV, 12, 17),             # op=17 -> UI_NAV_LFO (P_LFO=22)
        "wait 80",
        sx(CMD_UI_NAV, 9, 7),               # op=7 -> B_SEQ (P_STEPS=2)
        "wait 80",
        sx(CMD_UI_NAV, 14, 19),             # op=19 -> B_FX: the page of FX's shown last (P_SENDS=18)
        "wait 60",
        sx(CMD_UI_NAV, 7, 20),              # op=20 -> invalid -> ERR_FORMAT (5)
        "wait 40",
    ])
    acks = {m["req"]: m for m in msgs if m.get("msg") == MSG_ACK}
    for r in (3, 4, 5, 6, 8, 9, 10, 11, 12, 13, 14):
        assert acks[r]["status"] == 0, f"UI_NAV req={r} failed: {acks[r]}"
    assert acks[7]["status"] == 5, f"expected ERR_FORMAT for op=20: {acks[7]}"
    pages = [m["page"] for m in msgs if m.get("msg") == MSG_TRACK_SEL and m.get("page") is not None]
    for p in (24, 42, 27, 28, 19, 18, 4, 10, 22, 2):
        assert p in pages, f"expected wire page {p} in {pages}"
    assert [p for p in pages if p in (24, 42, 27)] == [24, 42, 27] and pages[-1] == 18, pages
    print("  ok   LCP_CMD_UI_NAV (0x18): Global/Mix/FX Sends/Arp/LFO/Edit/Env/Seq/FX nav & op>=20 ERR_FORMAT")


def test_v038_adaptations():
    """Verify upstream 0.38 adaptations: kit FIRST NOTE, kit Amp Env + MIDI LFO + P_EUC wire ID, scene '-' PAT_NONE."""
    sx = lambda cmd, req, *a: f"sysex {lcp_hex(cmd, req, *a)}"
    # 1. Adaptation 1: Kit FIRST NOTE (60 = C4) reflected in HELLO_REPLY and ctl_ext_keys_mask LED mirror
    out1, msgs1 = run_scenario([
        "wait 100",
        "tap EDIT",
        "tap SEL",
        "listgo FIRST_NOTE",
        "turn ALGO 24",
        "wait 60",
        "tap SEQ",                          # kit edit/steps shows black key LEDs
        "wait 40",
        sx(CMD_HELLO, 1, 0x3F, 0x00, 50),
        "wait 200",
        "midi 90 3D 64",                    # note 61 = kit_note0(60) + 1 -> sound 1 -> black key 1 lit!
        "wait 40",
        "leds",
        "midi 80 3D 00",
        "wait 40",
    ])
    h1 = [m for m in msgs1 if m.get("msg") == MSG_HELLO_REPLY]
    assert h1 and h1[0]["kit0"] == 60, f"expected kit0=60 in HELLO_REPLY, got {h1}"
    # black key 0 (selected dsound=0) AND black key 1 (held MIDI note 61 = 60+1) must both be lit ('#')
    assert "black ##" in out1, f"expected black key 1 lit for kit FIRST NOTE 60+1, got:\n{out1}"

    # 2. Adaptation 2: Always-mirrored Arrange (wire 0), Kit Amp Env (wire 10), MIDI LFO (wire 22), P_EUC=wire 38
    _, msgs2 = run_scenario([
        "wait 100",
        sx(CMD_HELLO, 1, 0x1F, 0x00, 50),
        "wait 200",
        # On Arrange (HOME): wire page 0 is mirrored directly (TEMPO, GROOVE, AMOUNT, T1 PAT)
        "tap HOME",
        "wait 60",
        # Jump to ENV (UI_NAV 16 -> wire 10) and tweak Kit Amp Env attack (pid 4)
        sx(CMD_UI_NAV, 10, 16),
        "wait 60",
        sx(CMD_PARAM_DELTA, 2, 0, 4, s7(10)),
        "wait 60",
        # Switch to P_EUC (SEQ -> UI_NAV next -> UI_NAV next = Steps -> Feel -> Euclid): verify wire page ID 38
        "tap SEQ",
        "wait 60",
        sx(CMD_UI_NAV, 6, 1),
        "wait 60",
        sx(CMD_UI_NAV, 7, 1),
        "wait 80",
        # Switch T4 (idx 3) to EG_MIDI (9), jump to LFO (UI_NAV 17 -> wire 22), set shape=1 on mirrored pid 4!
        "param 4 0 9",
        "wait 30",
        sx(CMD_SELECT_TRACK, 3, 3),
        "wait 80",
        sx(CMD_UI_NAV, 11, 17),
        "wait 120",
        sx(CMD_PARAM_SET, 4, 3, 4, 1, 0),   # mirrored P_LFO TP_LTYPE = 1 -> OK
        "wait 60",
    ])
    acks2 = {m["req"]: m for m in msgs2 if m.get("msg") == MSG_ACK}
    assert acks2[2]["status"] == 0, f"kit Row 2 PARAM_DELTA failed: {acks2[2]}"
    assert acks2[4]["status"] == 0, f"MIDI P_LFO PARAM_SET failed: {acks2[4]}"
    pages2 = [m["page"] for m in msgs2 if m.get("msg") == MSG_TRACK_SEL and m.get("page") is not None]
    assert 0 in pages2, f"expected mirrored wire P_ARRANGE(0) on HOME, got {pages2}"
    assert 10 in pages2, f"expected wire P_ENV(10) on UI_NAV_ENV, got {pages2}"
    assert 38 in pages2, f"expected wire P_EUC(38) on Euclid page, got {pages2}"
    assert 22 in pages2, f"expected wire P_LFO(22) on MIDI LFO, got {pages2}"
    midi_lfo_d = [m for m in msgs2 if m.get("msg") == MSG_PARAM_DESC and m["trk"] == 3 and m["pid"] == 4]
    assert any(m["flags"] & 1 for m in midi_lfo_d), f"expected AVAIL mirrored MIDI LFO desc pid=4, got {midi_lfo_d}"

    # 3. Adaptation 3: Scene '-' (PAT_NONE = 0x7F) in PATTERN_STATE, PATTERN_SELECT, DRUM_STEPS, TOGGLE, PLAYHEAD
    _, msgs3 = run_scenario([
        "wait 100",
        sx(CMD_HELLO, 1, 0x3F, 0x00, 50),
        "wait 200",
        # Toggle step 0 on T1 P1 so P1 is non-empty, then select '-' (0x7F) on T1
        sx(CMD_DRUM_STEP_TOGGLE, 2, 0, 0, 0, 0),
        "wait 60",
        sx(CMD_PATTERN_SELECT, 3, 0, 0x7F),
        "wait 80",
        sx(CMD_DRUM_STEPS_GET, 4, 0, 0x7F, 0),
        "wait 40",
        sx(CMD_DRUM_STEP_TOGGLE, 5, 0, 0, 1, 0),   # must fail with ERR_STATE (3) on '-'
        "wait 40",
        sx(CMD_TRANSPORT_SET, 6, 1),               # play while T1 is '-' -> playhead stays stopped (0x7F, 0x7F)
        "wait 120",
        sx(CMD_TRANSPORT_SET, 7, 0),
        "wait 40",
        # Exit '-' back to P1 (0) even though seq.ppat[0] is already 0!
        sx(CMD_PATTERN_SELECT, 8, 0, 0),
        "wait 80",
        sx(CMD_DRUM_STEP_TOGGLE, 9, 0, 0, 1, 0),   # must succeed again!
        "wait 60",
    ])
    acks3 = {m["req"]: m for m in msgs3 if m.get("msg") == MSG_ACK}
    assert acks3[2]["status"] == 0 and acks3[3]["status"] == 0 and acks3[4]["status"] == 0
    assert acks3[5]["status"] == 3, f"expected ERR_STATE(3) toggling step on '-', got {acks3[5]}"
    assert acks3[8]["status"] == 0 and acks3[9]["status"] == 0, f"exit '-' -> P1 failed: {acks3[8]} {acks3[9]}"
    pats3 = [m for m in msgs3 if m.get("msg") == MSG_PATTERNS]
    assert any(p["pats"][0] == 0x7F and p["cued"][0] == 0x7F for p in pats3), f"expected 0x7F in PATTERN_STATE: {pats3}"
    assert pats3[-1]["pats"][0] == 0, f"expected exit '-' back to P1 (0), got {pats3[-1]}"
    dsteps3 = [m for m in msgs3 if m.get("msg") == MSG_DRUM_STEPS]
    assert any(d["len"] == 0 and all(mk == 0 for mk in d["masks"]) for d in dsteps3), f"expected empty len=0 DRUM_STEPS on '-': {dsteps3}"
    phs3 = [m for m in msgs3 if m.get("msg") == MSG_PLAYHEAD]
    assert all(p["step_lo"] == 0x7F and p["step_hi"] == 0x7F for p in phs3), f"expected no running playhead while T1 is '-': {phs3}"
    print("  ok   0.38 adaptations: kit FIRST NOTE, kit Amp Env + MIDI LFO + P_EUC(38), scene '-' (PAT_NONE)")


def test_grid_page():
    """Grid, SEQ's fourth page: its number, the tracks that have none picked from a controller, and SEQ from there."""
    nav = lambda req, op: [sx(CMD_UI_NAV, req, op), "wait 80"]
    pick = lambda req, trk: [sx(CMD_SELECT_TRACK, req, trk), "wait 80"]
    def pages(*more):
        out, msgs = run_scenario([
            "wait 100", sx(CMD_HELLO, 1, 0x1F, 0x00, 50), "wait 200",
            sx(CMD_TRACK_STEPS_GET, 2, 0x7F, 0x7F), "wait 60",       # (the app's pads show a track's steps)
            "tap SEQ", "wait 60", *nav(3, 1), *nav(4, 1), *nav(5, 1), "expect page Grid", *more])
        assert "FAIL" not in out, out
        seen = [(m["ui_trk"], m["page"]) for m in msgs if m.get("msg") == MSG_TRACK_SEL and m.get("page") is not None]
        return [p for i, p in enumerate(seen) if i == 0 or p != seen[i - 1]]

    turned = pages(*nav(6, 1))
    assert [p for _, p in turned][-5:] == [2, 3, 38, 43, 2], turned      # Steps, Feel, Euclid, Grid, and round
    for req, trk in ((6, 8), (6, 12)):                                   # the conductor, the weave: Steps, and none of Grid
        aux = pages(*pick(req, trk), "expect page Steps")
        assert aux[-1] == (trk, 2) and (trk, 43) not in aux, aux
    there = pages(*pick(6, 1), "expect page Grid", *nav(7, 6), *nav(8, 7), "expect page Grid", *nav(9, 7),
                  "expect page Steps", "key 1 down", "wait 200", "expect heldnotes 2", "key 1 up", "wait 60")
    assert there[-4:] == [(1, 43), (1, 4), (1, 43), (1, 2)], there       # T2; Engine; SEQ: Grid again, then Steps, no free play
    print("  ok   Grid (wire page 43): turned to, kept on T2, Steps for the conductor and the weave, SEQ back to Steps")


def test_sequencer_step_pad_and_rec_hold():
    """Verify track sequencer pads (tap toggle, hold+tap length, hold knobs + Shift->Nudge, pagination),
    no forced Edit jump on MIDI keys, and remote REC-hold Record Settings mirroring."""
    sx = lambda cmd, req, *a: f"sysex {lcp_hex(cmd, req, *a)}"
    _, msgs = run_scenario([
        "wait 100",
        sx(CMD_HELLO, 1, 0x3F, 0x00, 50),
        "wait 200",
        sx(CMD_SELECT_TRACK, 2, 1),             # T2 (synth, ch 2)
        "wait 60",
        sx(CMD_UI_NAV, 3, 7),                   # UI_NAV_SEQ -> P_STEPS (wire 2)
        "wait 60",
        sx(CMD_UI_NAV, 4, 7),                   # repeated UI_NAV_SEQ must stay on P_STEPS (no freeplay toggle)
        "wait 60",
        # Playing external MIDI note E4 (64) on ch 2 while on P_STEPS must NOT jump to P_ENGINE and updates ui.rem
        "midi 91 40 64",
        "wait 40",
        "midi 81 40 00",
        "wait 40",
        sx(CMD_TRACK_STEPS_GET, 5, 1, 0),       # watch T2 page 0
        "wait 60",
        # Short tap step 0 -> adds E4 onto step 0
        sx(CMD_STEP_PAD, 6, 1, 0, 0, 1),
        "wait 40",
        sx(CMD_STEP_PAD, 7, 1, 0, 0, 0),
        "wait 60",
        # Hold step 0 + tap step 3 -> sets length to 4 steps (tail_mask bits 1..3 = 0x0E), does NOT delete step 0
        sx(CMD_STEP_PAD, 8, 1, 0, 0, 1),
        "wait 80",
        sx(CMD_STEP_PAD, 9, 1, 0, 3, 1),
        "wait 40",
        sx(CMD_STEP_PAD, 10, 1, 0, 3, 0),
        "wait 40",
        sx(CMD_STEP_PAD, 11, 1, 0, 0, 0),
        "wait 60",
        # Hold step 0 -> mirrors Step Edit (wire page 40, VELOCITY/LENGTH/CHANCE); Shift tap -> NUDGE; release keeps step
        sx(CMD_STEP_PAD, 12, 1, 0, 0, 1),
        "wait 100",
        sx(CMD_PARAM_DELTA, 13, 1, 5, s7(4)),   # turn K6 (LENGTH) while holding step 0 -> held_used=1
        "wait 80",
        sx(CMD_UI_NAV, 14, 1),                  # view_next while holding step 0 -> flips to NUDGE page!
        "wait 100",
        sx(CMD_STEP_PAD, 15, 1, 0, 0, 0),
        "wait 60",
        # Short tap step 0 again -> deletes step 0 (step_mask & tail_mask return to 0)
        sx(CMD_STEP_PAD, 16, 1, 0, 0, 1),
        "wait 40",
        sx(CMD_STEP_PAD, 17, 1, 0, 0, 0),
        "wait 60",
        # Grow pattern length to 32 via K6 on P_STEPS, then paginate to page 1 (steps 17..32)
        sx(CMD_PARAM_DELTA, 18, 1, 5, s7(16)),
        "wait 80",
        sx(CMD_TRACK_STEPS_GET, 19, 1, 1),
        "wait 60",
        # Unwatch track steps
        sx(CMD_TRACK_STEPS_GET, 20, 0x7F, 0x7E),
        "wait 40",
        # Remote REC-hold ON (op=8) -> wire page 39, K5..K8 = CLICK/COUNT/QUANT/MODE; tweak CLICK +1; REC-hold OFF (op=9)
        sx(CMD_UI_NAV, 21, 8),
        "wait 100",
        sx(CMD_PARAM_DELTA, 22, 1, 4, s7(1)),   # K5 = CLICK +1
        "wait 80",
        sx(CMD_UI_NAV, 23, 9),
        "wait 100",
    ])
    acks = {m["req"]: m for m in msgs if m.get("msg") == MSG_ACK}
    for r in range(2, 24):
        assert acks[r]["status"] == 0, f"req={r} failed: {acks[r]}"
    tsteps = [m for m in msgs if m.get("msg") == MSG_TRACK_STEPS]
    # Verify step 0 added, then stretched to length 4 (tails 0x0E), then deleted (0), then page 1 len=32
    assert any(ts["steps"] == 0x01 and ts["tails"] == 0 for ts in tsteps), f"missing step 0 onset: {tsteps}"
    assert any(ts["steps"] == 0x01 and ts["tails"] == 0x0E for ts in tsteps), f"missing 4-step tail 0x0E: {tsteps}"
    assert any(ts["held"] == 0x01 for ts in tsteps), f"missing held_mask bit 0: {tsteps}"
    assert any(ts["pg"] == 1 and ts["len"] == 32 for ts in tsteps), f"missing page 1 len=32: {tsteps}"
    # Verify wire pages: never jumped to P_ENGINE(4) on MIDI note; saw Step Edit(40) and Record Settings(39)
    pages = [m["page"] for m in msgs if m.get("msg") == MSG_TRACK_SEL and m.get("page") is not None]
    assert 4 not in pages, f"MIDI note on P_STEPS unexpectedly jumped to P_ENGINE(4): {pages}"
    assert 40 in pages, f"expected wire page 40 (Step Edit) when holding step: {pages}"
    assert 39 in pages, f"expected wire page 39 (Record Settings) when REC held: {pages}"
    # Verify held-step knobs (VELOCITY, LENGTH, NUDGE) and REC-hold knobs (CLICK, COUNT, MODE)
    pnames = {m["name"] for m in msgs if m.get("msg") == MSG_PARAM_DESC}
    for expected in ("Velocity", "Length", "Nudge", "Click", "Count", "Mode"):
        assert expected in pnames, f"missing mirrored knob {expected!r} in {sorted(pnames)}"
    print("  ok   Track Seq (0x1A/0x1B/0x52): toggle, hold+tap length, step knobs/Nudge, pagination & REC-hold settings")


def test_aux_tracks_and_brain_keys():
    """Verify aux track selection (COND/THROW/WEAVE/MOD), Row 2 mirroring, LCP_CMD_BRAIN_KEY (0x1C),
    hear-track auditioning, and COND 16-step chord sequencing."""
    sx = lambda cmd, req, *a: f"sysex {lcp_hex(cmd, req, *a)}"
    _, msgs = run_scenario([
        "wait 100",
        sx(CMD_HELLO, 1, 0x3F, 0x00, 50),
        "wait 200",
        # From Arrange, select COND (8) -> jumps to P_ENGINE (4) and mirrors key/scale/hear/snap
        sx(CMD_SELECT_TRACK, 2, 8),
        "wait 120",
        # Turn K7 (pid=6, hear) +2 -> sets hear = T2 (brain_link = 2)
        sx(CMD_PARAM_DELTA, 3, 0x7F, 6, s7(2)),
        "wait 80",
        # Play C4+E4 chord via CMD_BRAIN_KEY (0x1C) -> updates chord, auditions on T2, populates ui.rem
        sx(CMD_BRAIN_KEY, 4, 60, 1),
        sx(CMD_BRAIN_KEY, 5, 64, 1),
        "wait 120",
        sx(CMD_BRAIN_KEY, 6, 60, 0),
        sx(CMD_BRAIN_KEY, 7, 64, 0),
        "wait 60",
        # Open COND steps & tap step 0 -> writes remembered chord onto COND step 0
        sx(CMD_UI_NAV, 8, 7),
        "wait 60",
        sx(CMD_TRACK_STEPS_GET, 9, 8, 0),
        "wait 60",
        sx(CMD_STEP_PAD, 10, 8, 0, 0, 1),
        "wait 40",
        sx(CMD_STEP_PAD, 11, 8, 0, 0, 0),
        "wait 80",
        sx(CMD_TRACK_STEPS_GET, 12, 0x7F, 0x7E),
        "wait 40",
        # Select THROW (9), WEAVE (12), MOD (13) from app
        sx(CMD_SELECT_TRACK, 13, 9),
        "wait 100",
        sx(CMD_SELECT_TRACK, 14, 12),
        "wait 100",
        sx(CMD_SELECT_TRACK, 15, 13),
        "wait 100",
        # Range validation on CMD_BRAIN_KEY
        sx(CMD_BRAIN_KEY, 16, 0, 1),
        sx(CMD_BRAIN_KEY, 17, 60, 2),
        "wait 60",
    ])
    acks = {m["req"]: m for m in msgs if m.get("msg") == MSG_ACK}
    for r in range(2, 16):
        assert acks[r]["status"] == 0, f"req={r} failed: {acks[r]}"
    assert acks[16]["status"] == 1 and acks[17]["status"] == 1, f"expected ERR_RANGE: {acks[16]}, {acks[17]}"
    sels = [(m["ui_trk"], m["page"]) for m in msgs if m.get("msg") == MSG_TRACK_SEL]
    assert (8, 4) in sels, f"COND should land on P_ENGINE(4): {sels}"
    assert (9, 21) in sels, f"THROW should land on P_THROWS(21): {sels}"
    assert (13, 37) in sels, f"MOD should land on P_MOD(37): {sels}"
    assert any(u == 12 for u, _ in sels), f"missing WEAVE in {sels}"
    pnames = {m["name"] for m in msgs if m.get("msg") == MSG_PARAM_DESC}
    for expected in ("Key", "Scale", "Hear", "Snap"):
        assert expected in pnames, f"missing COND mirrored knob {expected!r} in {sorted(pnames)}"
    # Verify COND step 0 was written via TRACK_STEPS (trk=8, steps=0x01)
    cond_steps = [m for m in msgs if m.get("msg") == MSG_TRACK_STEPS and m["trk"] == 8]
    assert any(ts["steps"] & 1 for ts in cond_steps), f"expected COND step 0 set: {cond_steps}"
    # Verify hear=T2 produced real audio meter signal on T2 (index 1) while playing BRAIN_KEY
    t2_peaks = [m["peaks"][1] for m in msgs if m.get("msg") == MSG_METERS]
    assert any(pk > 0 for pk in t2_peaks), f"expected audio on hear=T2 during BRAIN_KEY: {t2_peaks}"
    print("  ok   Aux tracks (COND/THROW/WEAVE/MOD) & BRAIN_KEY (0x1C): mirroring, hear audio & COND steps")


def test_step_move_engine_step_and_seq_snap_leds():
    """Verify Sequencer snapped sibling key LEDs while holding external MIDI keys on P_STEPS,
    step move left/right (UI_NAV 10/11) + cross-page pagination + smv.keys stuck-pad release fix
    (both via UI_NAV and hardware OCT+), and engine step (UI_NAV 12/13)."""
    import re
    sx = lambda cmd, req, *a: f"sysex {lcp_hex(cmd, req, *a)}"
    out, msgs = run_scenario([
        "wait 100",
        sx(CMD_HELLO, 1, 0x3F, 0x00, 50),
        "wait 200",
        sx(CMD_SELECT_TRACK, 2, 1),             # T2 (synth, ch 2, knit)
        "wait 60",
        sx(CMD_UI_NAV, 3, 7),                   # ensure P_STEPS
        "wait 60",
        # 1. Conductor snap sibling LEDs while on P_STEPS!
        "param 2 brain 1",                      # T2 follows Conductor diatonically
        "param 9 x1 1",                         # COND snap = on (C major)
        "midi 91 3D 64",                        # C#4 (61) -> snaps to C4 (60) -> BOTH C4 & C#4 must light!
        "wait 100",
        "leds",
        "midi 81 3D 00",
        "wait 80",
        "leds",
        # 2. Step move with no step held -> ERR_STATE (3)
        sx(CMD_UI_NAV, 4, 10),
        "wait 40",
        # 3. Grow T2 pattern to 32 steps, write step 15 (last step of Page 0)
        sx(CMD_PARAM_DELTA, 5, 1, 5, s7(16)),   # PAT LEN 16 -> 32
        "wait 80",
        sx(CMD_TRACK_STEPS_GET, 6, 1, 0),
        "wait 60",
        sx(CMD_STEP_PAD, 7, 1, 0, 15, 1),
        "wait 40",
        sx(CMD_STEP_PAD, 8, 1, 0, 15, 0),       # tap step 15 -> adds note
        "wait 60",
        # Hold step 15 on page 0 -> move right (op=11) crosses into page 1 (step 16 = bit 0)!
        sx(CMD_STEP_PAD, 9, 1, 0, 15, 1),
        "wait 80",
        sx(CMD_UI_NAV, 10, 11),                 # move right -> page 1, step 0
        "wait 80",
        sx(CMD_UI_NAV, 11, 10),                 # move left -> back to page 0, step 15
        "wait 80",
        sx(CMD_UI_NAV, 12, 11),                 # move right -> page 1, step 0 again
        "wait 80",
        # Release ORIGINAL pad 15 (page 0) -> MUST clear held=0 AND stay on page 1!
        sx(CMD_STEP_PAD, 13, 1, 0, 15, 0),
        "wait 80",
        # Also test hardware OCT+ while holding step 0 on page 1 -> release pad 0 must NOT stick!
        sx(CMD_STEP_PAD, 14, 1, 1, 0, 1),
        "wait 80",
        "tap OCT+",
        "wait 80",
        sx(CMD_STEP_PAD, 15, 1, 1, 0, 0),
        "wait 80",
        sx(CMD_TRACK_STEPS_GET, 16, 0x7F, 0x7E),
        "wait 40",
        # 4. Engine step via UI_NAV 12 (next -> rayon=1) and 13 (prev -> knit=0); aux returns ERR_UNSUP (2)
        sx(CMD_UI_NAV, 17, 12),
        "wait 100",
        sx(CMD_UI_NAV, 18, 13),
        "wait 100",
        sx(CMD_SELECT_TRACK, 19, 8),            # COND
        "wait 60",
        sx(CMD_UI_NAV, 20, 12),                 # engine step on COND -> ERR_UNSUP (2)
        "wait 40",
    ])
    acks = {m["req"]: m for m in msgs if m.get("msg") == MSG_ACK}
    assert acks[4]["status"] == 3, f"expected ERR_STATE for step_move without hold: {acks[4]}"
    for r in (2, 3, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 19):
        assert acks[r]["status"] == 0, f"req={r} failed: {acks[r]}"
    assert acks[20]["status"] == 2, f"expected ERR_UNSUP for engine step on COND: {acks[20]}"

    # Verify conductor-snap key LEDs on P_STEPS (holding C#4 dims black[3] and lights snapped C4 white[4] full, clears on release)
    led_lines = [ln for ln in out.splitlines() if "leds:" in ln and "white " in ln]
    assert len(led_lines) >= 2, f"expected 2 leds outputs, got: {led_lines}"
    m_down = re.search(r"white\s+(\S+)\s+black\s+(\S+)", led_lines[0])
    m_up = re.search(r"white\s+(\S+)\s+black\s+(\S+)", led_lines[1])
    assert m_down and m_up, f"unexpected leds format: {led_lines}"
    w_down = [(i, ch) for i, ch in enumerate(m_down.group(1)) if ch not in (".", "d")]
    b_down = [(i, ch) for i, ch in enumerate(m_down.group(2)) if ch not in (".", "d")]
    assert w_down == [(4, "#")] and b_down == [(3, "+")], f"expected snapped C4(#) white[4] + pressed C#4(+) black[3] on P_STEPS, got {led_lines[0]}"
    assert all(ch == "." for ch in m_up.group(2)), f"expected black LEDs cleared after release on P_STEPS, got {led_lines[1]}"

    # Verify cross-page step move + clean release (no stuck held pad!) + hardware OCT+ release
    tsteps = [m for m in msgs if m.get("msg") == MSG_TRACK_STEPS and m["trk"] == 1]
    assert any(ts["pg"] == 1 and ts["steps"] == 0x01 and ts["held"] == 0x01 for ts in tsteps), f"missing moved page 1 held: {tsteps}"
    assert any(ts["pg"] == 1 and ts["steps"] == 0x01 and ts["held"] == 0x00 for ts in tsteps), f"missing clean release on page 1: {tsteps}"
    assert any(ts["pg"] == 1 and ts["steps"] == 0x02 and ts["held"] == 0x00 for ts in tsteps), f"missing OCT+ move to bit 1 + clean release: {tsteps}"

    # Verify engine stepped knit(0) -> rayon(1) -> knit(0)
    t2_engs = [m["eng"] for m in msgs if m.get("msg") == MSG_TRACK_INFO and m["trk"] == 1]
    assert 1 in t2_engs and t2_engs[-1] == 0, f"expected knit->rayon->knit engine step: {t2_engs}"
    print("  ok   P_STEPS held key LED, step move (UI_NAV 10/11 + OCT+ stuck-pad fix + auto-page), engine step (12/13)")


def test_drum_sound_preset_step():
    # Single-drum sound kit preset stepping via optional 3rd byte `snd` (0..10) on CMD_PRESET_STEP (0x04).
    # Verify Loom -> Denim -> Linen -> Denim -> Loom on kick (snd=0) leaves snare (snd=1) untouched,
    # works even when another track (T2) is selected, and rejects non-drum tracks & bad sound indices.
    def sx(cmd: int, req: int, *args: int) -> str:
        return "sysex " + lcp_hex(cmd, req, *args)

    _, msgs = run_scenario([
        sx(CMD_HELLO, 1, 0x3F, 0x00, 40),
        "wait 180",
        "tap EDIT",
        "wait 60",
        # Step T1 kick (snd=0) +1 -> Denim (kit 1); snare (snd=1) stays Loom default (DP_K1=79)
        sx(CMD_PRESET_STEP, 2, 0, s7(1), 0),
        "wait 80",
        # Step T1 kick +1 -> Linen (kit 2)
        sx(CMD_PRESET_STEP, 3, 0, s7(1), 0),
        "wait 80",
        # Step T1 kick -2 -> back to Loom (kit 0)
        sx(CMD_PRESET_STEP, 4, 0, s7(-1), 0),
        "wait 60",
        sx(CMD_PRESET_STEP, 5, 0, s7(-1), 0),
        "wait 80",
        # Select T2 (synth) and step T1 snare (snd=1) +1 remotely -> succeeds without switching away from T2
        sx(CMD_SELECT_TRACK, 6, 1),
        "wait 80",
        sx(CMD_PRESET_STEP, 7, 0, s7(1), 1),
        "wait 60",
        # Error cases: synth track T2 with snd -> ERR_UNSUP (2); snd=11 -> ERR_RANGE (1)
        sx(CMD_PRESET_STEP, 8, 1, s7(1), 0),
        sx(CMD_PRESET_STEP, 9, 0, s7(1), 11),
        "wait 40",
    ])
    acks = {m["req"]: m for m in msgs if m.get("msg") == MSG_ACK}
    for r in (2, 3, 4, 5, 6, 7):
        assert acks[r]["status"] == 0, f"req={r} failed: {acks[r]}"
    assert acks[8]["status"] == 2, f"expected ERR_UNSUP on synth track: {acks[8]}"
    assert acks[9]["status"] == 1, f"expected ERR_RANGE for snd=11: {acks[9]}"
    # Verify T1 kick K2 on P_ENGINE stepped Loom(42) -> Denim(64) -> Linen(73) -> Denim(64) -> Loom(42)
    t1_p5 = [m["val"] for m in msgs if m.get("msg") in (MSG_PARAM_DESC, MSG_PARAM_STATE) and m["trk"] == 0 and m["pid"] == 5]
    assert len(t1_p5) >= 6 and t1_p5[-5:] == [42, 64, 73, 64, 42], f"unexpected kick K2 sequence across kits: {t1_p5}"
    # Verify T1 marked edited (LCP_PK_EDITED = 0x08) after single-drum swap
    t1_info = [m for m in msgs if m.get("msg") == MSG_TRACK_INFO and m["trk"] == 0]
    assert any(m["pkind"] & 0x08 for m in t1_info), f"expected T1 edited flag after single-drum swap: {t1_info}"
    print("  ok   Single-drum kit preset stepping (CMD_PRESET_STEP optional snd byte + error checks)")


def test_param_list_flag():
    # Verify LCP_PF_LIST (0x20) & LCP_PF_GLOBAL (0x40) on mirrored Row 2 pages:
    # Steps (PATTERN/SCALE/PLAY DIR list vs PAT LEN amount), Arrange (TEMPO/GROOVE PF_GLOBAL),
    # ENV (attack..release amounts), LFO (shape & unified target lists vs speed amount), and P_NOFX=41.
    def sx(cmd: int, req: int, *args: int) -> str:
        return "sysex " + lcp_hex(cmd, req, *args)

    _, msgs = run_scenario([
        sx(CMD_HELLO, 1, 0x1F, 0x00, 40),
        "wait 180",
        # Select T2 (synth knit), on Steps page: K1=PATTERN(list), K2=PAT LEN(amount), K3=SCALE(list), K4=PLAY DIR(list)
        sx(CMD_SELECT_TRACK, 2, 1),
        "wait 180",
        # Jump to HOME -> Arrange: TEMPO (PF_GLOBAL) & GROOVE (PF_GLOBAL|PF_LIST) mirrored directly!
        sx(CMD_UI_NAV, 3, 3),
        "wait 120",
        # Jump to ENV (UI_NAV 16): attack/decay/sustain/release are amounts
        sx(CMD_UI_NAV, 4, 16),
        "wait 120",
        # Jump to LFO (UI_NAV 17): turn shape on (pid 4 +1) and step unified target (pid 7 +2)
        sx(CMD_UI_NAV, 5, 17),
        "wait 120",
        sx(CMD_PARAM_DELTA, 6, 1, 4, s7(1)),
        "wait 180",
        sx(CMD_PARAM_DELTA, 7, 1, 7, s7(2)),
        "wait 120",
        # COND -> FX opens P_NOFX (wire page 41, not 38 = P_EUC)
        sx(CMD_SELECT_TRACK, 8, 8),
        "wait 80",
        "tap FX",
        "wait 100",
    ])
    PF_LIST = 0x20
    PF_GLOBAL = 0x40
    t2_descs = [m for m in msgs if m.get("msg") == MSG_PARAM_DESC and m["trk"] == 1]
    by_name = {m["name"]: m["flags"] for m in t2_descs}
    for nm in ("Pattern", "Scale", "Direction", "Groove"):
        assert nm in by_name and (by_name[nm] & PF_LIST), f"expected PF_LIST on {nm}: {by_name}"
    for nm in ("Tempo", "Groove"):
        assert nm in by_name and (by_name[nm] & PF_GLOBAL), f"expected PF_GLOBAL on {nm}: {by_name}"
    for nm in ("Pat Len", "Attack", "Decay", "Sustain", "Release", "Tempo"):
        assert nm in by_name and not (by_name[nm] & PF_LIST), f"unexpected PF_LIST on amount {nm}: {by_name}"
    # Mirrored LFO: pid=4 (type) & pid=7 (target) are lists; pid=5 (rate) is an amount
    p4_lfo = [m for m in t2_descs if m["pid"] == 4 and m["name"] == "Type"][-1]
    p5_lfo = [m for m in t2_descs if m["pid"] == 5 and m["name"] == "Rate"][-1]
    p7_lfo = [m for m in t2_descs if m["pid"] == 7 and m["name"] == "Target"][-1]
    assert (p4_lfo["flags"] & PF_LIST) and (p7_lfo["flags"] & PF_LIST) and p7_lfo["hi"] >= 10 and not (p5_lfo["flags"] & PF_LIST)
    cond_pages = [m["page"] for m in msgs if m.get("msg") == MSG_TRACK_SEL and m["ui_trk"] == 8]
    assert 41 in cond_pages and 38 not in cond_pages, f"expected P_NOFX(41) not P_EUC(38): {cond_pages}"
    print("  ok   Parameter PF_LIST (0x20), PF_GLOBAL (0x40), mirrored LFO target, and P_NOFX(41)")


def test_top_encoders_and_aux_patterns_seq():
    """Verify Row 1 Top 4 encoders (master/select/presets/algo), AUX_PATTERN_STATE (0x53),
    WEAVE & MOD pattern select/clone/clear + 16-step sequencer pads, and aux note mutes."""
    sx = lambda cmd, req, *a: f"sysex {lcp_hex(cmd, req, *a)}"
    _, msgs = run_scenario([
        "wait 100",
        sx(CMD_HELLO, 1, 0x1F, 0x00, 50),
        "wait 200",
        # 1. PID 0 (master): set to 90, delta +5 -> 95
        sx(CMD_PARAM_SET, 2, 0x7F, 0, 90, 0),
        "wait 40",
        sx(CMD_PARAM_DELTA, 3, 0x7F, 0, s7(5)),
        "wait 40",
        # 2. PID 1 (select): turn +1 on P_STEPS -> P_BAR (Feel, wire 3)
        sx(CMD_PARAM_DELTA, 4, 0x7F, 1, s7(1)),
        "wait 60",
        # 3. PID 3 (algo): select T8 (7), then turn +1 -> COND (8), +1 -> THROW (9), +1 -> WEAVE (12), +1 -> MOD (13), +1 -> T1 (0)!
        sx(CMD_SELECT_TRACK, 5, 7),
        "wait 40",
        sx(CMD_PARAM_DELTA, 6, 0x7F, 3, s7(1)),   # T8 -> COND (8)
        "wait 40",
        sx(CMD_PARAM_DELTA, 7, 0x7F, 3, s7(1)),   # COND -> THROW (9)
        "wait 40",
        sx(CMD_PARAM_DELTA, 8, 0x7F, 3, s7(1)),   # THROW -> WEAVE (12)
        "wait 40",
        sx(CMD_PARAM_DELTA, 9, 0x7F, 3, s7(1)),   # WEAVE -> MOD (13)
        "wait 40",
        sx(CMD_PARAM_DELTA, 10, 0x7F, 3, s7(1)),  # MOD -> wraps to T1 (0)
        "wait 60",
        # 4. WEAVE (12) steps & patterns: tap step 0 -> adds step (default len 4), hold step 0 + tap step 5 -> len 6, clone P1 -> P2, clear P2
        sx(CMD_SELECT_TRACK, 11, 12),
        "wait 40",
        sx(CMD_UI_NAV, 12, 7),                    # UI_NAV_SEQ -> P_STEPS
        "wait 40",
        sx(CMD_TRACK_STEPS_GET, 13, 12, 0),
        "wait 40",
        sx(CMD_STEP_PAD, 14, 12, 0, 0, 1),
        "wait 30",
        sx(CMD_STEP_PAD, 15, 12, 0, 0, 0),        # tap step 0 -> adds weave step len=4 (tails 0x0E)
        "wait 60",
        sx(CMD_STEP_PAD, 16, 12, 0, 0, 1),        # hold step 0
        "wait 40",
        sx(CMD_STEP_PAD, 17, 12, 0, 5, 1),        # tap step 5 -> sets len=6 (tails 0x3E)
        "wait 30",
        sx(CMD_STEP_PAD, 18, 12, 0, 5, 0),
        "wait 30",
        sx(CMD_STEP_PAD, 19, 12, 0, 0, 0),
        "wait 60",
        sx(CMD_PATTERN_CLONE, 20, 12, 0, 1, 1),   # clone WEAVE P1 -> P2 & select P2
        "wait 60",
        sx(CMD_PATTERN_CLEAR, 21, 12, 1),         # clear WEAVE P2
        "wait 60",
        # 5. MOD (13): select P1 (idx 0) via PATTERN_SELECT, open SEQ (UI_NAV 7 -> P_MOD=37), TRACK_STEPS_GET(13, 0)
        sx(CMD_SELECT_TRACK, 22, 13),
        "wait 40",
        sx(CMD_PATTERN_SELECT, 23, 13, 0),
        "wait 60",
        sx(CMD_UI_NAV, 24, 7),
        "wait 40",
        sx(CMD_TRACK_STEPS_GET, 25, 13, 0),
        "wait 60",
        # 6. Aux note mutes: mute COND (8) & MOD (13 -> MOD_BIT=10)
        sx(CMD_MUTE_SET, 26, 0, 8, 0, 1),
        "wait 40",
        sx(CMD_MUTE_SET, 27, 0, 13, 0, 1),
        "wait 60",
    ])
    acks = {m["req"]: m for m in msgs if m.get("msg") == MSG_ACK}
    for r in range(2, 28):
        assert acks[r]["status"] == 0, f"req={r} failed: {acks[r]}"
    # Master level updated to 90 -> 95
    mvals = [m["val"] for m in msgs if m.get("msg") == MSG_PARAM_STATE and m["pid"] == 0]
    assert 90 in mvals and 95 in mvals, f"master vals: {mvals}"
    # Select encoder flipped P_STEPS(2) -> P_BAR(3)
    pages = [m["page"] for m in msgs if m.get("msg") == MSG_TRACK_SEL]
    assert 3 in pages, f"select encoder did not flip to Feel(3): {pages}"
    # Algo encoder traversed T8(7) -> COND(8) -> THROW(9) -> WEAVE(12) -> MOD(13) -> T1(0)
    uis = [m["ui_trk"] for m in msgs if m.get("msg") == MSG_TRACK_SEL]
    for u in (7, 8, 9, 12, 13, 0):
        assert u in uis, f"missing ui_trk {u} in algo ring: {uis}"
    # WEAVE steps added (len 4 -> tails 0x0E) then stretched (len 6 -> tails 0x3E)
    wsteps = [m for m in msgs if m.get("msg") == MSG_TRACK_STEPS and m["trk"] == 12]
    assert any(ts["steps"] == 0x01 and ts["tails"] == 0x0E for ts in wsteps), f"missing WEAVE step len 4: {wsteps}"
    assert any(ts["steps"] == 0x01 and ts["tails"] == 0x3E for ts in wsteps), f"missing WEAVE step len 6: {wsteps}"
    # AUX_PATTERN_STATE reported WEAVE P1->P2 clone (used bit 16 & 17, active=1) and MOD P1 active (pats[3]=0)
    apats = [m for m in msgs if m.get("msg") == MSG_AUX_PATTERNS]
    assert any(a["pats"][2] == 1 and ((a["used"] >> 17) & 1) for a in apats), f"missing WEAVE clone in {apats}"
    assert any(a["pats"][3] == 0 for a in apats), f"missing MOD P1 active in {apats}"
    # MOD TRACK_STEPS returned len=16
    msteps = [m for m in msgs if m.get("msg") == MSG_TRACK_STEPS and m["trk"] == 13]
    assert any(ts["len"] == 16 for ts in msteps), f"missing MOD TRACK_STEPS len=16: {msteps}"
    # MUTE_STATE includes COND (bit 8 = 0x100) and MOD (bit 10 = 0x400)
    mutes = [m["note"] for m in msgs if m.get("msg") == MSG_MUTES]
    assert any((n & 0x500) == 0x500 for n in mutes), f"missing COND/MOD mute bits in {mutes}"
    print("  ok   Top 4 encoders (master/select/presets/algo), AUX_PATTERN_STATE(0x53), WEAVE/MOD patterns+steps & aux mutes")


def sx(cmd, req, *a):
    return f"sysex {lcp_hex(cmd, req, *a)}"


def len14(n):
    return n & 0x7F, n >> 7


def acks_of(msgs):
    return {m["req"]: m["status"] for m in msgs if m.get("msg") == MSG_ACK}


def steps_reply(msgs, req):
    """The TRACK_STEPS sent right after the ACK of TRACK_STEPS_GET req."""
    i = next(i for i, m in enumerate(msgs) if m.get("msg") == MSG_ACK and m["req"] == req)
    return next(m for m in msgs[i + 1:] if m.get("msg") == MSG_TRACK_STEPS)


def test_clip_paste_patterns_and_undo():
    K = lambda req, *a: sx(CMD_CLIP_PASTE, req, 0, *a)     # src_trk, src_pat, src_idx, dst_trk, dst_pat, dst_idx, flags
    G = lambda req, trk, pg: sx(CMD_TRACK_STEPS_GET, req, trk, pg)
    _, msgs = run_scenario([
        "wait 100", "step 2 1 1 60 110", "step 2 1 5 64 100", "step 3 1 2 62 90", "lock 2 1 1 cut 42",
        sx(CMD_HELLO, 1, 0x3F, 1, 50), "wait 200",
        K(2, 1, 0, 0, 3, 2, 0, 1), "wait 80",              # T2 P1 -> T4 P3 (empty), and go there
        G(3, 3, 0), "wait 40",
        K(4, 1, 0, 0, 2, 0, 0, 1), "wait 40",              # onto T3 P1 (in use) without the overwrite bit
        K(5, 1, 0, 0, 2, 0, 0, 3), "wait 80",              # ... with it
        G(6, 2, 0), "wait 40",
        sx(CMD_UI_NAV, 7, 18), "wait 80",                  # undo: T3's own steps are back
        G(8, 2, 0), "wait 40",
        sx(CMD_UI_NAV, 9, 18), "wait 40",                  # one stage: nothing left
        K(10, 1, 0, 0, 0, 3, 0, 1), "wait 40",             # a synth's onto the kit
        K(11, 1, 5, 0, 3, 5, 0, 1), "wait 40",             # an empty source
        K(12, 1, 0, 0, 1, 0, 0, 3), "wait 40",             # onto itself
        sx(CMD_PATTERN_CLONE, 13, 1, 0, 6, 1), "wait 80",  # the older command, one undo too
        sx(CMD_UI_NAV, 14, 18), "wait 80",
        sx(CMD_PATTERN_CLEAR, 15, 1, 0), "wait 80",        # clearing a track not shown undoes on that track
        sx(CMD_UI_NAV, 16, 18), "wait 80",
    ])
    a = acks_of(msgs)
    assert [a[r] for r in (2, 4, 5, 7, 9, 10, 11, 12, 13, 14, 15, 16)] == [0, 3, 0, 0, 4, 6, 4, 1, 0, 0, 0, 0], a
    assert steps_reply(msgs, 3)["steps"] == 0b10001
    assert steps_reply(msgs, 6)["steps"] == 0b10001
    assert steps_reply(msgs, 8)["steps"] == 0b10
    pats = [m for m in msgs if m.get("msg") == MSG_PATTERNS]
    assert any(p["pats"][3] == 2 for p in pats)
    used = lambda p, t, n: p["used"] >> (t * 8 + n) & 1
    assert any(used(p, 1, 6) for p in pats) and not used(pats[-1], 1, 6), "undo of a clone"
    assert any(not used(p, 1, 0) for p in pats) and used(pats[-1], 1, 0), "undo of a clear"
    print("  ok   CLIP_PASTE (0x1D) patterns across tracks, overwrite guard, kinds, undo of paste/clone/clear")


def test_clip_paste_bars_and_length():
    B = lambda req, *a: sx(CMD_CLIP_PASTE, req, 1, *a)
    G = lambda req, trk, pg: sx(CMD_TRACK_STEPS_GET, req, trk, pg)
    _, msgs = run_scenario([
        "wait 100", "step 2 1 1 60 110", "step 2 1 3 64 100", "step 3 1 2 62 90",
        sx(CMD_HELLO, 1, 0x3F, 1, 50), "wait 200",
        sx(CMD_SELECT_TRACK, 2, 1), "wait 40", sx(CMD_UI_NAV, 3, 7), "wait 40",
        sx(CMD_PATTERN_LEN, 4, 1, *len14(16)), "wait 60",
        B(5, 1, 0, 0, 1, 0, 2, 1), "wait 60",              # bar 1 -> bar 3: the pattern made 48 long
        G(6, 1, 2), "wait 40",
        sx(CMD_UI_NAV, 7, 18), "wait 60", G(8, 1, 0), "wait 40",
        sx(CMD_PATTERN_LEN, 9, 1, *len14(256)), "wait 60", G(10, 1, 15), "wait 40",
        sx(CMD_UI_NAV, 11, 18), "wait 60", G(12, 1, 15), "wait 40",   # the bar shown is one it still has
        B(13, 1, 0, 0, 2, 0, 1, 1), "wait 60",             # onto another track's bar 2
        sx(CMD_SELECT_TRACK, 14, 2), "wait 40", G(15, 2, 1), "wait 40",
        B(16, 1, 0, 0, 0, 0, 1, 1), "wait 40",             # onto a kit
        B(17, 1, 0, 0, 1, 0, 16, 1), "wait 40",            # past the last bar
        sx(CMD_PATTERN_LEN, 18, 1, *len14(257)), "wait 40",
        sx(CMD_PATTERN_LEN, 19, 1, 0, 0), "wait 40",
    ])
    a = acks_of(msgs)
    assert [a[r] for r in (4, 5, 7, 9, 11, 13, 16, 17, 18, 19)] == [0, 0, 0, 0, 0, 0, 6, 1, 1, 1], a
    s = steps_reply(msgs, 6)
    assert (s["pg"], s["len"], s["steps"]) == (2, 48, 0b101), s
    assert steps_reply(msgs, 8)["len"] == 16
    s = steps_reply(msgs, 10)
    assert (s["pg"], s["len"]) == (15, 256), s
    s = steps_reply(msgs, 12)
    assert (s["pg"], s["len"]) == (0, 16), s
    s = steps_reply(msgs, 15)
    assert (s["pg"], s["steps"]) == (1, 0b101), s
    print("  ok   CLIP_PASTE bars within and across tracks, PATTERN_LEN (0x1E) 1..256, undo, range guards")


def test_clip_paste_aux():
    _, msgs = run_scenario([
        "wait 100", sx(CMD_HELLO, 1, 0x3F, 1, 50), "wait 200",
        sx(CMD_SELECT_TRACK, 2, 12), "wait 40",
        sx(CMD_STEP_PAD, 3, 12, 0, 5, 1), "wait 20", sx(CMD_STEP_PAD, 4, 12, 0, 5, 0), "wait 40",
        sx(CMD_CLIP_PASTE, 5, 1, 12, 0, 0, 12, 0, 1, 1), "wait 60",      # WEAVE bar 1 -> 2
        sx(CMD_TRACK_STEPS_GET, 6, 12, 1), "wait 40",
        sx(CMD_CLIP_PASTE, 7, 1, 12, 0, 0, 12, 0, 4, 1), "wait 40",      # WEAVE has 4 bars
        sx(CMD_PATTERN_LEN, 8, 12, *len14(65)), "wait 40",
        sx(CMD_UI_NAV, 9, 18), "wait 60",
        sx(CMD_CLIP_PASTE, 10, 0, 12, 0, 0, 1, 1, 0, 1), "wait 40",      # WEAVE onto a synth
    ])
    a = acks_of(msgs)
    assert [a[r] for r in (5, 7, 8, 9, 10)] == [0, 1, 1, 0, 6], a
    s = steps_reply(msgs, 6)
    assert (s["pg"], s["steps"]) == (1, 0b100000) and s["len"] >= 32, s
    print("  ok   CLIP_PASTE on WEAVE: bars, its 4-bar limit, undo, kinds")


def test_clip_paste_conductor():
    """A synth's pattern and bar onto the conductor and back: the notes, without locks; a kit and THROW refused."""
    P = lambda req, *a: sx(CMD_CLIP_PASTE, req, *a)
    _, msgs = run_scenario([
        "wait 100", "notes 2 1 1 4 100 60 64 67", "notes 2 1 5 4 100 57 60 64", "notes 9 1 2 1 100 62 65 69",
        "lock 9 1 2 e2 5", sx(CMD_HELLO, 1, 0x3F, 1, 50), "wait 200",
        P(2, 0, 1, 0, 0, 8, 1, 0, 0), "wait 60",           # T2 P1 -> COND P2
        "expect noteat 9 2 1 3 67", "expect noteat 9 2 5 1 57",
        "lock 2 1 1 e2 7",
        P(3, 1, 1, 0, 0, 8, 0, 1, 1), "wait 60",           # T2 P1 bar 1 -> COND P1 bar 2
        "expect noteat 9 1 17 2 64", "expect lock 9 1 17 e2 255", "expect lock 9 1 2 e2 5", "expect plen9 32",
        sx(CMD_UI_NAV, 4, 18), "wait 60", "expect note 9 1 17 0", "expect plen9 16",
        P(5, 0, 8, 0, 0, 2, 0, 0, 1), "wait 40",           # COND P1 -> T3 P1 (empty)
        "expect noteat 3 1 2 3 69", "expect lane 3 1 e2 0",
        P(6, 0, 8, 0, 0, 1, 0, 0, 1), "wait 40",           # T2 P1 in use: asks for the overwrite bit
        P(7, 0, 8, 0, 0, 0, 1, 0, 1), "wait 40",           # onto the kit
        P(8, 0, 8, 0, 0, 9, 1, 0, 1), "wait 40",           # onto THROW
        P(9, 1, 0, 0, 0, 8, 0, 0, 1), "wait 40",           # a kit's bar onto COND
    ])
    a = acks_of(msgs)
    assert [a[r] for r in (2, 3, 4, 5, 6, 7, 8, 9)] == [0, 7, 0, 7, 3, 6, 6, 6], a
    print("  ok   CLIP_PASTE between a synth and COND: notes, no locks, undo, kinds")


def test_clip_paste_mod():
    """MOD's lanes: a bar within a 64-step page, onto another page (a new lane) and a whole pattern."""
    G = lambda req, pg: sx(CMD_TRACK_STEPS_GET, req, 13, pg)
    M = lambda req, *a: sx(CMD_CLIP_PASTE, req, *a)
    _, msgs = run_scenario([
        "wait 100", "modlane 1 2 cut step", "scenemod 1 1", "modval 1 2 cut 1 40 4 90",
        sx(CMD_HELLO, 1, 0x3F, 1, 50), "wait 200",
        sx(CMD_SELECT_TRACK, 2, 13), "wait 60",
        M(3, 1, 13, 0, 0, 13, 0, 1, 1), "wait 60", G(4, 1), "wait 40",
        M(5, 1, 13, 0, 0, 13, 0, 5, 1), "wait 60", G(6, 5), "wait 40",
        M(7, 0, 13, 0, 0, 13, 2, 0, 1), "wait 80", G(8, 5), "wait 40",
        sx(CMD_UI_NAV, 9, 18), "wait 40",
    ])
    a = acks_of(msgs)
    assert [a[r] for r in (3, 5, 7, 9)] == [0, 0, 0, 4], a
    for req, pg in ((4, 1), (6, 5), (8, 5)):
        s = steps_reply(msgs, req)
        assert (s["pg"], s["steps"]) == (pg, 0b1001), (req, s)
    print("  ok   CLIP_PASTE on MOD: bars on the same and another page, whole pattern, no false undo")


def test_clip_paste_scenes():
    C = lambda req, src, dst, fl: sx(CMD_CLIP_PASTE, req, 2, 0, 0, src, 0, 0, dst, fl)
    _, msgs = run_scenario([
        "wait 100", "step 2 1 1 60 110", "step 2 3 1 60 110", sx(CMD_HELLO, 1, 0x3F, 1, 50), "wait 200",
        sx(CMD_PATTERN_SELECT, 2, 1, 2), "wait 60",        # scene 1 plays T2 P3
        C(3, 0, 4, 1), "wait 80",                          # -> scene 5, and there
        C(4, 0, 4, 1), "wait 40",                          # in use: asks for the overwrite bit
        sx(CMD_PATTERN_SELECT, 5, 1, 0), "wait 60",        # scene 5: T2 P1
        C(6, 0, 4, 3), "wait 80",                          # over the scene playing: P3 again
        sx(CMD_UI_NAV, 7, 18), "wait 80",                  # undone: P1, live
        C(8, 9, 10, 1), "wait 40", C(9, 0, 0, 3), "wait 40",
    ])
    a = acks_of(msgs)
    assert [a[r] for r in (3, 4, 6, 7, 8, 9)] == [0, 3, 0, 0, 4, 1], a
    assert [m for m in msgs if m.get("msg") == MSG_SCENE_STATE][-1]["active"] == 4
    assert [m for m in msgs if m.get("msg") == MSG_SCENE_MASK][-1]["mask"] >> 4 & 1
    seen = [m["pats"][1] for m in msgs if m.get("msg") == MSG_PATTERNS]
    runs = [p for i, p in enumerate(seen) if i == 0 or p != seen[i - 1]]
    assert runs == [0, 2, 0, 2, 0], f"T2's pattern through paste and undo: {runs}"
    print("  ok   CLIP_PASTE scenes: onto empty, guarded, over the one playing, undone live")


def menu_state(msgs):
    """The menu as an app keeps it: the last header and its rows."""
    head, rows = None, {}
    for m in msgs:
        if m.get("msg") == MSG_MENU:
            if head and m["gen"] != head["gen"]:
                rows = {}
            head = m
        elif m.get("msg") == MSG_MENU_ROW and head and m["gen"] == head["gen"]:
            rows[m["row"]] = m
    return head, [rows.get(i) for i in range(head["n"])] if head else []


def test_menu_mirror():
    pre = ["wait 100", sx(CMD_HELLO, 1, 0x7F, 1, 50), "wait 300", sx(CMD_UI_NAV, 2, 4), "wait 100",
           sx(CMD_UI_NAV, 3, 0), "wait 400"]
    h, rows = menu_state(run_scenario(pre)[1])
    assert h["flags"] == 1 and h["depth"] == 0 and all(rows), (h, rows)
    names = [r["name"] for r in rows]
    st = names.index("SETTINGS")
    assert rows[st]["type"] == 3
    step = [*pre, sx(CMD_MENU_ROW, 4, h["gen"], st, 0), "wait 400"]
    h2, rows2 = menu_state(run_scenario(step)[1])
    assert h2["title"] == "Settings" and h2["depth"] == 1 and all(rows2) and h2["gen"] != h["gen"]
    mi = next(i for i, r in enumerate(rows2) if r["name"] == "PLAYING")
    step += [sx(CMD_MENU_ROW, 5, h["gen"], 0, 0), "wait 60",            # a tap on the list before: refused
             sx(CMD_MENU_ROW, 6, h2["gen"], mi, 0), "wait 400"]
    _, msgs = run_scenario(step)
    h3, rows3 = menu_state(msgs)
    assert acks_of(msgs)[5] == 3 and h3["depth"] == 2 and all(rows3), h3
    assert all(r["name"] == r["name"].upper() for r in rows + rows2 + rows3 if r["type"] > 1), "a row's name: as the FM-1 shows it"
    v = next(i for i, r in enumerate(rows3) if r["type"] == 4)          # a value: turned at once, the list stays
    turn = [*step, sx(CMD_MENU_ROW, 7, h3["gen"], v, 1), "wait 200", sx(CMD_MENU_ROW, 8, h3["gen"], v, 0x7F), "wait 200"]
    _, msgs = run_scenario(turn)
    vals = [m["val"] for m in msgs if m.get("msg") == MSG_MENU_ROW and m["gen"] == h3["gen"] and m["row"] == v]
    assert len(set(vals)) >= 2 and menu_state(msgs)[0]["flags"] == 1, vals
    # on or off (T2's MIDI OUT): marked as a switch; SEL, from the app, changes it and the list stays
    edit = ["wait 100", sx(CMD_HELLO, 1, 0x7F, 1, 50), "wait 300", sx(CMD_SELECT_TRACK, 9, 1), "wait 60", sx(CMD_UI_NAV, 2, 6),
            "wait 100", sx(CMD_UI_NAV, 3, 0), "wait 500"]
    e, rows4 = menu_state(run_scenario(edit)[1])
    assert {r["name"] for r in rows4 if r["lst"] and r["amount"]} == {"MIDI OUT"}, rows4
    m = next(i for i, r in enumerate(rows4) if r["name"] == "MIDI OUT")
    for taps, want in ((1, "off"), (2, "on")):
        _, msgs = run_scenario([*edit, *[x for t in range(taps) for x in (sx(CMD_MENU_ROW, 20 + t, e["gen"], m, 0), "wait 200")]])
        assert acks_of(msgs)[20] == 0 and menu_state(msgs)[0]["flags"] == 1 and menu_state(msgs)[1][m]["val"] == want, (taps, want)
    h4, _ = menu_state(run_scenario([*step, sx(CMD_UI_NAV, 9, 3), "wait 200"])[1])
    assert h4["title"] == "Settings"
    h5, _ = menu_state(run_scenario([*step, *[x for r in (9, 10, 11) for x in (sx(CMD_UI_NAV, r, 3), "wait 200")]])[1])
    assert h5["flags"] == 0
    off = run_scenario([x.replace(lcp_hex(CMD_HELLO, 1, 0x7F, 1, 50), lcp_hex(CMD_HELLO, 1, 0x7F, 0, 50)) for x in pre])[1]
    assert not any(m.get("msg") in (MSG_MENU, MSG_MENU_ROW) for m in off), "an older app gets none"
    print("  ok   SEL menus (0x54/0x55/0x1F): rows, submenus, values, back, stale taps, silent without the cap")


def options_of(msgs, row):
    """A row's values as an app gathers them: the last list sent, whole."""
    names = []
    for m in msgs:
        if m.get("msg") == MSG_MENU_OPTS and m["row"] == row:
            names = names[: m["start"]] + m["names"]
            n, cur = m["n"], m["cur"]
    assert names and len(names) == n, (row, names)
    return names, cur


def test_menu_values():
    hello = sx(CMD_HELLO, 1, 0x7F, 1, 50)
    glo = ["wait 100", hello, "wait 300", sx(CMD_UI_NAV, 2, 4), "wait 100", sx(CMD_UI_NAV, 3, 0), "wait 400"]
    # a keepalive's HELLO: the same list, under the same number, whole again
    _, msgs = run_scenario([*glo, sx(CMD_HELLO, 4, 0x5F, 1, 50), "wait 400"])
    assert len({m["gen"] for m in msgs if m.get("msg") == MSG_MENU and m["flags"] == 1}) == 1
    assert all(menu_state(msgs)[1])

    # over BLE, whose queue is small: every row's names arrive whole
    over_ble = ["wait 1100", "ble connect", "wait 100"] + [
        "blesx " + x.split(" ", 1)[1].replace(" ", "") if x.split(" ", 1)[0] in ("sysex", "sx") else x
        for x in [hello, "wait 500", sx(CMD_SELECT_TRACK, 9, 0), "wait 300", sx(CMD_UI_NAV, 2, 6), "wait 300",
                  sx(CMD_UI_NAV, 3, 0), "wait 900"]]
    assert sum(x.startswith("blesx") for x in over_ble) == 4, over_ble
    h, rows = menu_state(run_scenario(over_ble)[1])
    listed = [i for i, r in enumerate(rows) if r["lst"]]
    assert listed, rows
    for i in listed:
        ask = "blesx " + lcp_hex(CMD_MENU_ROW, 6, h["gen"], i, 0, 0x7F).replace(" ", "")
        names, cur = options_of(run_scenario([*over_ble, ask, "wait 600"])[1], i)
        assert names[cur] == rows[i]["val"], (rows[i], names)

    def lists():
        """Edit's, Steps', GLO's and Settings' lists, each with the way there."""
        for trk in (0, 1):                                              # a kit, a synth
            for op in range(4, 19):
                if op in (8, 9, 10, 11, 12, 13, 18):                    # (holds, step moves, the engine, undo)
                    continue
                way = ["wait 100", hello, "wait 300", sx(CMD_SELECT_TRACK, 9, trk), "wait 60", sx(CMD_UI_NAV, 2, op),
                       "wait 100", sx(CMD_UI_NAV, 3, 0), "wait 500"]
                yield f"T{trk + 1} {menu_state(run_scenario(way)[1])[0]['title']}", way
        for end in (0, 1, 2):                                           # a song slot's end: none, a riser, a cut
            way = ["wait 100", "song 1:2 2:2", hello, "wait 300", sx(CMD_UI_NAV, 2, 3), "wait 100", sx(CMD_UI_NAV, 3, 3),
                   "wait 100", "expect page Song", sx(CMD_UI_NAV, 4, 0), "wait 500"]
            h, rows = menu_state(run_scenario(way)[1])
            at = next(i for i, r in enumerate(rows) if r["name"] == "ENDING")
            yield f"Song, ending {end}", [*way, sx(CMD_MENU_ROW, 5, h["gen"], at, 0, end), "wait 300"]
        h, rows = menu_state(run_scenario(glo)[1])
        for i, r in enumerate(rows):
            if r["type"] != 3:
                continue
            sub = [*glo, sx(CMD_MENU_ROW, 4, h["gen"], i, 0), "wait 400"]
            yield r["name"], sub
            h2, rows2 = menu_state(run_scenario(sub)[1])
            for j, q in enumerate(rows2):
                if q["type"] == 3 and q["name"] != "Bluetooth":
                    yield q["name"], [*sub, sx(CMD_MENU_ROW, 5, h2["gen"], j, 0), "wait 400"]

    seen, missed, unnamed = {}, [], {}

    def one(where, way):
        h, rows = menu_state(run_scenario(way)[1])
        for i, r in enumerate(rows):
            assert r["type"] in (4, 5) or not r["lst"], r
            if not r["lst"]:
                continue
            ask = [*way, sx(CMD_MENU_ROW, 6, h["gen"], i, 0, 0x7F), "wait 600"]     # (64 presets take a while)
            names, cur = options_of(run_scenario(ask)[1], i)
            if not any(names):                                          # (counted, not named: the app writes them)
                unnamed.setdefault(r["name"], (r["val"], cur, len(names)))
                continue
            assert names[cur] == r["val"], (where, r, names)
            seen[f"{where}: {r['name']}"] = names
            if r["name"] in ("USB PORT", "CARD"):
                continue                                                # (the port itself changes)
            for o in {0, len(names) // 2, len(names) - 1}:
                _, msgs = run_scenario([*way, sx(CMD_MENU_ROW, 7, h["gen"], i, 0, o), "wait 400"])
                now = next((q for q in menu_state(msgs)[1] if (q["name"], q["type"]) == (r["name"], r["type"])), rows[i])
                if acks_of(msgs)[7] or now["val"].split(" (")[0] != names[o].split(" (")[0]:
                    missed.append((where, r["name"], names[o], now["val"], names))
            assert acks_of(run_scenario([*way, sx(CMD_MENU_ROW, 7, h["gen"], i, 0, len(names)), "wait 100"])[1])[7] == 1

    with ThreadPoolExecutor(6) as pool:
        for done in [pool.submit(one, *x) for x in lists()]:
            done.result()
    assert not missed, "\n".join(map(str, missed))
    assert len(seen) >= 10, seen
    print("         counted:", unnamed)
    for k, v in seen.items():
        print(f"         {k}: {', '.join(v)}")
    print("  ok   SEL menus' values (0x1F opt, 0x56): every name listed, picked, and a keepalive changes nothing")


def test_menu_loads():
    """ENGINE, PRESET and KIT load as they are picked and the list stays; every value can be picked or slid."""
    hello = sx(CMD_HELLO, 1, 0x7F, 1, 50)

    def way(trk, op=6):
        return ["wait 100", hello, "wait 300", sx(CMD_SELECT_TRACK, 9, trk), "wait 60", sx(CMD_UI_NAV, 2, op),
                "wait 100", sx(CMD_UI_NAV, 3, 0), "wait 500"]

    for trk, name in ((1, "ENGINE"), (1, "PRESET"), (0, "KIT"), (0, "ENGINE")):
        h, rows = menu_state(run_scenario(way(trk))[1])
        i = [r["type"] in (4, 5) and r["name"] for r in rows].index(name)     # (a page may have its name)
        assert rows[i]["type"] == 4 and rows[i]["lst"], rows[i]                 # (a value set at once, no "Load")
        names, cur = options_of(run_scenario([*way(trk), sx(CMD_MENU_ROW, 6, h["gen"], i, 0, 0x7F), "wait 600"])[1], i)
        assert names[cur] == rows[i]["val"], (name, cur, rows[i])
        to = 3 if cur != 3 else 4
        for turn in ((0, to), (1,)):                                            # picked; a step on (an older app's +)
            _, msgs = run_scenario([*way(trk), sx(CMD_MENU_ROW, 7, h["gen"], i, *turn), "wait 500"])
            h2, rows2 = menu_state(msgs)
            now = {r["name"]: r["val"] for r in rows2 if r["type"] == 4}     # (not the page of its name)
            want = names[to] if len(turn) == 2 else names[min(cur + 1, len(names) - 1)]
            assert acks_of(msgs)[7] == 0 and h2["flags"] == 1 and now[name] == want, (name, turn, now)
            assert rows2[h2["sel"]]["name"] == name, (name, h2)
            if (trk, name) != (0, "ENGINE") and len(turn) == 2:                 # (the track has it: its name)
                nm = [m for m in msgs if m.get("msg") == MSG_TRACK_INFO and m["trk"] == trk][-1]
                assert nm["name"] == names[to], (name, nm)

    # a sample's row: a value that turns, and on LOOM-8 SD one SEL opens the card's files for too (not a submenu)
    _, rows = menu_state(run_scenario(["wait 100", "knob 3 engine sample", *way(2)])[1])
    smp = next(r for r in rows if r["name"] == "SAMPLE")
    assert smp["type"] == 4 and smp["lst"] and smp["opens"] == ("card" in HOST.name), smp

    def slid(trk, op, name, to, want, turn=0):
        pre = way(trk, op)
        h, rows = menu_state(run_scenario(pre)[1])
        i = [r["type"] in (4, 5) and r["name"] for r in rows].index(name)     # (a page may have its name)
        assert rows[i]["amount"] or rows[i]["lst"], rows[i]
        _, msgs = run_scenario([*pre, sx(CMD_MENU_ROW, 7, h["gen"], i, 0, *([to] if to < 127 else [to & 127, to >> 7])), "wait 400"])
        assert acks_of(msgs)[7] == 0 and menu_state(msgs)[1][i]["val"] == want, (name, menu_state(msgs)[1][i])

    slid(0, 6, "FIRST NOTE", 0, "C-1 (0)")
    slid(0, 6, "FIRST NOTE", 60, "C4 (60)")
    slid(1, 6, "MIDI CHANNEL", 9, "10")
    slid(1, 7, "ROTATE", 0, "L16")
    slid(1, 7, "ROTATE", 31, "R16")
    slid(1, 7, "SHIFT NOTES", 23, "-1")
    slid(1, 7, "SHIFT NOTES", 24, "+1")
    slid(1, 6, "SAVE AS PRESET", 2, "U3 (empty)")
    # nothing to turn there: off (a kit's sends are its keys')
    _, rows = menu_state(run_scenario(way(0, 14))[1])
    assert [r["off"] for r in rows if r["name"] in ("FX 1", "FX 2", "PAN", "LEVEL")] == [True, True, False, False], rows
    print("  ok   SEL menus: ENGINE, PRESET, KIT load as they are picked; every other value has its names or its range")


def test_picks():
    """What the top four and the page's knobs are one of: dots, names, ranges; PARAM_SET picks one."""
    hello = ["wait 100", sx(CMD_HELLO, 1, 0x7F, 1, 50), "wait 400"]

    def last(msgs, pid):
        d = {}
        for m in msgs:
            if m.get("msg") in (MSG_PARAM_DESC, MSG_PARAM_STATE) and m["pid"] == pid:
                d.update(m)
        return d

    def ask(way, pid):
        return run_scenario([*hello, *way, "wait 200", sx(CMD_MENU_ROW, 9, 0, 0x40 + pid, 0, 0x7F), "wait 500"])[1]

    def pick(way, pid, v):
        msgs = run_scenario([*hello, *way, "wait 200", sx(CMD_PARAM_SET, 9, 0x7F, pid, *len14(v)), "wait 300"])[1]
        return acks_of(msgs)[9], last(msgs, pid)

    synth = [sx(CMD_SELECT_TRACK, 2, 1), "wait 60", sx(CMD_UI_NAV, 3, 6), "wait 100"]          # T2's Engine page
    glo = [sx(CMD_UI_NAV, 3, 14), "wait 100"]                                                  # Mix
    # SELECT: a row of pages, the one shown among them; its pages by number, one picked at once
    d = last(run_scenario([*hello, *synth, "wait 200"])[1], 1)
    assert d["flags"] & 0x10 and d["val"] == 0 and d["hi"] >= 2 and d["txt"] == f"1/{d['hi'] + 1}", d
    names, cur = options_of(ask(synth, 1), 0x41)
    assert cur == 0 and names[0] == "#4" and all(n[0] == "#" for n in names), names
    assert pick(synth, 1, 2)[1]["val"] == 2
    # PRESETS: the engine's sounds by name, the track's among them, one loaded at once
    for way, least in ((synth, 5), ([sx(CMD_SELECT_TRACK, 2, 0), "wait 60", sx(CMD_UI_NAV, 3, 6)], 10)):
        names, cur = options_of(ask(way, 2), 0x42)
        d = last(run_scenario([*hello, *way, "wait 200"])[1], 2)
        assert len(names) >= least and d["hi"] == len(names) - 1 and d["flags"] & 0x20, (names, d)
        if cur == 0x7F:                                                 # (T1's kit as it starts: none by name)
            assert d["val"] == 0x3FFF and way is not synth, d
        else:
            assert d["val"] == cur and names[cur].lower() == d["txt"].lower(), (names, cur, d)
        rc, d = pick(way, 2, 3)
        assert rc == 0 and d["val"] == 3 and d["txt"].lower() == names[3].lower(), (rc, d, names)
        assert pick(way, 2, len(names))[0] == 1
    # an effect (the catalog's), a filter's type, a scene, on Mix a track (as ALGORITHM)
    fx = [sx(CMD_SELECT_TRACK, 2, 1), "wait 60", "tap FX", "wait 60"]
    names, _ = options_of(ask(fx, 2), 0x42)
    rc, d = pick(fx, 2, 4)
    assert "drive" in names and rc == 0 and d["txt"] == names[4], (names, rc, d)
    names, _ = options_of(ask([], 2), 0x42)
    a, b = (options_of(ask(glo, p), 0x40 + p) for p in (2, 3))
    assert a == b and a[0][:2] == ["T1", "T2"] and len(a[0]) == 10, (a, b)
    assert pick(glo, 2, 4)[1]["txt"] == "T5" and pick(glo, 3, 4)[1]["txt"] == "T5"
    names, _ = options_of(ask(synth, 3), 0x43)
    assert len(names) == 12 and names[-1] == "MOD", names
    assert pick(synth, 3, 9)[1]["txt"] == "THROW"
    # the page's knobs: an amount from its first to its last, set in one go; a list by its names
    env = [sx(CMD_SELECT_TRACK, 2, 1), "wait 60", sx(CMD_UI_NAV, 3, 16), "wait 100"]
    for pid in (4, 6):
        r = [m for m in ask(env, pid) if m.get("msg") == MSG_MENU_OPTS][-1]
        assert r["n"] == 0 and r["row"] == 0x40 + pid and r["hi"] >= 100 and all(r["names"]), r
        top = r["hi"]
        for v in (0, 100, top, top + 1):
            rc, d = pick(env, pid, v)
            assert (rc, d["val"]) == ((0, v) if v <= top else (1, d["val"])), (pid, v, rc, d)
        assert pick(env, pid, top)[1]["txt"] == r["names"][1] and pick(env, pid, 0)[1]["txt"] == r["names"][0], r
    lfo = [sx(CMD_SELECT_TRACK, 2, 1), "wait 60", sx(CMD_UI_NAV, 3, 17), "wait 100"]
    for pid in range(4, 8):
        d = last(run_scenario([*hello, *lfo, "wait 200"])[1], pid)
        if not d["flags"] & 0x20 or not d["hi"]:
            continue
        names, cur = options_of(ask(lfo, pid), 0x40 + pid)
        assert len(names) == d["hi"] + 1 and names[cur] == d["txt"], (d, names)
        for v in {0, len(names) - 1}:
            rc, d = pick(lfo, pid, v)
            assert rc == 0 and d["val"] == v and d["txt"] == names[v], (pid, v, rc, d, names)
    # ARP's Chords: PRESETS and KNOB 1 the sets by name, KNOBS 2 to 4 the chord's; the first change makes "user" the last
    chords = [sx(CMD_SELECT_TRACK, 2, 1), "wait 60", sx(CMD_UI_NAV, 3, 5), "wait 60", sx(CMD_UI_NAV, 4, 1), "wait 100"]
    for pid in (2, 4):
        names, cur = options_of(ask(chords, pid), 0x40 + pid)
        assert (len(names), cur, names[:2], names[-1]) == (25, 0, ["off", "pop 1"], "dark 3"), (names, cur)
        rc, d = pick(chords, pid, 14)
        assert rc == 0 and d["val"] == 14 and d["txt"] == names[14] == "jazz 2", (rc, d)
    on = [*chords, sx(CMD_PARAM_SET, 5, 0x7F, 4, *len14(1)), "wait 200"]
    names, cur = options_of(ask(on, 6), 0x46)
    assert len(names) == 22 and cur == 0 and names[0] == "maj" and "m7" in names, (names, cur)
    for pid, v, txt in ((5, 9, "A"), (6, names.index("m7"), "m7"), (7, 1, "1st")):
        rc, d = pick(on, pid, v)
        assert rc == 0 and d["val"] == v and d["txt"] == txt, (pid, rc, d)
    own = [*on, sx(CMD_PARAM_SET, 6, 0x7F, 7, *len14(1)), "wait 200"]
    names, cur = options_of(ask(own, 2), 0x42)
    assert len(names) == 26 and cur == 25 and names[-1] == "user", (names, cur)
    # a set picked from the app, by either: what comes with it as on the FM-1 (the track stops following COND, and follows with
    # it off; COND's scale is the set's)
    cond = [*chords, sx(CMD_SELECT_TRACK, 8, 8), "wait 100"]
    for pid in (2, 4):
        run_scenario([*hello, *chords, "expect par2.brain 1", sx(CMD_PARAM_SET, 9, 0x7F, pid, *len14(14)), "wait 100", "expect par2.brain 0",
                      sx(CMD_PARAM_SET, 10, 0x7F, pid, *len14(0)), "wait 100", "expect par2.brain 1"])
        run_scenario([*hello, *cond, "expect par9.e3 0", sx(CMD_PARAM_SET, 9, 0x7F, pid, *len14(3)), "wait 100", "expect par9.e3 1",
                      sx(CMD_PARAM_SET, 10, 0x7F, pid, *len14(2)), "wait 100", "expect par9.e3 0"])
    # COND from there: its Chords, the first of its ARP; from another page of ARP its Engine, as before
    for way, page in ((chords, 42), (chords[:4], 4)):
        msgs = run_scenario([*hello, *way, sx(CMD_SELECT_TRACK, 8, 8), "wait 200"])[1]
        assert [m for m in msgs if m.get("msg") == MSG_TRACK_SEL][-1]["page"] == page, (way, page)
    # a SEL list's amount: its range, then a value past what one byte holds
    way = [*hello, *glo, sx(CMD_UI_NAV, 4, 1), "wait 100", sx(CMD_UI_NAV, 5, 0), "wait 500"]
    seen = 0
    for nav in ([], [sx(CMD_UI_NAV, 6, 1), "wait 60"], [sx(CMD_UI_NAV, 6, 1), "wait 60", sx(CMD_UI_NAV, 7, 1), "wait 60"]):
        for trk, op in ((1, 16), (0, 6), (1, 15), (1, 4)):
            way = [*hello, sx(CMD_SELECT_TRACK, 2, trk), "wait 60", sx(CMD_UI_NAV, 3, op), "wait 60", *nav, sx(CMD_UI_NAV, 5, 0), "wait 500"]
            h, rows = menu_state(run_scenario(way)[1])
            for i, row in enumerate(rows):
                if not row["amount"] or row["lst"]:
                    continue
                q = [m for m in run_scenario([*way, sx(CMD_MENU_ROW, 9, h["gen"], i, 0, 0x7F), "wait 200"])[1]
                     if m.get("msg") == MSG_MENU_OPTS][-1]
                assert q["n"] == 0 and 0 <= q["val"] <= q["hi"], (row, q)
                for v in (0, q["hi"]):
                    msgs = run_scenario([*way, sx(CMD_MENU_ROW, 9, h["gen"], i, 0, 0, *len14(v)), "wait 300",
                                         sx(CMD_MENU_ROW, 10, h["gen"], i, 0, 0x7F), "wait 200"])[1]
                    now = [m for m in msgs if m.get("msg") == MSG_MENU_OPTS][-1]
                    assert acks_of(msgs)[9] == 0 and now["val"] == v, (row, v, now)
                seen += 1
    assert seen > 20, seen
    print(f"  ok   Picks (0x08, 0x1F row 0x40+, 0x56 ranges): pages, presets, effects, tracks, knobs; {seen} list amounts")


def test_knob_feel():
    """A knob of few values takes two clicks a value on the FM-1, however fast; one of many none more; HOME back."""
    def val(way, k):
        out, msgs = run_scenario(["wait 100", "knobfeel 1", sx(CMD_HELLO, 1, 0x7F, 1, 50), "wait 300", sx(CMD_SELECT_TRACK, 2, 1),
                                  "wait 60", sx(CMD_UI_NAV, 3, 17), "wait 200", *way, "wait 300"])
        d = {}
        for m in msgs:
            if m.get("msg") in (MSG_PARAM_DESC, MSG_PARAM_STATE) and m["pid"] == 3 + k:
                d.update(m)
        return d["val"]
    few = val([], 1)
    assert val(["turn K1 1"], 1) == few
    assert val(["turn K1 1", "wait 50", "turn K1 1"], 1) == few + 1
    assert val(["turn K1 1", "wait 50", "turn K1 -1", "wait 50", "turn K1 1"], 1) == few
    assert val(["turn K1 1", "wait 50", "turn K1 1", "wait 50", "turn K1 -1", "wait 50", "turn K1 -1"], 1) == few
    print("  ok   Few values, two clicks each (knobfeel)")


def last_param(msgs, pid):
    """What an app knows of a knob: its last description, with the states sent since."""
    d = {}
    for m in msgs:
        if m.get("msg") in (MSG_PARAM_DESC, MSG_PARAM_STATE) and m["pid"] == pid:
            d.update(m)
    return d


def test_master_is_the_volume():
    """Master is the MASTER knob's volume: told as the knob turns, set by the app, and taken over by the knob with no jump."""
    pre = ["wait 100", sx(CMD_HELLO, 1, 0x7F, 1, 50), "wait 400"]
    app = lambda v: [sx(CMD_PARAM_SET, 9, 0x7F, 0, v, 0), "wait 200"]
    knob = lambda *at: [x for m in at for x in (f"master {m}", "wait 200")]

    def told(way):
        return last_param(run_scenario([*pre, *way])[1], 0)["val"]

    for m, v in ((4096, 127), (2048, 64), (1024, 32), (0, 0)):
        assert told(knob(m)) == v, (m, v)
    assert told(app(100)) == 100 and told([sx(CMD_PARAM_DELTA, 9, 0x7F, 0, s7(-10)), "wait 200"]) == 54
    # the knob at half, the app's at 100: halved, both halve; all the way, both arrive and stay together
    assert abs(told([*app(100), *knob(1024)]) - 50) <= 1
    assert told([*app(100), *knob(2060, 2040, 2048)]) == 100, "a knob nobody touches moves nothing"
    assert told([*app(100), *knob(4096)]) == 127 and told([*app(100), *knob(4096, 1024)]) == 32
    assert told([*app(100), *knob(0)]) == 0 and told([*app(100), *knob(0, 2048)]) == 64
    up = [told([*app(100), *knob(*[2048 + 256 * i for i in range(1, n)])]) for n in range(1, 9)]
    assert up == sorted(up) and max(b - a for a, b in zip(up, up[1:])) <= 5, up
    assert told([*knob(0), *app(100)]) == 0, "the knob at 0 is silence"

    def loud(way):
        got = {"a.wav": b""}
        run_scenario([*pre, sx(CMD_SELECT_TRACK, 2, 1), "wait 60", *way, "wav a.wav", "midi 91 40 64", "wait 500", "midi 81 40 00",
                      "wavstop"], got)
        with wave.open(io.BytesIO(got["a.wav"])) as w:
            x = array.array("h", w.readframes(w.getnframes()))
        return (sum(v * v for v in x) / len(x)) ** 0.5

    half, same, most, none = (loud(w) for w in (knob(2048), [*knob(1024), *app(64)], [*knob(1024), *app(127)], [*knob(0), *app(127)]))
    assert half > 50 and abs(same / half - 1) < 0.1 and most > 2.5 * half and none == 0, (half, same, most, none)
    print("  ok   Master: the FM-1's volume, both ways, no jump, silent at 0")


def test_step_menu_from_pads():
    """0.47's step menu from the app's pads: the steps chosen stay when they are let go, their notes are listed by name (a
    packed step's too), a pad pressed meanwhile adds nothing; and a later pad held 700 ms or longer sets no length."""
    pre = ["wait 100", sx(CMD_HELLO, 1, 0x7F, 1, 50), "wait 200", sx(CMD_SELECT_TRACK, 2, 1), "wait 60", sx(CMD_UI_NAV, 3, 7),
           "wait 60", "notes 2 1 1 1 100 48 52 55 59 62", "notes 2 1 2 1 100 62 65", "wait 60"]
    pad = lambda req, s, down: [sx(CMD_STEP_PAD, req, 1, 0, s, down), "wait 60"]
    get = [sx(CMD_TRACK_STEPS_GET, 60, 1, 0), "wait 60"]
    menu = [*pre, *pad(4, 0, 1), *pad(5, 1, 1), sx(CMD_UI_NAV, 6, 0), "wait 300", *pad(7, 0, 0), *pad(8, 1, 0), "wait 300"]
    _, msgs = run_scenario([*menu, *get])
    h, rows = menu_state(msgs)
    names = [r["name"] for r in rows]
    assert h["flags"] == 1 and names[:6] == ["REMOVE " + n for n in ("C3", "E3", "G3", "B3", "D4", "F4")], names
    assert all(r["val"] == "" for r in rows[:6]), rows[:6]
    assert "PASTE TO STEPS" in names and "COPY STEP" not in names, names
    assert steps_reply(msgs, 60)["held"] == 0b11, "let go, and still chosen"
    d4 = [sx(CMD_MENU_ROW, 9, h["gen"], names.index("REMOVE D4"), 0), "wait 300"]
    out, msgs = run_scenario([*menu, *pad(10, 4, 1), *pad(11, 4, 0), sx(CMD_UI_NAV, 12, 11), "wait 60", *d4,
                              "expect noteat 2 1 1 5 0", "expect noteat 2 1 1 4 59", "expect note 2 1 2 65", *get])
    acks, r = acks_of(msgs), steps_reply(msgs, 60)
    assert acks[9] == 0 and acks[12] != 0, acks                       # (no moving the steps under their menu)
    assert (r["steps"], r["held"]) == (0b11, 0), r
    assert menu_state(msgs)[0]["flags"] == 0
    for ms, tails in ((60, 0b1110), (800, 0)):                        # the later pad tapped, or held
        _, msgs = run_scenario([*pre, *pad(4, 0, 1), sx(CMD_STEP_PAD, 5, 1, 0, 3, 1), f"wait {ms}", *pad(6, 3, 0), *pad(7, 0, 0), *get])
        r = steps_reply(msgs, 60)
        assert (r["steps"], r["tails"], r["held"]) == (0b11, tails, 0), (ms, r)
    print("  ok   0.47's step menu from the pads: steps kept when let go, notes by name; a later pad held sets no length")


def test_length_two_again_is_one():
    """The step after the held one, tapped twice: 2 steps, then 1 (from the app's pads and the FM-1's own keys)."""
    pre = ["wait 100", sx(CMD_HELLO, 1, 0x3F, 1, 50), "wait 200"]
    for trk in (1, 12):
        for taps, tails in ((1, 0b10), (2, 0), (3, 0b10)):
            tap = [x for i in range(taps) for x in (sx(CMD_STEP_PAD, 20 + 2 * i, trk, 0, 1, 1), "wait 40",
                                                    sx(CMD_STEP_PAD, 21 + 2 * i, trk, 0, 1, 0), "wait 40")]
            _, msgs = run_scenario([
                *pre, sx(CMD_SELECT_TRACK, 2, trk), "wait 60", sx(CMD_UI_NAV, 3, 7), "wait 60", "midi 91 40 64", "wait 40",
                "midi 81 40 00", "wait 40", sx(CMD_STEP_PAD, 4, trk, 0, 0, 1), "wait 40", sx(CMD_STEP_PAD, 5, trk, 0, 0, 0), "wait 60",
                sx(CMD_STEP_PAD, 6, trk, 0, 0, 1), "wait 80", *tap, sx(CMD_STEP_PAD, 7, trk, 0, 0, 0), "wait 60",
                sx(CMD_TRACK_STEPS_GET, 8, trk, 0), "wait 60"])
            r = steps_reply(msgs, 8)
            assert (r["steps"], r["tails"]) == (1, tails), (trk, taps, r)
    for taps, tails in ((1, 0b10), (2, 0)):
        _, msgs = run_scenario([
            *pre, sx(CMD_SELECT_TRACK, 2, 1), "wait 60", sx(CMD_UI_NAV, 3, 7), "wait 60", "midi 91 40 64", "wait 40", "midi 81 40 00",
            "wait 40", "tapkey w0", "wait 60", "key w0 down", "wait 100", *["tapkey w1", "wait 60"] * taps, "key w0 up", "wait 60",
            sx(CMD_TRACK_STEPS_GET, 8, 1, 0), "wait 60"])
        r = steps_reply(msgs, 8)
        assert (r["steps"], r["tails"]) == (1, tails), (taps, r)
    print("  ok   Length 2 set again is 1: pads and keys, a synth and WEAVE")


def test_step_length_knob():
    """A step's LENGTH: quarters up to 2, then whole steps; Chance and the arpeggiator's Rate are amounts with names."""
    held = ["wait 100", sx(CMD_HELLO, 1, 0x7F, 1, 50), "wait 200", sx(CMD_SELECT_TRACK, 2, 1), "wait 60", sx(CMD_UI_NAV, 3, 7),
            "wait 60", "midi 91 40 64", "wait 40", "midi 81 40 00", "wait 40", sx(CMD_STEP_PAD, 4, 1, 0, 0, 1), "wait 40",
            sx(CMD_STEP_PAD, 5, 1, 0, 0, 0), "wait 60", sx(CMD_STEP_PAD, 6, 1, 0, 0, 1), "wait 150"]
    turn = lambda n: sx(CMD_PARAM_DELTA, 9, 1, 5, s7(n))
    d = last_param(run_scenario(held)[1], 5)
    assert d["name"] == "Length" and d["val"] == 0, d
    _, msgs = run_scenario([*held, *[x for _ in range(12) for x in (turn(1), "wait 80")]])
    seen = [m["txt"] for m in msgs if m.get("msg") in (MSG_PARAM_DESC, MSG_PARAM_STATE) and m["pid"] == 5 and m["val"]]
    seen = [t for i, t in enumerate(seen) if not i or t != seen[i - 1]]
    seen = seen[seen.index("1/4"):]                                      # (before: the page's own knob, PAT LEN)
    print("        ", ", ".join(seen))
    num = [float(t.split()[0]) if "/" not in t else None for t in seen]
    assert len(seen) >= 12 and num[-4:] == [3, 4, 5, 6] and num[-5] == 2, seen
    top = d["hi"]
    for v in (0, 1, 8, 9, 10, top):                                      # picked in one go, each its own
        got = last_param(run_scenario([*held, sx(CMD_PARAM_SET, 9, 1, 5, *len14(v)), "wait 200"])[1], 5)
        assert got["val"] == v, (v, got)
    a, b = (last_param(run_scenario([*held, *w])[1], 5) for w in ([turn(10), "wait 200"], [turn(12), "wait 100", turn(-2), "wait 200"]))
    assert a["val"] == b["val"] == 10 and a["txt"] == b["txt"], (a, b)
    c = last_param(run_scenario(held)[1], 6)
    q = [m for m in run_scenario([*held, sx(CMD_MENU_ROW, 9, 0, 0x46, 0, 0x7F), "wait 500"])[1] if m.get("msg") == MSG_MENU_OPTS][-1]
    assert c["name"] == "Chance" and not c["flags"] & 0x20 and q["hi"] == c["hi"] and q["names"][0] == c["txt"] == "always", (c, q)
    # its knob goes by 5 %: a value between two is the nearer one, from below or from above, never a cycle past it
    for frm, v, want in ((0, 43, 45), (0, 42, 40), (90, 43, 45), (90, 42, 40), (110, 98, 99), (0, 50, 50), (0, 1, 1), (0, 110, 110)):
        msgs = run_scenario([*held, sx(CMD_PARAM_SET, 8, 1, 6, *len14(frm)), "wait 200", sx(CMD_PARAM_SET, 9, 1, 6, *len14(v)), "wait 200"])[1]
        assert acks_of(msgs)[9] == 0 and last_param(msgs, 6)["val"] == want, (frm, v, want, last_param(msgs, 6))
    arp = ["wait 100", sx(CMD_HELLO, 1, 0x7F, 1, 50), "wait 200", sx(CMD_SELECT_TRACK, 2, 1), "wait 60", sx(CMD_UI_NAV, 3, 5), "wait 200",
           sx(CMD_PARAM_DELTA, 4, 1, 4, 1), "wait 200"]
    k = {p: last_param(run_scenario(arp)[1], p) for p in range(4, 8)}
    r = next(x for x in k.values() if x["name"] == "Rate")
    names, _ = options_of(run_scenario([*arp, sx(CMD_MENU_ROW, 9, 0, 0x40 + r["pid"], 0, 0x7F), "wait 500"])[1], 0x40 + r["pid"])
    assert not r["flags"] & 0x20 and len(names) == r["hi"] + 1, (r, names)
    assert next(x for x in k.values() if x["name"] == "Pattern")["flags"] & 0x20, k
    print("  ok   LENGTH in quarters to 2, then whole steps; Chance and Rate: bars")


def test_kit_and_new_players():
    """A kit's Players page is a page of four knobs like any other: the key shown's player, set to any of them at once, and
    what that player has. Echo and Harmony the same on a synth track."""
    _, msgs = run_scenario([
        sx(CMD_HELLO, 1, 0x1F, 0x00, 40),
        "wait 180",
        sx(CMD_SELECT_TRACK, 2, 0),
        "wait 100",
        sx(CMD_UI_NAV, 3, 5),
        "wait 120",
        sx(CMD_PARAM_SET, 4, 0, 4, *len14(2)),                           # fill, from off
        "wait 120",
        sx(CMD_PARAM_SET, 5, 0, 7, *len14(7)),                           # its density: 35%
        "wait 120",
        "expect page Players",
        sx(CMD_SELECT_TRACK, 6, 1),
        "wait 100",
        sx(CMD_UI_NAV, 7, 5),
        "wait 120",
        sx(CMD_PARAM_SET, 8, 1, 4, *len14(6)),                           # harmony
        "wait 120",
    ])
    knob = {(m["trk"], m["pid"]): (m["name"], m["txt"], m["hi"], bool(m["flags"] & 0x20))
            for m in msgs if m.get("msg") == MSG_PARAM_DESC and m["flags"]}
    states = [(m["trk"], m["pid"], m["txt"]) for m in msgs if m.get("msg") == MSG_PARAM_STATE]
    assert set(acks_of(msgs).values()) == {0}, acks_of(msgs)
    assert knob[0, 4] == ("Player", "off", 2, True) and knob[1, 4] == ("Player", "off", 6, True), knob
    assert knob[0, 5] == ("Every", "4 bars", 5, True) and knob[0, 6] == ("Length", "2 beats", 3, True), knob
    assert knob[0, 7] == ("Density", "60%", 20, False), knob
    assert [knob[1, k][:2] for k in (5, 6, 7)] == [("Note 1", "3rd"), ("Note 2", "5th"), ("Note 3", "off")], knob
    for st in ((0, 4, "fill"), (0, 7, "35%"), (1, 4, "harmony")):
        assert st in states, (st, states)
    print("  ok   A kit's players, Echo and Harmony: their knobs, set from a controller")


def test_app_names():
    """The Android app calls pages, tracks, engines and a kit's sounds what the firmware calls them."""
    import re
    kt = (ROOT / "clients/shared/src/commonMain/kotlin/com/gabrii/spool8/protocol/LcpConstants.kt").read_text()

    def names(path, table):
        body = re.search(r"NAMES\(%s, [^,]+,(.*?)\);" % table, (ROOT / path).read_text(), re.S).group(1)
        return re.findall(r'"([^"]*)"', body)

    def block(what):
        return re.search(r"val %s\b[^=]*=(.*?)\n    \)" % what, kt, re.S).group(1)

    app = {int(k): v for k, v in re.findall(r'(\d+) to "([^"]*)"', block("PAGE_NAMES"))}
    fw = names("app/pages.c", "PAGE_NAME")
    ch = fw.index("Chords")
    assert fw[4:6] == ["Euclid", "Grid"] and fw[-1] == "Effects" and ch == 29 and len(fw) == 42, fw   # (controller.c ctl_wire_page)
    wire = dict(enumerate(fw[:4] + fw[6:ch] + fw[ch + 1:-1])) | {38: fw[4], 41: fw[-1], 42: fw[ch], 43: fw[5]}
    assert {k: v for k, v in app.items() if k not in (39, 40)} == wire, app   # (39, 40: REC held, a step held)
    aux = re.findall(r'AUX_\w+ to "([^"]*)"', block("AUX_NAMES"))
    assert aux == names("app/pages.c", "TRACK_NAME")[8:] + ["MOD"], aux
    eng = [v for _, v in sorted((int(k), v) for k, v in re.findall(r'(\d+) to "([^"]*)"', block("ENG_NAMES")))]
    assert eng == names("app/dsp/synth.c", "EG_NAME"), eng
    kit = [n.lower() for n in re.findall(r'"([^"]*)"', block("DRUM_NAMES"))]
    assert kit == names("app/dsp/drumline.c", "DL_SOUND_NAME"), kit
    print("  ok   the app's names for pages, tracks, engines and drums are the firmware's")


def test_version():
    """The firmware's name, version, build, edition and interface number, and an app from before they could be asked for."""
    import re
    fw = (ROOT / "app/app.h").read_text()
    build, interface = (int(re.search(r"#define %s (\d+)" % n, fw).group(1)) for n in ("SPOOL_BUILD", "SPOOL_INTERFACE"))
    kt = (ROOT / "clients/shared/src/commonMain/kotlin/com/gabrii/spool8/update/Release.kt").read_text()
    assert int(re.search(r"const val NEWEST = (\d+)", kt).group(1)) == interface, "the app built here knows this firmware"
    told = lambda msgs: [m for m in msgs if m["msg"] == MSG_VERSION]
    hellos = lambda msgs: [m["raw"] for m in msgs if m["msg"] == MSG_HELLO_REPLY]
    want = dict(build=build, interface=interface, card=int("card" in HOST.name), name="SPOOL-8", version="DEV", rest=b"")

    def is_told(m, req):
        assert {k: m[k] for k in want} == want and m["req"] == req, m

    # an app from before: its HELLO's reply as it always was, byte for byte, and nothing it does not know
    old = ["wait 40", sx(CMD_HELLO, 1, 0x1F, 0x00, 50), "wait 250", sx(CMD_HELLO, 2, 0x17, 0x03, 50), "wait 100", sx(CMD_HELLO, 3), "wait 250"]
    _, msgs = run_scenario(old)
    was = [bytes([r, 1, 0, 48, 0x1F, 0x03, 8, 32, 36]) for r in (1, 2, 3)]
    assert [h[:9] for h in hellos(msgs)] == was and all(len(h) == 12 for h in hellos(msgs)) and not told(msgs), hellos(msgs)
    # one that asks: the reply has the bit and is the same otherwise
    _, new = run_scenario([*old[:1], sx(CMD_HELLO, 1, 0x1F, 0x04, 50), "wait 250", sx(CMD_VERSION, 2), "wait 40"])
    assert hellos(new)[0] == was[0][:5] + b"\x07" + hellos(msgs)[0][6:], hellos(new)
    assert len(told(new)) == 1 and not acks_of(new)
    is_told(told(new)[0], 2)
    # without a session it is answered too, and starts none
    _, msgs = run_scenario(["wait 40", sx(CMD_VERSION, 7), "wait 40", "tap PLAY", "wait 100", "tap PLAY", "wait 40"])
    assert [m["msg"] for m in msgs] == [MSG_VERSION], msgs
    is_told(msgs[0], 7)
    # the reply that had to wait has the bit if its HELLO had it
    for hi in (0x00, 0x04):
        _, msgs = run_scenario(["wait 100", sx(CMD_HELLO, 9, 0x3F, 0x00, 50), "wait 200", "usb stall", sx(CMD_GET_STATE, 11, 0x7F), "wait 100",
                                sx(CMD_HELLO, 10, 0x3F, hi, 50), "wait 40", "usb read", "wait 300"])
        late = [h for h in hellos(msgs) if h[0] == 10]
        assert [h[5] for h in late] == [0x03 | hi], (hi, late)
    # over Bluetooth, to the one that asked
    ble = lambda cmd, req, *a: "blesx " + lcp_hex(cmd, req, *a).replace(" ", "")
    _, msgs = run_scenario(["wait 1100", "ble connect", "wait 40", ble(CMD_HELLO, 1, 0x1F, 0x04, 50), "wait 250", ble(CMD_VERSION, 5), "wait 60"])
    assert hellos(msgs)[0][5] == 0x07 and len(told(msgs)) == 1, msgs
    is_told(told(msgs)[0], 5)
    print(f"  ok   Name, version, build {build}, edition and interface {interface} (0x21); an older app's HELLO_REPLY unchanged")


def test_engine_pick():
    """The track's engine (0x48): its names asked for on any page, one picked; none on an aux track."""
    pre = ["wait 100", sx(CMD_HELLO, 1, 0x7F, 1, 50), "wait 200", sx(CMD_SELECT_TRACK, 2, 1), "wait 100"]
    ask = [sx(CMD_MENU_ROW, 9, 0, 0x48, 0, 0x7F), "wait 500"]
    engines = lambda msgs: [m["eng"] for m in msgs if m.get("msg") == MSG_TRACK_INFO and m["trk"] == 1]
    names, cur = options_of(run_scenario([*pre, *ask])[1], 0x48)
    assert len(names) == len(set(names)) and len(names) >= 10 and 0 <= cur < len(names), (names, cur)
    seen = set()
    for i in (0, 11, len(names) - 1):
        _, msgs = run_scenario([*pre, sx(CMD_PARAM_SET, 8, 0x7F, 8, i, 0), "wait 400", *ask])
        assert acks_of(msgs)[8] == 0 and options_of(msgs, 0x48)[1] == i, (i, options_of(msgs, 0x48))
        seen.add(engines(msgs)[-1])
    assert len(seen) == 3, seen
    assert acks_of(run_scenario([*pre, sx(CMD_PARAM_SET, 8, 0x7F, 8, len(names), 0), "wait 200"])[1])[8] == 1
    for trk in (8, 12, 13):
        _, msgs = run_scenario([*pre, sx(CMD_SELECT_TRACK, 3, trk), "wait 100", sx(CMD_PARAM_SET, 8, 0x7F, 8, 0, 0), "wait 100", *ask])
        assert acks_of(msgs)[8] and acks_of(msgs)[9] and not any(m.get("msg") == MSG_MENU_OPTS for m in msgs), (trk, acks_of(msgs))
    print(f"  ok   The engine picked by name (0x1F row 0x48, 0x08 pid 8): {len(names)} engines")


def test_sound_pick():
    """The track's preset or kit (0x49): asked for and picked on a page whose PRESETS turns something else; none on a MIDI or an aux track."""
    hello = ["wait 100", sx(CMD_HELLO, 1, 0x7F, 1, 50), "wait 200"]
    ask = [sx(CMD_MENU_ROW, 9, 0, 0x49, 0, 0x7F), "wait 500"]
    infos = lambda msgs, t: [m for m in msgs if m.get("msg") == MSG_TRACK_INFO and m["trk"] == t]
    for trk, pages in ((1, (4, 7, 19, 16)), (0, (7, 19))):      # T2 a synth (Mix, Steps, FX, Env), T1 a kit
        lists = []
        for op in pages:
            pre = [*hello, sx(CMD_SELECT_TRACK, 2, trk), "wait 60", sx(CMD_UI_NAV, 3, op), "wait 100"]
            names, cur = options_of(run_scenario([*pre, *ask])[1], 0x49)
            lists.append(names)
            _, msgs = run_scenario([*pre, sx(CMD_PARAM_SET, 8, 0x7F, 9, 3, 0), "wait 400", *ask])
            assert acks_of(msgs)[8] == 0 and options_of(msgs, 0x49)[1] == 3, (trk, op, acks_of(msgs))
            assert infos(msgs, trk)[-1]["name"].lower() == names[3].lower(), (trk, op, infos(msgs, trk)[-1], names[3])
            sel = [m["page"] for m in msgs if m.get("msg") == MSG_TRACK_SEL]
            want = [m["page"] for m in run_scenario(pre)[1] if m.get("msg") == MSG_TRACK_SEL]
            assert sel[-1] == want[-1], (trk, op, sel, want)            # (the page stays)
        assert all(n == lists[0] for n in lists) and len(lists[0]) >= 5, lists
        over = run_scenario([*hello, sx(CMD_SELECT_TRACK, 2, trk), "wait 60", sx(CMD_PARAM_SET, 8, 0x7F, 9, len(lists[0]), 0), "wait 200"])[1]
        assert acks_of(over)[8] == 1, acks_of(over)
    midi = ["wait 100", "knob 3 engine midi", *hello[1:], sx(CMD_SELECT_TRACK, 3, 2)]
    for way in ([*hello, sx(CMD_SELECT_TRACK, 3, 8)], [*hello, sx(CMD_SELECT_TRACK, 3, 12)], [*hello, sx(CMD_SELECT_TRACK, 3, 13)], midi):
        _, msgs = run_scenario([*way, "wait 100", sx(CMD_PARAM_SET, 8, 0x7F, 9, 0, 0), "wait 100", *ask])
        assert acks_of(msgs)[8] and acks_of(msgs)[9] and not any(m.get("msg") == MSG_MENU_OPTS for m in msgs), (way, acks_of(msgs))
    print("  ok   The preset or kit picked by name on any page (0x1F row 0x49, 0x08 pid 9)")


def chunks_of(m):
    """a CHUNK message's chunks: {number: its bytes, the zeros left out}"""
    d, out = iter(m["raw"]), {}
    for lo in d:
        c, g, b = lo | next(d) << 7, next(d), bytearray(28)
        for k in range(g & 7):
            at = [k * 7 + x for x in range(7) if (mask >> x & 1 if x else (mask := next(d)) & 1)]
            for x in at:
                b[x] = next(d)
            assert at or k + 1 < g & 7, f"chunk {c}: nothing in its last group"
            for x in range(7) if g >> 3 + k & 1 and (top := next(d)) else ():
                b[k * 7 + x] |= (top >> x & 1) << 7
            assert all(b[x] for x in at), f"chunk {c}: a zero sent"
        out[c] = bytes(b)
    return out


def slot_sums(slots, ask):
    """MIRROR_INFO's sums for each eight slots: slots {slot: (chunk, its bytes as they came)}, ask WATCH's argument"""
    out = [0] * 12
    for s in range(96):
        c, b = slots.get(s, (0x1FFF, None))
        sent = 0
        for k in range(0, 28, 2) if b is not None else ():
            sent = (sent * 5535 + int.from_bytes(b[k:k + 2], "little")) % 0x7FFFF
        sent = 0x7FFFF if b is None else sent        # (nothing sent for it)
        out[s // 8] += c + sent >> (ask & 7)
    return bytes(x & 0x7F for x in out) + bytes([ask])


def test_screen_mirror():
    """The screen mirror's link (that the app's picture is the screen: tests/mirror/run.py)"""
    hello = sx(CMD_HELLO, 1, 0, 0)
    # not asked for: nothing of it, whatever happens on the screen
    _, msgs = run_scenario(["wait 40", hello, "wait 100", "tap EDIT", "wait 100", "turn K1 3", "wait 100"])
    assert [m["caps"] >> 8 & 1 for m in msgs if m["msg"] == MSG_HELLO_REPLY] == [1]
    assert not [m for m in msgs if m["msg"] in (MSG_CHUNK, MSG_MIRROR_INFO)]
    # chunk 0 is the page and its keys (mirror.h UI): sent once now, not again while it stays, again as the page turns
    _, msgs = run_scenario(["wait 40", hello, "wait 100", sx(CMD_WATCH, 2, 1), "wait 100", sx(CMD_WATCH, 3, 5, 2, 0, 0, 1, 0x7F, 0x7F),
                            "wait 300", sx(CMD_WATCH, 4, 2), "wait 40", "tap EDIT", "wait 200",
                            sx(CMD_WATCH, 5, 0), "wait 40", "tap SEQ", "wait 200", sx(CMD_WATCH, 6), "wait 40"])
    got = [m for m in msgs if m["msg"] in (MSG_CHUNK, MSG_MIRROR_INFO)]
    info = [m["raw"] for m in got if m["msg"] == MSG_MIRROR_INFO]
    ms = [sum((b & (0x0F if i == 4 else 0x7F)) << 7 * i for i, b in enumerate(d[3:8])) for d in info]
    assert [d[2] for d in info] == [96, 96, 0], info
    assert [(m["req"], m["status"]) for m in msgs if m["msg"] == MSG_ACK] == [(6, 5)], "no argument: refused"
    assert len({d[:2] for d in info}) == 1 and all(d[7] >> 4 == ("card" in HOST.name) for d in info)
    assert 400 <= ms[1] - ms[0] <= 420 and ms[2] > ms[1], ms
    at = [i for i, m in enumerate(got) if m["msg"] == MSG_MIRROR_INFO]
    first = [chunks_of(m) for m in got[at[0]:at[1]] if m["msg"] == MSG_CHUNK]
    then = [chunks_of(m) for m in got[at[1]:at[2]] if m["msg"] == MSG_CHUNK]
    assert sorted(c for m in first for c in m)[:2] == [0, 1] and all(set(m) <= {0, 1} for m in first + then), (first, then)
    assert any(0 in m and m[0] != first[0][0] for m in then), "the page turned: its chunk again (2 left the slots alone)"
    assert not [m for m in got[at[2]:] if m["msg"] == MSG_CHUNK], "ended: no more of it"
    # what was asked for and sent, a sum for each eight slots: the app sees by it that a message was lost
    now = {c: b for m in first for c, b in m.items()}
    assert info[0][8:] == slot_sums({}, 1), info
    assert info[1][8:] == slot_sums({5: (0, now[0]), 6: (1, now[1])}, 2), info
    assert info[2][8:] == slot_sums({}, 0), info
    # a slot past the last, more chunks than there are slots, a count of 0: nothing breaks, nothing comes twice
    _, msgs = run_scenario(["wait 40", hello, sx(CMD_WATCH, 2, 1), sx(CMD_WATCH, 3, 95, 127, 0, 0), sx(CMD_WATCH, 4, 127, 3, 0, 0),
                            sx(CMD_WATCH, 5, 0, 0, 0, 0), "wait 200", sx(CMD_WATCH, 6, 9), "wait 40"])
    got = [c for m in msgs if m["msg"] == MSG_CHUNK for c in chunks_of(m)]
    assert set(got) == {0} and [m["raw"][2] for m in msgs if m["msg"] == MSG_MIRROR_INFO] == [96, 96], got
    last = [m for m in msgs if m["msg"] == MSG_CHUNK][-1]
    assert [m["raw"] for m in msgs if m["msg"] == MSG_MIRROR_INFO][1][8:] == slot_sums({95: (0, chunks_of(last)[0])}, 9)
    # everything watched at once and the link gone in the middle of it: started again, nothing is watched
    _, msgs = run_scenario(["wait 40", hello, sx(CMD_WATCH, 2, 1), sx(CMD_WATCH, 3, 0, 96, 0, 0), "wait 20", "usb unplug", "wait 60", "usb plug",
                            "wait 40", sx(CMD_HELLO, 9, 0, 0), "wait 200", "tap EDIT", "wait 200"])
    back = next(i for i, m in enumerate(msgs) if m["msg"] == MSG_HELLO_REPLY and m["req"] == 9)
    assert not [m for m in msgs[back:] if m["msg"] == MSG_CHUNK]
    # and an app that did not see it go finds out as it asks for the clock: no slots, the mirror is off
    _, msgs = run_scenario(["wait 40", hello, sx(CMD_WATCH, 2, 1), "wait 40", sx(CMD_WATCH, 3, 2), "usb unplug", "wait 60", "usb plug",
                            "wait 40", sx(CMD_HELLO, 9, 0, 0), sx(CMD_WATCH, 10, 2), "wait 40", sx(CMD_WATCH, 11, 1), "wait 40"])
    assert [m["raw"][2] for m in msgs if m["msg"] == MSG_MIRROR_INFO] == [96, 96, 0, 96]
    # over USB alone, with another app linked over Bluetooth: none for that one, and none at all once the first has left
    ble = "blesx " + lcp_hex(CMD_HELLO, 1, 0, 0).replace(" ", "")
    counts = []
    for more in ([], [ble]):
        _, msgs = run_scenario(["wait 1100", "ble connect", "wait 40", hello, *more, sx(CMD_WATCH, 2, 1), sx(CMD_WATCH, 3, 0, 80, 0, 0),
                                "wait 300", sx(CMD_BYE, 4), "tap EDIT", "wait 200", "tap PLAY", "wait 1000"])
        last = max(i for i, m in enumerate(msgs) if m["msg"] == MSG_ACK and m["cmd"] == CMD_BYE)
        counts.append([sum(m["msg"] == MSG_CHUNK for m in part) for part in (msgs[:last], msgs[last:])])
    (one, after1), (two, after2) = counts            # (the other app's own start may move a message or two)
    assert one and two < one * 3 // 2 + 1 and not after1 and not after2, counts
    # the names of the Bluetooth devices are put where the list's rows have theirs: with a device known already found again
    # among new ones, the menu's rows keep their own (whichever chunk has the names: each of the first 480 watched)
    for first in range(0, 480, 96):
        _, msgs = run_scenario(["btnear Kitchen", "btnear Flip", "wait 1000", sx(CMD_HELLO, 1, 0x7F, 1), sx(CMD_WATCH, 2, 1),
                                sx(CMD_WATCH, 3, 0, 96, *len14(first)), "tap GLO", "tap SEL", "row AUDIO DEVICE", "tap SEL", "wait 1000",
                                "listgo Speaker", "tap SEL", "wait 1000", "tap SEL", "row BT AUDIO", "tap SEL", "wait 200",
                                "row AUDIO DEVICE", "tap SEL", "wait 1500"])
        head, rows = menu_state(msgs)
        assert [r["name"] for r in rows if r][1:4] == ["SPEAKER", "KITCHEN", "FLIP"], (first, head, rows)
    print("  ok   The screen mirror's link (0x20): off until asked, chunks now and on change, its clock, bad slots and chunks, unplugged")


def theme_words(at, words):
    """LCP_CMD_THEME's words from word at on, three a message (requests 60 on)"""
    out = []
    for i in range(0, len(words), 3):
        out += [sx(CMD_THEME, 60 + i, at + i, *(b for w in words[i:i + 3] for b in (w & 0x7F, w >> 7 & 0x7F, w >> 14))), "wait 5"]
    return out


def test_themes():
    """The theme slots (0x22): a theme changed from the app, seen at once, kept, dropped, read; what is refused; the calibration
    it is kept behind; the power cut in the middle. Pictures are compared whole: the screen's file, byte for byte"""
    hello = [sx(CMD_HELLO, 1, 0, 8), "wait 60"]
    keep, drop, read = (lambda k, r=50: [sx(CMD_THEME, r, 0x40 + k), "wait 40"]), [sx(CMD_THEME, 51, 0x50), "wait 40"], \
        (lambda k: [sx(CMD_THEME, 52, 0x60 + k), "wait 20"])
    pages = lambda *names: [x for n in names for x in ("tap SEQ", "wait 1500", f"shot {n}_seq.png", "tap ENV", "wait 1500", f"shot {n}_env.png")]
    look = lambda files, n: (files[f"{n}_seq.png"], files[f"{n}_env.png"])
    themes = lambda msgs: [(m["slot"], m["words"]) for m in msgs if m["msg"] == MSG_THEME]
    name = lambda w: b"".join(x.to_bytes(2, "little") for x in w[19:]).rstrip(b"\0").decode()

    # the capability is told to an app that asks for it in its HELLO: any other gets the reply it always got
    _, msgs = run_scenario(["wait 40", sx(CMD_HELLO, 1, 0, 0), "wait 60", sx(CMD_HELLO, 2), "wait 200", sx(CMD_HELLO, 3, 0x7F, 7), "wait 200", sx(CMD_HELLO, 4, 0, 8),
                            "wait 60", "usb stall", sx(CMD_GET_STATE, 11, 0x7F), "wait 100", sx(CMD_HELLO, 5, 0, 8), "wait 40", "usb read", "wait 200"])
    assert {m["req"]: m["caps"] >> 10 for m in msgs if m["msg"] == MSG_HELLO_REPLY} == {1: 0, 2: 0, 3: 0, 4: 1, 5: 1}

    # the presets as they are read, and the looks to compare with
    want = {}
    for n in range(3):
        got = {f"{x}_{p}.png": b"" for x in ("a",) for p in ("seq", "env")}
        _, msgs = run_scenario(["wait 40", *hello, *pages("a"), *read(0), *read(1), *read(2)], got, {"LOOM_THEME": str(n)})
        want[n] = look(got, "a")
    first = dict(themes(msgs))
    assert [name(first[k]) for k in range(3)] == ["tape deck", "blueprint", "b/w"], first
    assert first[2][0] == 0 and first[1][18] == 7 | 11 << 8 and len({want[0], want[1], want[2]}) == 3
    assert not [m for m in msgs if m["msg"] == MSG_ACK and m["status"]]
    blue, deck, bw = first[1], first[0], first[2]

    def shows(script, like, then=()):                # script, then the pages: as in theme like, or after the script like
        def of(script, then=()):
            got = {"a_seq.png": b"", "a_env.png": b""}
            _, msgs = run_scenario(["wait 40", *hello, *script, *pages("a"), *then], got)
            return look(got, "a"), msgs
        seen, msgs = of(script, then)
        assert seen == (want[like] if isinstance(like, int) else of(like)[0]), f"not {like}'s picture after {script}"
        return msgs

    # drawn at once (three words a message, or one), kept nowhere; b/w is the one picked
    shows(theme_words(0, blue), 1)
    msgs = shows([x for i, w in enumerate(blue) for x in theme_words(i, [w])], 1, then=read(2))
    assert themes(msgs) == [(2, bw)], "kept before it was asked to"
    # until it is dropped, the app says BYE, is unplugged, or another theme is picked
    shows([*theme_words(0, blue), *drop], 2)
    shows([*theme_words(0, blue), sx(CMD_BYE, 9), "wait 60"], 2)
    shows([*theme_words(0, blue), "usb unplug", "wait 60", "usb plug", "wait 60"], 2)
    pick = lambda *at: ["tap GLO", "tap SEL", "row THEME", *(x for n in at for x in ("turn ALGO 1", "wait 40", f"expect theme {n}")), "tap GLO"]
    shows([*theme_words(0, blue), *pick(0, 1, 2)], pick(0, 1, 2))
    # an app's HELLO again (it says it is there so), another one's BYE: the changes stay
    over_ble = lambda lines: ["blesx " + x[6:].replace(" ", "") if x.startswith("sysex ") else x for x in lines]
    ble, bye = ["wait 1100", "ble connect", "wait 40", *over_ble(hello)], over_ble([sx(CMD_BYE, 8), "wait 60"])
    shows([*theme_words(0, blue), *hello, *ble, *bye], 1)
    shows([*ble, *theme_words(0, deck), *over_ble(theme_words(0, blue)), sx(CMD_BYE, 9), "wait 60"], 1)
    shows([*ble, *over_ble(theme_words(0, blue)), "ble disconnect", "wait 60"], 2)

    # kept in the slot shown: there after a restart, the calibration with it, the other two as they were
    again = ["tap SAVE", "wait 3000", "reboot", "wait 500", *hello]
    msgs = shows(["panelput 7", *theme_words(0, blue), *keep(2), *drop, *again], 1, then=[*read(0), *read(1), *read(2), "expect panel 7"])
    assert themes(msgs) == [(0, deck), (1, blue), (2, blue)] and not any(acks_of(msgs).values()), (themes(msgs), acks_of(msgs))
    # two slots after each other, the second while the first is shown; a third time over the first
    msgs = shows([*theme_words(0, blue), *keep(2), *theme_words(0, deck), *keep(1), *again], 1, then=[*read(0), *read(1), *read(2)])
    assert themes(msgs) == [(0, deck), (1, deck), (2, blue)], themes(msgs)
    msgs = shows([*theme_words(0, blue), *keep(2), *keep(1), *theme_words(0, bw), *keep(2), *again], 2, then=[*read(0), *read(1), *read(2)])
    assert themes(msgs) == [(0, deck), (1, blue), (2, bw)], themes(msgs)
    # kept in a slot that is not shown: the one shown is drawn again, and the other when it is picked
    msgs = shows([*theme_words(0, blue), *keep(0)], 2, then=[*read(0), *read(2)])
    assert themes(msgs) == [(0, blue), (2, bw)], themes(msgs)
    shows([*theme_words(0, blue), *keep(0), *pick(0)], pick(0, 1))
    # its name, ten letters of it, where the FM-1 and the app list the themes
    ten = list(blue[:19]) + [int.from_bytes(b"paper white"[i:i + 2], "little") for i in range(0, 10, 2)]
    _, msgs = run_scenario(["wait 40", *hello, *theme_words(0, ten), *keep(1), "tap GLO", "tap GLO", "wait 100", "tap SEL", "row THEME", "wait 100", *read(1)])
    assert themes(msgs) == [(1, ten)] and name(ten) == "paper whit"

    # the flash refuses it, or the power goes in the middle: the slot and the calibration as they were, and the app is told
    msgs = shows(["panelput 7", *theme_words(0, blue), "storecut 0 fail", *keep(2), *read(2)], 1, then=["expect panel 7"])
    assert acks_of(msgs)[50] == 3 and themes(msgs) == [(2, bw)], (acks_of(msgs), themes(msgs))
    msgs = shows(["panelput 7", *theme_words(0, blue), *keep(0), *theme_words(0, deck), "storecut 0", *keep(0, 53), "storecut -1", "reboot", "wait 500", *hello], 2,
                    then=[*read(0), *read(1), "expect panel 7"])
    assert acks_of(msgs)[50] == 0 and themes(msgs) == [(0, blue), (1, blue)], themes(msgs)

    # refused, and nothing of it taken: a slot or a word that is not there, a share over 16, a letter that is none, half a word,
    # no name to keep it by, no HELLO before it
    bad = [(3, 0x43), (1, 0x63), (1, 0x58), (1, 0x18, 0, 0, 0), (1, 0x7F), (5, 0), (5, 0, 1, 2), (5, 0, 1, 2, 3, 4), (1, 0, 0, 0, 4), (1, 0, 0, 0, 0x7F),
           (1, 23, 0, 0, 0, 0, 0, 0), (1, 18, 17, 0, 0), (1, 18, 0, 0x22, 0), (1, 19, 0x1F, 0, 0), (1, 19, 0x7F, 0, 0), (1, 19, 0x41, 0, 2)]
    for want_rc, *a in [(1, *b[1:]) if b[0] == 3 else b for b in bad]:
        _, msgs = run_scenario(["wait 40", *hello, sx(CMD_THEME, 9, *a), "wait 20", *keep(1), *read(1), sx(CMD_THEME, 10), "wait 20"])
        assert acks_of(msgs)[9] == want_rc and acks_of(msgs)[10] == 5 and themes(msgs) == [(1, bw)], (a, acks_of(msgs), themes(msgs))
    _, msgs = run_scenario(["wait 40", *hello, *theme_words(19, [0] * 5), *keep(1), *read(1)])
    assert acks_of(msgs)[50] == 4 and themes(msgs) == [(1, blue)], acks_of(msgs)
    got = {"a_seq.png": b"", "a_env.png": b""}
    _, msgs = run_scenario(["wait 40", *theme_words(0, blue), *read(0), *pages("a")], got)
    assert {acks_of(msgs)[60 + i] for i in range(0, 24, 3)} == {3} and themes(msgs) == [(0, deck)] and look(got, "a") == want[2]
    print("  ok   Theme slots (0x22): drawn at once, kept over a restart, dropped with its app, read, a cut and a full flash, bad words")


def main():
    assert HOST.exists(), f"missing {HOST}: run ./build.sh --host first"
    test_silent_before_hello()
    test_t01_handshake_and_reconnect()
    test_t02_t03_t04_tracks_presets_params()
    test_t05_t08_t09_scenes_transport_mutes()
    test_armed_rec_then_play()
    test_kit_and_new_players()
    test_t06_t07_t10_meters_drums_robustness()
    test_ble_cin_path_and_edge_cases()
    test_usb_unplug_stall_and_ble_failover()
    test_pattern_clone()
    test_ui_nav_global_arp()
    test_v038_adaptations()
    test_grid_page()
    test_sequencer_step_pad_and_rec_hold()
    test_aux_tracks_and_brain_keys()
    test_step_move_engine_step_and_seq_snap_leds()
    test_drum_sound_preset_step()
    test_param_list_flag()
    test_top_encoders_and_aux_patterns_seq()
    test_clip_paste_patterns_and_undo()
    test_clip_paste_bars_and_length()
    test_clip_paste_aux()
    test_clip_paste_conductor()
    test_clip_paste_mod()
    test_clip_paste_scenes()
    test_menu_mirror()
    test_menu_values()
    test_menu_loads()
    test_picks()
    test_knob_feel()
    test_master_is_the_volume()
    test_step_menu_from_pads()
    test_length_two_again_is_one()
    test_step_length_knob()
    test_engine_pick()
    test_sound_pick()
    test_app_names()
    test_version()
    test_screen_mirror()
    test_themes()
    print("ALL LCP HOST TESTS PASSED")


if __name__ == "__main__":
    main()
