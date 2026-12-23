#!/usr/bin/env python3
"""Generate LOOM-Control-v0.9.tosc (TouchOSC v6 landscape 960x432, FM-1-mimetic display) & Pillow preview."""
import argparse
import os
import shutil
import uuid
import xml.etree.ElementTree as ET
import zlib

ROOT_DIR = os.path.dirname(os.path.abspath(__file__))
LUA_PATH = os.path.join(ROOT_DIR, "loom_control_v09.lua")
DEFAULT_OUT = os.path.join(ROOT_DIR, "LOOM-Control-v0.9.tosc")
APP_BUILD_OUT = os.path.normpath(os.path.join(ROOT_DIR, "..", "..", "app", "build", "LOOM-Control-v0.9.tosc"))

NS = uuid.UUID("a70230d6-f4c6-11f1-88cf-020000000000")


def rgb255(r, g, b):
    return (r / 255.0, g / 255.0, b / 255.0)


# Exact FM-1 default b/w theme RGBs verbatim from app/pages.c THEMES[2]
BG     = rgb255(0, 0, 0)
PANEL  = rgb255(30, 30, 34)
PANEL2 = rgb255(58, 58, 64)
LINE   = rgb255(60, 60, 66)
FAINT  = rgb255(96, 96, 102)
DIM    = rgb255(150, 150, 156)
TEXT   = rgb255(235, 235, 238)
REC    = rgb255(232, 44, 38)
WARN   = rgb255(244, 184, 52)
OK_COL = rgb255(64, 210, 145)

BW_INK = [
    rgb255(255, 92, 170),   # T1 pink
    rgb255(40, 204, 192),   # T2 teal
    rgb255(244, 200, 60),   # T3 yellow
    rgb255(104, 152, 255),  # T4 blue
    rgb255(255, 136, 64),   # T5 orange
    rgb255(40, 175, 80),    # T6 green
    rgb255(178, 136, 255),  # T7 violet
    rgb255(214, 176, 136),  # T8 tan
]

DEFAULT_R1_NAMES = ["fx I", "fx II", "pan", "level"]
DEFAULT_R2_NAMES = ["attack", "decay", "sustain", "release"]


def node_id(name: str) -> str:
    return str(uuid.uuid5(NS, "loom-control-v0.8:" + name))


def fmt_f(v: float) -> str:
    return f"{v:.6g}"


def cdata(s: str) -> str:
    return "<![CDATA[" + s.replace("]]>", "]]]]><![CDATA[>") + "]]>"


def prop_b(key: str, val: bool) -> str:
    return f'<property type="b"><key>{cdata(key)}</key><value>{1 if val else 0}</value></property>'


def prop_i(key: str, val: int) -> str:
    return f'<property type="i"><key>{cdata(key)}</key><value>{int(val)}</value></property>'


def prop_f(key: str, val: float) -> str:
    return f'<property type="f"><key>{cdata(key)}</key><value>{fmt_f(val)}</value></property>'


def prop_s(key: str, val: str) -> str:
    return f'<property type="s"><key>{cdata(key)}</key><value>{cdata(val)}</value></property>'


def prop_c(key: str, rgb, alpha: float = 1.0) -> str:
    r, g, b = rgb
    return (
        f'<property type="c"><key>{cdata(key)}</key><value>'
        f'<r>{fmt_f(r)}</r><g>{fmt_f(g)}</g><b>{fmt_f(b)}</b><a>{fmt_f(alpha)}</a>'
        f'</value></property>'
    )


def prop_r(key: str, x: int, y: int, w: int, h: int) -> str:
    return (
        f'<property type="r"><key>{cdata(key)}</key><value>'
        f'<x>{x}</x><y>{y}</y><w>{w}</w><h>{h}</h>'
        f'</value></property>'
    )


def val_entry(key: str, default: str) -> str:
    return (
        f'<value><key>{cdata(key)}</key><locked>0</locked>'
        f'<lockedDefaultCurrent>0</lockedDefaultCurrent>'
        f'<default>{cdata(default)}</default><defaultPull>0</defaultPull></value>'
    )


def make_box(name, x, y, w, h, color, radius=6, visible=True, outline=False):
    props = [
        prop_b("background", True),
        prop_c("color", color),
        prop_f("cornerRadius", radius),
        prop_r("frame", x, y, w, h),
        prop_b("grabFocus", False),
        prop_b("interactive", False),
        prop_b("locked", False),
        prop_s("name", name),
        prop_i("orientation", 0),
        prop_b("outline", outline),
        prop_i("outlineStyle", 0),
        prop_i("pointerPriority", 0),
        prop_i("shape", 1),
        prop_b("visible", visible),
    ]
    return (
        f'<node ID="{node_id(name)}" type="BOX">'
        f'<properties>{"".join(props)}</properties>'
        f'<values>{val_entry("touch", "false")}</values>'
        f'</node>'
    )


def make_label(name, x, y, w, h, text, size=14, color=TEXT, align_h=1, align_v=2, font=0, visible=True):
    # align_h: 1=left, 2=center, 3=right; align_v: 1=top, 2=center, 3=bottom; font: 0=sans, 1=mono
    props = [
        prop_b("background", False),
        prop_c("color", color),
        prop_f("cornerRadius", 4),
        prop_i("font", font),
        prop_r("frame", x, y, w, h),
        prop_b("grabFocus", False),
        prop_b("interactive", False),
        prop_b("locked", False),
        prop_s("name", name),
        prop_i("orientation", 0),
        prop_b("outline", False),
        prop_i("outlineStyle", 0),
        prop_i("pointerPriority", 0),
        prop_i("textAlignH", align_h),
        prop_i("textAlignV", align_v),
        prop_b("textClip", True),
        prop_c("textColor", color),
        prop_i("textLength", 256),
        prop_i("textSize", size),
        prop_b("visible", visible),
    ]
    return (
        f'<node ID="{node_id(name)}" type="LABEL">'
        f'<properties>{"".join(props)}</properties>'
        f'<values>{val_entry("text", text)}{val_entry("touch", "false")}</values>'
        f'</node>'
    )


def build_xml(lua_script: str) -> bytes:
    children = []

    # ------------------------------------------------------------------
    # Top Header Bar (y = 8..46) — mirrors FM-1 screen header
    # ------------------------------------------------------------------
    children.append(make_box("hdr_trk_pill", 16, 10, 52, 30, BW_INK[0], radius=12))
    children.append(make_label("hdr_trk_txt", 16, 10, 52, 30, "T1", size=16, color=BG, align_h=2, font=0))

    children.append(make_box("hdr_page_box", 76, 10, 138, 30, PANEL, radius=6, outline=True))
    children.append(make_label("hdr_page_txt", 80, 10, 130, 30, "Envelope", size=15, color=TEXT, align_h=2, font=0))

    children.append(make_label("hdr_sound", 226, 10, 210, 30, "kit", size=17, color=TEXT, align_h=1, font=0))
    children.append(make_label("hdr_eng", 438, 12, 82, 26, "kit", size=13, color=DIM, align_h=1, font=1))

    # Compact non-interactive status pills (Mode, Sustain, Rec, Play)
    children.append(make_box("hdr_mode", 528, 13, 68, 24, PANEL, radius=5))
    children.append(make_label("hdr_mode_txt", 528, 13, 68, 24, "SCNS A", size=11, color=DIM, align_h=2, font=1))

    children.append(make_box("hdr_sus", 602, 13, 46, 24, PANEL, radius=5))
    children.append(make_label("hdr_sus_txt", 602, 13, 46, 24, "SUS", size=11, color=FAINT, align_h=2, font=1))

    children.append(make_box("hdr_rec", 654, 13, 48, 24, PANEL, radius=5))
    children.append(make_label("hdr_rec_txt", 654, 13, 48, 24, "REC", size=11, color=FAINT, align_h=2, font=1))

    children.append(make_box("hdr_play", 708, 13, 38, 24, PANEL, radius=5))
    children.append(make_label("hdr_play_txt", 708, 13, 38, 24, "▶", size=12, color=FAINT, align_h=2, font=0))

    children.append(make_label("hdr_scene", 752, 10, 96, 30, "S1", size=16, color=DIM, align_h=3, font=0))
    children.append(make_label("hdr_bpm", 852, 10, 74, 30, "120.0", size=17, color=TEXT, align_h=3, font=1))
    children.append(make_box("hdr_link", 934, 20, 10, 10, WARN, radius=5))

    # ------------------------------------------------------------------
    # Left Track Column (x = 16..268, y = 54..418) — mirrors FM-1 Home/Arrange
    # ------------------------------------------------------------------
    children.append(make_box("trk_panel", 16, 54, 252, 364, PANEL, radius=10))
    for t in range(1, 9):
        y = 62 + (t - 1) * 44
        ink = BW_INK[t - 1]
        children.append(make_box(f"trk_row{t}", 22, y, 240, 40, PANEL2 if t == 1 else PANEL, radius=6))
        children.append(make_box(f"trk_mbar{t}", 27, y + 7, 4, 26, ink, radius=2, visible=False))
        children.append(make_label(f"trk_num{t}", 35, y + 4, 22, 32, str(t), size=16, color=TEXT if t == 1 else DIM, align_h=2, font=0))
        children.append(make_label(f"trk_pat{t}", 59, y + 4, 50, 32, "P1", size=15, color=ink, align_h=1, font=0))
        children.append(make_label(f"trk_name{t}", 112, y + 4, 104, 18, "kit" if t == 1 else f"T{t}", size=12, color=TEXT if t == 1 else DIM, align_h=1, font=0))
        children.append(make_box(f"trk_mbg{t}", 112, y + 26, 104, 6, PANEL2, radius=3))
        children.append(make_box(f"trk_mfill{t}", 112, y + 26, 4, 6, ink, radius=3, visible=False))
        children.append(make_label(f"trk_st{t}", 218, y + 4, 40, 32, "", size=10, color=DIM, align_h=3, font=1))

    # ------------------------------------------------------------------
    # Right 2x4 Knob Area (x = 282..944, y = 54..418) — mirrors APC 2x4 & FM-1 knob strips
    # ------------------------------------------------------------------
    # Row 1 (K1-K4): FX > Sends
    children.append(make_label("r1_title", 286, 54, 440, 20, "FX > Sends", size=13, color=DIM, align_h=1, font=0))
    children.append(make_label("r1_crumb", 730, 54, 210, 20, "K1–K4", size=11, color=FAINT, align_h=3, font=1))
    children.append(make_box("r1_panel", 282, 78, 662, 142, PANEL, radius=10))
    for i in range(1, 4):
        children.append(make_box(f"r1_div{i}", 282 + i * 165, 96, 1, 106, LINE, radius=0))

    for k in range(1, 5):
        cx = 282 + (k - 1) * 165
        children.append(make_label(f"p_name{k}", cx + 8, 92, 149, 24, DEFAULT_R1_NAMES[k - 1], size=16, color=DIM, align_h=2, font=0))
        children.append(make_label(f"p_val{k}", cx + 6, 122, 153, 52, "—", size=30, color=TEXT, align_h=2, font=0))
        children.append(make_box(f"p_barbg{k}", cx + 18, 188, 129, 12, PANEL2, radius=6))
        children.append(make_box(f"p_bar{k}", cx + 18, 188, 6, 12, BW_INK[0], radius=6, visible=False))
        children.append(make_box(f"p_live{k}", cx + 18, 185, 8, 18, REC, radius=4, visible=False))

    # Row 2 (K5-K8): Screen-mirrored (defaults to ENV > Envelope; Shift = Filter)
    children.append(make_label("r2_title", 286, 232, 460, 20, "ENV > Envelope", size=13, color=DIM, align_h=1, font=0))
    children.append(make_label("r2_crumb", 750, 232, 190, 20, "K5–K8", size=11, color=FAINT, align_h=3, font=1))
    children.append(make_box("r2_panel", 282, 256, 662, 142, PANEL, radius=10))
    for i in range(1, 4):
        children.append(make_box(f"r2_div{i}", 282 + i * 165, 274, 1, 106, LINE, radius=0))

    for k in range(5, 9):
        cx = 282 + (k - 5) * 165
        children.append(make_label(f"p_name{k}", cx + 8, 270, 149, 24, DEFAULT_R2_NAMES[k - 5], size=16, color=DIM, align_h=2, font=0))
        children.append(make_label(f"p_val{k}", cx + 6, 300, 153, 52, "—", size=30, color=TEXT, align_h=2, font=0))
        children.append(make_box(f"p_barbg{k}", cx + 18, 366, 129, 12, PANEL2, radius=6))
        children.append(make_box(f"p_bar{k}", cx + 18, 366, 6, 12, BW_INK[0], radius=6, visible=False))
        children.append(make_box(f"p_live{k}", cx + 18, 363, 8, 18, REC, radius=4, visible=False))

    # Subtle bottom context line
    children.append(make_label("footer_status", 286, 404, 658, 20, "Linking with FM-1...", size=11, color=DIM, align_h=1, font=1))

    comments = (
        "LOOM / CONTROL v0.8 — Pure display companion mirroring FM-1 themes, Home track list "
        "and 2x4 APC Key 25 MK2 encoders (FX Sends + screen-mirrored Row 2 + Shift Filter/LFO), "
        "pattern arrows, held-drum 16-step sequencer and local latching Sustain. Pure Lua 5.1."
    )
    root_props = [
        prop_b("background", True),
        prop_c("color", BG),
        prop_f("cornerRadius", 1),
        prop_r("frame", 0, 0, 960, 432),
        prop_b("grabFocus", False),
        prop_b("interactive", False),
        prop_b("locked", False),
        prop_b("metaActive", True),
        prop_s("metaComments", comments),
        prop_s("metaCreator", "LOOM Control v0.8"),
        prop_i("orientation", 0),
        prop_b("outline", False),
        prop_i("outlineStyle", 0),
        prop_i("pointerPriority", 0),
        prop_s("script", lua_script),
        prop_i("shape", 1),
        prop_b("visible", True),
    ]
    xml = (
        "<?xml version='1.0' encoding='UTF-8'?>\n"
        f'<lexml version="6">'
        f'<node ID="{node_id("root")}" type="GROUP"><includes/>'
        f'<properties>{"".join(root_props)}</properties>'
        f'<values>{val_entry("touch", "false")}</values>'
        f'<children>{"".join(children)}</children>'
        f'</node></lexml>'
    )
    ET.fromstring(xml.encode("utf-8"))
    return xml.encode("utf-8")


def render_preview(xml_bytes: bytes, png_path: str, sample_linked: bool = True):
    from PIL import Image, ImageDraw, ImageFont

    root = ET.fromstring(xml_bytes).find("node")

    def get_props(el):
        out = {}
        for p in el.findall("./properties/property"):
            k = p.findtext("key")
            t = p.attrib.get("type")
            v = p.find("value")
            if t == "b":
                out[k] = (v.text == "1")
            elif t == "i":
                out[k] = int(v.text)
            elif t == "f":
                out[k] = float(v.text)
            elif t == "s":
                out[k] = v.text or ""
            elif t == "c":
                out[k] = (
                    int(round(float(v.findtext("r")) * 255)),
                    int(round(float(v.findtext("g")) * 255)),
                    int(round(float(v.findtext("b")) * 255)),
                )
            elif t == "r":
                out[k] = (int(v.findtext("x")), int(v.findtext("y")), int(v.findtext("w")), int(v.findtext("h")))
        vals = {}
        for ve in el.findall("./values/value"):
            vals[ve.findtext("key")] = ve.findtext("default") or ""
        return out, vals

    def load_font(size, mono=False, bold=False):
        if mono:
            candidates = ["/System/Library/Fonts/Menlo.ttc", "/System/Library/Fonts/SFNSMono.ttf"]
        elif bold:
            candidates = ["/System/Library/Fonts/SFNS.ttf", "/System/Library/Fonts/HelveticaNeue.ttc"]
        else:
            candidates = ["/System/Library/Fonts/SFNS.ttf", "/System/Library/Fonts/HelveticaNeue.ttc"]
        for p in candidates:
            if os.path.exists(p):
                try:
                    return ImageFont.truetype(p, size)
                except Exception:
                    pass
        return ImageFont.load_default()

    ov_map = {}
    if sample_linked:
        t2 = (40, 204, 192)
        white = (235, 235, 238)
        dim = (150, 150, 156)
        panel = (30, 30, 34)
        panel2 = (58, 58, 64)
        rec = (232, 44, 38)
        ov_map = {
            "hdr_trk_pill": {"color": t2},
            "hdr_trk_txt": {"text": "T2"},
            "hdr_page_txt": {"text": "Envelope"},
            "hdr_sound": {"text": "warm bass *"},
            "hdr_eng": {"text": "knit"},
            "hdr_mode_txt": {"text": "SCNS A"},
            "hdr_sus": {"color": white},
            "hdr_sus_txt": {"textColor": (0, 0, 0)},
            "hdr_rec": {"color": rec},
            "hdr_rec_txt": {"textColor": white},
            "hdr_play": {"color": panel2},
            "hdr_play_txt": {"textColor": white},
            "hdr_scene": {"text": "S1→4", "textColor": white},
            "hdr_bpm": {"text": "126.0"},
            "hdr_link": {"color": (64, 210, 145)},
            "trk_row1": {"color": panel}, "trk_row2": {"color": panel2},
            "trk_mbg2": {"color": (0, 0, 0)},
            "trk_num1": {"textColor": dim}, "trk_num2": {"textColor": white},
            "trk_pat1": {"text": "P1"}, "trk_pat2": {"text": "P2→3"}, "trk_pat3": {"text": "P1"},
            "trk_pat4": {"text": "P4"}, "trk_pat5": {"text": "P2"}, "trk_pat6": {"text": "P1"},
            "trk_pat7": {"text": "P3"}, "trk_pat8": {"text": "P1"},
            "trk_name1": {"text": "808 kit"}, "trk_name2": {"text": "warm bass", "textColor": white},
            "trk_name3": {"text": "bell pad"}, "trk_name4": {"text": "acid 303"},
            "trk_name5": {"text": "chord stab"}, "trk_name6": {"text": "pluck"},
            "trk_name7": {"text": "break"}, "trk_name8": {"text": "ext synth"},
            "trk_st4": {"text": "mute"}, "trk_st5": {"text": "MIX", "textColor": rec},
            "trk_mbar1": {"visible": True}, "trk_mbar2": {"visible": True}, "trk_mbar3": {"visible": True},
            "trk_mfill1": {"visible": True, "w": 84}, "trk_mfill2": {"visible": True, "w": 70},
            "trk_mfill3": {"visible": True, "w": 46}, "trk_mfill6": {"visible": True, "w": 56},
            "footer_status": {"text": "T2 knit  >  P2  >  S1"},
        }
        demo_knobs = [
            ("fx I", "24%", 31, 127, False, False),
            ("fx II", "12%", 15, 127, False, False),
            ("pan", "+14", 78, 127, True, False),
            ("level", "0 dB", 100, 127, False, False),
            ("attack", "1 ms", 4, 159, False, False),
            ("decay", "331 ms", 72, 159, False, True),
            ("sustain", "87%", 110, 127, False, False),
            ("release", "18 ms", 24, 159, False, False),
        ]
        for k, (nm, txt, val, hi, bip, live) in enumerate(demo_knobs, 1):
            col_i = (k - 1) if k <= 4 else (k - 5)
            bx = 282 + col_i * 165 + 18
            ov_map[f"p_name{k}"] = {"text": nm}
            ov_map[f"p_val{k}"] = {"text": txt, "textColor": rec if live else white}
            if bip:
                ov_map[f"p_bar{k}"] = {"visible": True, "x": bx + 64, "w": 18, "color": t2}
            else:
                ov_map[f"p_bar{k}"] = {"visible": True, "w": max(6, int(round(129 * val / hi))), "color": t2}
            if live:
                ov_map[f"p_live{k}"] = {"visible": True, "x": bx + 42}

    rp, _ = get_props(root)
    _, _, W, H = rp["frame"]
    img = Image.new("RGB", (W, H), rp["color"])
    draw = ImageDraw.Draw(img)

    for child in root.find("children"):
        p, vals = get_props(child)
        nm = p.get("name", "")
        ov = ov_map.get(nm, {})
        if not ov.get("visible", p.get("visible", True)):
            continue
        x, y, w, h = p["frame"]
        x = ov.get("x", x)
        w = ov.get("w", w)
        col = ov.get("color", p.get("color", (255, 255, 255)))
        t = child.attrib.get("type")
        rad = int(round(p.get("cornerRadius", 0)))
        if t == "BOX":
            outline_col = (60, 60, 66) if p.get("outline") else None
            if rad <= 0 or w <= 2:
                draw.rectangle([x, y, x + w, y + h], fill=col)
            else:
                draw.rounded_rectangle([x, y, x + w, y + h], radius=min(rad, h // 2, w // 2), fill=col, outline=outline_col, width=1 if outline_col else 0)
        elif t == "LABEL":
            txt = ov.get("text", vals.get("text", ""))
            tcol = ov.get("textColor", p.get("textColor", col))
            fnt = load_font(p.get("textSize", 12), mono=(p.get("font", 0) == 1), bold=nm.startswith("p_val"))
            bbox = draw.textbbox((0, 0), txt, font=fnt)
            tw, th = bbox[2] - bbox[0], bbox[3] - bbox[1]
            ah = p.get("textAlignH", 1)
            av = p.get("textAlignV", 2)
            tx = x if ah == 1 else (x + (w - tw) // 2 if ah == 2 else x + w - tw)
            ty = y if av == 1 else (y + (h - th) // 2 - bbox[1] if av == 2 else y + h - th - bbox[1])
            draw.text((tx, ty), txt, fill=tcol, font=fnt)

    img.save(png_path)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("-o", "--out", default=DEFAULT_OUT, help="Output .tosc path")
    ap.add_argument("--also-app-build", action="store_true", help="Also copy to app/build/LOOM-Control-v0.9.tosc")
    ap.add_argument("--preview", default="", help="Render linked-state PNG preview to path")
    args = ap.parse_args()

    with open(LUA_PATH, "r", encoding="utf-8") as f:
        lua_script = f.read()

    xml_bytes = build_xml(lua_script)
    compressed = zlib.compress(xml_bytes, level=9)

    os.makedirs(os.path.dirname(os.path.abspath(args.out)), exist_ok=True)
    with open(args.out, "wb") as f:
        f.write(compressed)
    print(f"Wrote {args.out} ({len(compressed)} B compressed, {len(xml_bytes)} B XML, {len(lua_script)} B Lua)")

    if args.also_app_build and os.path.isdir(os.path.dirname(APP_BUILD_OUT)):
        shutil.copy2(args.out, APP_BUILD_OUT)
        print(f"Copied to {APP_BUILD_OUT}")

    if args.preview:
        render_preview(xml_bytes, args.preview, sample_linked=True)
        print(f"Rendered preview {args.preview}")


if __name__ == "__main__":
    main()
