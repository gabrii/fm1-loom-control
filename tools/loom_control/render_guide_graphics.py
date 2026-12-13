#!/usr/bin/env python3
"""Render studio-grade hardware mockup diagrams for LOOM-Control v0.9 (APC Key 25 MK2 + M-VAVE FM-1 + TouchOSC)."""
import math
import os
import shutil
import sys
from PIL import Image, ImageDraw, ImageFilter, ImageFont

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
FONT_DIR = os.path.join(ROOT, "base", "assets", "fonts")
F_MED = os.path.join(FONT_DIR, "BarlowSemiCondensed-Medium.ttf")
F_SB  = os.path.join(FONT_DIR, "BarlowSemiCondensed-SemiBold.ttf")
F_BD  = os.path.join(FONT_DIR, "BarlowSemiCondensed-Bold.ttf")

# Exact FM-1 b/w theme RGBs
BG      = (10, 10, 13)
CHASSIS = (24, 24, 28)
PANEL   = (34, 34, 40)
PANEL2  = (54, 54, 62)
LINE    = (68, 68, 76)
FAINT   = (104, 104, 114)
DIM     = (162, 162, 172)
TEXT    = (240, 240, 244)
WHITE   = (255, 255, 255)
RED     = (238, 48, 42)
GREEN   = (34, 224, 96)
AMBER   = (244, 184, 52)
CYAN    = (40, 204, 192)
AKAI_RD = (210, 38, 42)

TRK_RGB = [
    (255, 92, 170),   # T1 pink
    (40, 204, 192),   # T2 teal
    (244, 200, 60),   # T3 yellow
    (104, 152, 255),  # T4 blue
    (255, 136, 64),   # T5 orange
    (110, 216, 110),  # T6 green
    (178, 136, 255),  # T7 violet
    (214, 176, 136),  # T8 tan
]

DRUM_RGB = [
    (255, 42, 42),    # 1 Kick
    (255, 108, 28),   # 2 Snare
    (255, 232, 32),   # 3 CHat
    (255, 246, 118),  # 4 OHat
    (255, 86, 152),   # 5 Clap
    (36, 186, 255),   # 6 Tom 1
    (52, 104, 255),   # 7 Tom 2
    (152, 96, 255),   # 8 Perc 1
    (246, 94, 255),   # 9 Perc 2
    (44, 232, 76),    # 10 Perc 3
    (96, 244, 158),   # 11 Perc 4
]
DRUM_SHORT = ["KCK", "SNR", "CH", "OH", "CLP", "TM1", "TM2", "P1", "P2", "P3", "P4"]


def font(size, weight="sb"):
    path = F_BD if weight == "bd" else (F_MED if weight == "md" else F_SB)
    return ImageFont.truetype(path, size)


def scale_rgb(c, s):
    return (max(0, min(255, int(c[0] * s))), max(0, min(255, int(c[1] * s))), max(0, min(255, int(c[2] * s))))


def mix_rgb(a, b, t):
    return (int(a[0] * (1 - t) + b[0] * t), int(a[1] * (1 - t) + b[1] * t), int(a[2] * (1 - t) + b[2] * t))


def text_c(draw, cx, cy, txt, fnt, fill):
    bb = draw.textbbox((0, 0), txt, font=fnt)
    tw, th = bb[2] - bb[0], bb[3] - bb[1]
    draw.text((cx - tw // 2, cy - th // 2 - bb[1]), txt, font=fnt, fill=fill)


def draw_glow_pad(img, draw, x, y, w, h, rgb, brightness=1.0, label="", sub="", blink=False, outline=None, radius=6):
    """Draw an APC RGB pad with realistic LED luminance and optional blink badge."""
    if brightness <= 0.01:
        fill = (32, 32, 38)
        bdr = outline or (52, 52, 60)
    else:
        base = (24, 24, 30)
        fill = mix_rgb(base, rgb, min(1.0, brightness))
        bdr = outline or mix_rgb(fill, WHITE, 0.25 if brightness >= 0.8 else 0.05)
        if brightness >= 0.75:
            glow = Image.new("RGBA", img.size, (0, 0, 0, 0))
            gd = ImageDraw.Draw(glow)
            gd.rounded_rectangle([x - 3, y - 3, x + w + 3, y + h + 3], radius=radius + 3, fill=(*rgb, 75))
            glow = glow.filter(ImageFilter.GaussianBlur(5))
            img.paste(Image.alpha_composite(img.convert("RGBA"), glow).convert("RGB"))
            draw = ImageDraw.Draw(img)

    draw.rounded_rectangle([x, y, x + w, y + h], radius=radius, fill=fill, outline=bdr, width=2 if blink else 1)
    if blink:
        # Dashed inner ring / pulse corners to indicate blinking pad
        draw.rounded_rectangle([x + 3, y + 3, x + w - 3, y + h - 3], radius=max(2, radius - 2), outline=WHITE, width=1)

    if label:
        lum = 0.299 * fill[0] + 0.587 * fill[1] + 0.114 * fill[2]
        tcol = (14, 14, 18) if lum > 145 else TEXT
        if sub:
            text_c(draw, x + w // 2, y + h // 2 - 7, label, font(13, "bd"), tcol)
            text_c(draw, x + w // 2, y + h // 2 + 8, sub, font(10, "md"), tcol if lum > 145 else DIM)
        else:
            text_c(draw, x + w // 2, y + h // 2, label, font(13, "bd"), tcol)
    return draw


def draw_knob(draw, cx, cy, r, title, shift_lbl, angle_deg=-40, accent=CYAN):
    draw.ellipse([cx - r - 3, cy - r - 3, cx + r + 3, cy + r + 3], fill=(16, 16, 20), outline=LINE, width=1)
    draw.ellipse([cx - r, cy - r, cx + r, cy + r], fill=(42, 42, 50), outline=(92, 92, 104), width=2)
    draw.ellipse([cx - r + 6, cy - r + 6, cx + r - 6, cy + r - 6], fill=(28, 28, 34))
    rad = math.radians(angle_deg - 90)
    x2 = cx + int((r - 5) * math.cos(rad))
    y2 = cy + int((r - 5) * math.sin(rad))
    draw.line([cx, cy, x2, y2], fill=accent, width=3)
    text_c(draw, cx, cy + r + 13, title, font(12, "bd"), TEXT)
    if shift_lbl:
        text_c(draw, cx, cy + r + 27, "S: " + shift_lbl, font(10, "md"), DIM)


def draw_soft_btn(img, draw, x, y, w, h, label, led_rgb=None, blink=False, circle=False):
    if led_rgb:
        glow = Image.new("RGBA", img.size, (0, 0, 0, 0))
        gd = ImageDraw.Draw(glow)
        if circle:
            gd.ellipse([x - 3, y - 3, x + w + 3, y + h + 3], fill=(*led_rgb, 80))
        else:
            gd.rounded_rectangle([x - 3, y - 3, x + w + 3, y + h + 3], radius=6, fill=(*led_rgb, 80))
        glow = glow.filter(ImageFilter.GaussianBlur(4))
        img.paste(Image.alpha_composite(img.convert("RGBA"), glow).convert("RGB"))
        draw = ImageDraw.Draw(img)
    fill = mix_rgb((36, 36, 44), led_rgb, 0.78) if led_rgb else (38, 38, 46)
    bdr = led_rgb if led_rgb else (78, 78, 88)
    if circle:
        draw.ellipse([x, y, x + w, y + h], fill=fill, outline=bdr, width=2 if blink else 1)
    else:
        draw.rounded_rectangle([x, y, x + w, y + h], radius=5, fill=fill, outline=bdr, width=2 if blink else 1)
    lum = 0.299 * fill[0] + 0.587 * fill[1] + 0.114 * fill[2]
    tcol = (14, 14, 18) if lum > 140 else TEXT
    if label:
        text_c(draw, x + w // 2, y + h // 2, label, font(11, "bd"), tcol)
    return draw


def draw_piano_25(draw, x0, y0, kw, kh, highlight_keys=None):
    """Draw 25-key piano (C3..C5: 15 white keys, 10 black keys)."""
    highlight_keys = highlight_keys or {}
    white_semi = [0, 2, 4, 5, 7, 9, 11, 12, 14, 16, 17, 19, 21, 23, 24]
    black_pos  = [(0, 1), (1, 3), (3, 6), (4, 8), (5, 10), (7, 13), (8, 15), (10, 18), (11, 20), (12, 22)]
    for idx, semi in enumerate(white_semi):
        kx = x0 + idx * kw
        hi = highlight_keys.get(semi)
        fill = hi if hi else (232, 232, 236)
        draw.rounded_rectangle([kx + 1, y0, kx + kw - 1, y0 + kh], radius=4, fill=fill, outline=(90, 90, 100), width=1)
        if semi in (0, 12, 24):
            oct_n = 3 + semi // 12
            text_c(draw, kx + kw // 2, y0 + kh - 14, f"C{oct_n}", font(11, "bd"), (40, 40, 48))
    bw, bh = int(kw * 0.62), int(kh * 0.60)
    for w_idx, semi in black_pos:
        bx = x0 + (w_idx + 1) * kw - bw // 2
        hi = highlight_keys.get(semi)
        fill = hi if hi else (22, 22, 26)
        draw.rounded_rectangle([bx, y0, bx + bw, y0 + bh], radius=3, fill=fill, outline=(60, 60, 70), width=1)


# =============================================================================
# GRAPHIC 1: Akai APC Key 25 MK2 Complete Control Map (1680 x 960)
# =============================================================================
def render_apc_map(out_path):
    W, H = 1680, 960
    img = Image.new("RGB", (W, H), BG)
    draw = ImageDraw.Draw(img)

    # Header
    draw.text((40, 24), "LOOM / CONTROL v0.9  —  Akai APC Key 25 MK2 Hardware Map", font=font(28, "bd"), fill=TEXT)
    draw.text((40, 60), "Every pad, soft key, knob, and piano key mapped to LOOM-8 v0.30 over BLE MIDI (LCP v1)", font=font(16, "md"), fill=DIM)

    # APC Chassis
    cx0, cy0, cw, ch = 40, 104, 1600, 760
    draw.rounded_rectangle([cx0, cy0, cx0 + cw, cy0 + ch], radius=18, fill=CHASSIS, outline=LINE, width=2)
    draw.rounded_rectangle([cx0, cy0 + 20, cx0 + 7, cy0 + ch - 20], radius=3, fill=AKAI_RD)
    draw.rounded_rectangle([cx0 + cw - 7, cy0 + 20, cx0 + cw, cy0 + ch - 20], radius=3, fill=AKAI_RD)
    draw.text((cx0 + 28, cy0 + 18), "AKAI PROFESSIONAL  ·  APC KEY 25 mk2", font=font(14, "bd"), fill=FAINT)

    # --- Left Transport & Octave Column ---
    lx = cx0 + 30
    draw.rounded_rectangle([lx - 8, cy0 + 50, lx + 218, cy0 + 492], radius=10, fill=(28, 28, 34), outline=(50, 50, 58), width=1)
    draw.text((lx + 4, cy0 + 58), "TRANSPORT & KEYS", font=font(12, "bd"), fill=DIM)

    left_btns = [
        (cy0 + 92,  "OCT -",   "OCT +",   None, None, "Auto-scrolls FM-1 octave when", "playing outside FM-1's visible range"),
        (cy0 + 194, "SUSTAIN", "CC 64",   WHITE, None, "1 click = arm/hold notes", "1 click = release & disarm (2x re-arm)"),
        (cy0 + 296, "PLAY 91", "REC 93",  WHITE, RED,  "PLAY: toggle transport (Shift: cont)", "REC: instant REC + PLAY shortcut!"),
        (cy0 + 398, "SHIFT",   "Note 98", AMBER, None, "Knobs -> LFO (top) & Filter (bot)", "Arrows -> SEL / VIEW / HOME anytime"),
    ]
    for by, b1, b2, c1, c2, d1, d2 in left_btns:
        draw = draw_soft_btn(img, draw, lx + 4, by, 92, 34, b1, led_rgb=c1)
        if b2 and not b2.startswith("CC") and not b2.startswith("Note"):
            draw = draw_soft_btn(img, draw, lx + 108, by, 92, 34, b2, led_rgb=c2)
        else:
            draw.rounded_rectangle([lx + 108, by, lx + 200, by + 34], radius=5, fill=(22, 22, 28), outline=(48, 48, 56))
            text_c(draw, lx + 154, by + 17, b2, font(11, "md"), FAINT)
        draw.text((lx + 4, by + 42), d1, font=font(12, "sb"), fill=TEXT)
        draw.text((lx + 4, by + 58), d2, font=font(11, "md"), fill=DIM)

    # --- Center 8x5 RGB Pad Matrix ---
    gx0, gy0 = cx0 + 272, cy0 + 54
    pw, ph, gap = 74, 54, 8
    draw.text((gx0, gy0 - 22), "8 × 5 RGB PAD MATRIX  (Scenes / Drums  ·  Meters / Drum Seq / Patterns  ·  T1–T8)", font=font(12, "bd"), fill=DIM)

    # Rows 0-1: Scenes demo with all states
    scene_cells = [
        (0, 0, WHITE, 1.0,  "S1", "ACT",  False),
        (0, 1, WHITE, 0.45, "S2", "USED", False),
        (0, 2, WHITE, 1.0,  "S3", "CUE",  True),
        (0, 3, GREEN, 1.0,  "S4", "NEW?", False),
        (0, 4, RED,   1.0,  "S5", "DEL?", False),
    ]
    sc_map = {(r, c): (col, br, l, s, bl) for r, c, col, br, l, s, bl in scene_cells}
    for r in range(2):
        for c in range(8):
            px, py = gx0 + c * (pw + gap), gy0 + r * (ph + gap)
            if (r, c) in sc_map:
                col, br, l, s, bl = sc_map[(r, c)]
                draw = draw_glow_pad(img, draw, px, py, pw, ph, col, br, l, s, blink=bl)
            else:
                draw = draw_glow_pad(img, draw, px, py, pw, ph, WHITE, 0.14, f"S{r*8+c+1}", "empty")

    # Rows 2-3: Mixed Meters + Red Muted + Row 4 Pattern indicator
    meter_hi = [0.8, 0.5, 0.0, 0.0, 0.0, 0.4, 0.0, 0.0]
    meter_md = [1.0, 0.9, 0.6, 0.0, 0.0, 0.8, 0.3, 0.0]
    for c in range(8):
        px = gx0 + c * (pw + gap)
        py2 = gy0 + 2 * (ph + gap)
        py3 = gy0 + 3 * (ph + gap)
        if c == 4:  # T5 muted -> red meter pads!
            draw = draw_glow_pad(img, draw, px, py2, pw, ph, RED, 0.45, "MUTE", "red")
            draw = draw_glow_pad(img, draw, px, py3, pw, ph, RED, 0.45, "MUTE", "red")
        else:
            draw = draw_glow_pad(img, draw, px, py2, pw, ph, TRK_RGB[c], meter_hi[c], "MTR" if meter_hi[c] > 0 else "")
            draw = draw_glow_pad(img, draw, px, py3, pw, ph, TRK_RGB[c], meter_md[c], "MTR" if meter_md[c] > 0 else "")

    # Row 4 (bottom pad row): Tracks T1..T8 in exact FM-1 b/w inks
    for c in range(8):
        px = gx0 + c * (pw + gap)
        py = gy0 + 4 * (ph + gap)
        br = 1.0 if c == 1 else (0.15 if c == 4 else 0.45)
        draw = draw_glow_pad(img, draw, px, py, pw, ph, TRK_RGB[c], br, f"T{c+1}", "SEL" if c == 1 else ("MUTE" if c == 4 else ""))

    # Bottom Soft-Key Row (Notes 64..71)
    by_row = gy0 + 5 * (ph + gap) + 12
    bot_defs = [
        ("UP 64", "Preset -", None, False),
        ("DN 65", "Preset +", None, False),
        ("< 66",  "Pg-/SEL",  WHITE, False),
        ("> 67",  "Pg+/VIEW", WHITE, True),
        ("68",    "-",        None, False),
        ("69",    "-",        None, False),
        ("70",    "-",        None, False),
        ("71",    "-",        None, False),
    ]
    for c, (lbl, sub, lcol, bl) in enumerate(bot_defs):
        px = gx0 + c * (pw + gap)
        draw = draw_soft_btn(img, draw, px, by_row, pw, 30, lbl, led_rgb=lcol, blink=bl)
        text_c(draw, px + pw // 2, by_row + 43, sub, font(11, "sb" if lcol else "md"), TEXT if lcol else FAINT)

    # --- Right Soft-Key Column (Notes 82..86 + 81 STOP ALL CLIPS) ---
    rx = gx0 + 8 * (pw + gap) + 18
    side_defs = [
        (0, "82", "SCENES",        "Toggle Scenes (< > pages)",    WHITE, False),
        (1, "83", "SOLO / DRUMS",  "Hold+Pad=Solo · Tap=Drums",    WHITE, False),
        (2, "84", "MUTE",          "Hold+Pad=Mix Mute (red mtr)",  WHITE, False),
        (3, "85", "REC ARM",       "Solid Red / Unison BPM Blink", RED,   True),
        (4, "86", "SELECT (PAT)",  "Toggle Row 4 Patterns P1–P8",  WHITE, False),
    ]
    for r, note_s, title, desc, lcol, bl in side_defs:
        py = gy0 + r * (ph + gap) + 9
        draw = draw_soft_btn(img, draw, rx, py, 36, 36, note_s, led_rgb=lcol, blink=bl, circle=True)
        draw.text((rx + 46, py + 1), title, font=font(13, "bd"), fill=RED if lcol == RED else TEXT)
        draw.text((rx + 46, py + 18), desc, font=font(11, "md"), fill=DIM)

    # Note 81 STOP ALL CLIPS aligned with bottom row
    draw = draw_soft_btn(img, draw, rx, by_row - 3, 36, 36, "81", led_rgb=WHITE, blink=True, circle=True)
    draw.text((rx + 46, by_row - 2), "STOP ALL CLIPS", font=font(13, "bd"), fill=TEXT)
    draw.text((rx + 46, by_row + 15), "Stop + Clear Sus · BPM Blink", font=font(11, "md"), fill=DIM)

    # --- Right 2x4 Endless Knobs ---
    kx0, ky0 = cx0 + 1218, cy0 + 54
    draw.rounded_rectangle([kx0 - 14, ky0 - 4, cx0 + cw - 24, ky0 + 422], radius=12, fill=(28, 28, 34), outline=(52, 52, 62), width=1)
    draw.text((kx0, ky0 + 6), "ENDLESS ENCODERS (K1–K8)", font=font(13, "bd"), fill=TEXT)
    draw.text((kx0, ky0 + 25), "Top = FX > Sends (Shift: LFO)", font=font(11, "md"), fill=DIM)
    draw.text((kx0, ky0 + 41), "Bot = FM-1 Screen Mirror / ENV (Shift: Filter)", font=font(11, "md"), fill=DIM)

    top_knobs = [("K1 fx I", "LFO shp", -60), ("K2 fx II", "LFO spd", -20), ("K3 pan", "LFO amt", 15), ("K4 level", "LFO dst", 65)]
    bot_knobs = [("K5 atk/*", "cutoff", -80), ("K6 dec/*", "reso", -10), ("K7 sus/*", "env", 45), ("K8 rel/*", "keytrk", -35)]
    for i, (t, s, ang) in enumerate(top_knobs):
        draw_knob(draw, kx0 + 36 + i * 86, ky0 + 106, 26, t, s, ang, accent=TRK_RGB[1])
    for i, (t, s, ang) in enumerate(bot_knobs):
        draw_knob(draw, kx0 + 36 + i * 86, ky0 + 224, 26, t, s, ang, accent=WHITE)

    # Discrete quantization callout box
    draw.rounded_rectangle([kx0, ky0 + 298, cx0 + cw - 38, ky0 + 406], radius=8, fill=(20, 20, 26), outline=LINE, width=1)
    draw.text((kx0 + 12, ky0 + 308), "SMART KNOB BEHAVIOR", font=font(12, "bd"), fill=AMBER)
    draw.text((kx0 + 12, ky0 + 328), "• Turning K1–K4 jumps FM-1 to FX > Sends", font=font(11, "md"), fill=TEXT)
    draw.text((kx0 + 12, ky0 + 346), "• Turning K5–K8 edits live FM-1 page (or ENV)", font=font(11, "md"), fill=TEXT)
    draw.text((kx0 + 12, ky0 + 364), "• Discrete enums (LFO shape/dest, modes)", font=font(11, "md"), fill=CYAN)
    draw.text((kx0 + 12, ky0 + 382), "  are tick-quantized (3–6 ticks/step); numeric 1:1", font=font(11, "md"), fill=CYAN)

    # --- Bottom 25-Key Piano Keyboard ---
    px0, py0 = cx0 + 260, cy0 + 530
    draw_piano_25(draw, px0, py0, kw=68, kh=202, highlight_keys={12: CYAN, 13: mix_rgb(CYAN, WHITE, 0.35)})
    draw.rounded_rectangle([cx0 + 26, py0 + 10, cx0 + 236, py0 + 194], radius=10, fill=(20, 20, 26), outline=CYAN, width=1)
    draw.text((cx0 + 38, py0 + 22), "25-KEY PIANO LINK", font=font(13, "bd"), fill=CYAN)
    notes_txt = [
        "1. Jumps FM-1 to Edit view",
        "   (stays if on sound page)",
        "2. Auto-scrolls FM-1 OCT ±",
        "   if key is out of range",
        "3. Mirrors held keys on",
        "   FM-1's 27 key LEDs",
        "4. In COND+Snap, lights ALL",
        "   keys resolving to same note",
    ]
    for idx, ln in enumerate(notes_txt):
        draw.text((cx0 + 38, py0 + 46 + idx * 17), ln, font=font(11, "sb" if idx in (0, 2, 4, 6) else "md"), fill=TEXT if idx in (0, 2, 4, 6) else DIM)

    # Right keyboard legend
    draw.rounded_rectangle([px0 + 15 * 68 + 18, py0 + 10, cx0 + cw - 24, py0 + 194], radius=10, fill=(20, 20, 26), outline=LINE, width=1)
    draw.text((px0 + 15 * 68 + 32, py0 + 22), "LED COLOR RULES", font=font(13, "bd"), fill=TEXT)
    rules = [
        (WHITE, "Soft keys: White (never green)"),
        (RED,   "REC ARM 85: Red (solid / unison)"),
        (GREEN, "Pad Green: Confirm CREATE"),
        (RED,   "Pad Red (3s): Confirm DELETE"),
        (RED,   "Meter Red: Track muted/silenced"),
        (DIM,   "Pad 10% White: Empty slot"),
    ]
    for idx, (dot, txt) in enumerate(rules):
        ry = py0 + 50 + idx * 23
        draw.ellipse([px0 + 15 * 68 + 32, ry + 2, px0 + 15 * 68 + 44, ry + 14], fill=dot)
        draw.text((px0 + 15 * 68 + 52, ry), txt, font=font(12, "md"), fill=TEXT)

    # Footer
    draw.text((40, H - 56), "Tip: Press CLIP STOP (82) again to exit Scenes -> Arrows < / > become FREE (< = FM-1 SELECT, > = Switch View). Shift + < / > always navigates in any mode.", font=font(14, "sb"), fill=DIM)
    draw.text((40, H - 30), "TouchOSC v0.9 is a 100% display-only companion (zero buttons); all control happens directly on the APC Key 25 MK2.", font=font(13, "md"), fill=FAINT)

    img.save(out_path)
    print(f"Wrote {out_path}")


# =============================================================================
# GRAPHIC 2: 4-Panel APC Pad Matrix Modes & Brightness Legend (1680 x 1020)
# =============================================================================
def render_pad_modes(out_path):
    W, H = 1680, 1020
    img = Image.new("RGB", (W, H), BG)
    draw = ImageDraw.Draw(img)

    draw.text((40, 24), "APC 8 × 5 Pad Matrix — Exact LED States Across All Four Modes", font=font(28, "bd"), fill=TEXT)
    draw.text((40, 60), "Consistent brightness hierarchy: 10% dim white = empty · 25–50% = filled idle · 100% = active · blink = queued · green = create · red = delete", font=font(15, "md"), fill=DIM)

    panels = [
        (40,  106, "A. Scene Selector Mode  (82 CLIP STOP)", "< / > arrows paginate S1–S16 <-> S17–S32  ·  Tap empty -> Green confirm  ·  Hold 3s -> Red delete"),
        (860, 106, "B. Pattern Selector Mode  (86 SELECT)",  "Row 4 = P1–P8 of active track (T2 teal)  ·  Switches jump FM-1 to Steps (unless on Arrange)"),
        (40,  564, "C. Drum Sequencer — Released All-Drums + Playhead", "Hold drum to edit its steps  ·  Release stays open averaging multi-drum colors  ·  Row 5 tap -> Meters"),
        (860, 564, "D. Hold SOLO (83) / MUTE (84) + Track Pad", "Muted or solo-silenced tracks show solid RED level meters  ·  Short tap SOLO (83) = Drums mode"),
    ]
    pw, ph, gap = 82, 46, 8

    for idx, (bx, by, title, sub) in enumerate(panels):
        draw.rounded_rectangle([bx, by, bx + 780, by + 432], radius=14, fill=CHASSIS, outline=LINE, width=2)
        draw.text((bx + 22, by + 16), title, font=font(18, "bd"), fill=TEXT)
        draw.text((bx + 22, by + 42), sub, font=font(12, "md"), fill=DIM)
        gx, gy = bx + 22, by + 74

        if idx == 0:  # Panel A: Scene Selector
            for r in range(2):
                for c in range(8):
                    sc = r * 8 + c + 1
                    px, py = gx + c * (pw + gap), gy + r * (ph + gap)
                    if sc == 1:   draw = draw_glow_pad(img, draw, px, py, pw, ph, WHITE, 1.0,  "S1", "ACTIVE")
                    elif sc in (2, 3, 7): draw = draw_glow_pad(img, draw, px, py, pw, ph, WHITE, 0.45, f"S{sc}", "filled")
                    elif sc == 4: draw = draw_glow_pad(img, draw, px, py, pw, ph, WHITE, 1.0,  "S4", "CUED", blink=True)
                    elif sc == 5: draw = draw_glow_pad(img, draw, px, py, pw, ph, GREEN, 1.0,  "S5", "CREATE?")
                    elif sc == 6: draw = draw_glow_pad(img, draw, px, py, pw, ph, RED,   1.0,  "S6", "DEL 3s?")
                    else:         draw = draw_glow_pad(img, draw, px, py, pw, ph, WHITE, 0.14, f"S{sc}", "empty")
            for r in (2, 3):
                for c in range(8):
                    px, py = gx + c * (pw + gap), gy + r * (ph + gap)
                    br = (0.7 if r == 3 else 0.35) if c in (0, 1, 2) else 0.0
                    draw = draw_glow_pad(img, draw, px, py, pw, ph, TRK_RGB[c], br, "MTR" if br else "")
            for c in range(8):
                px, py = gx + c * (pw + gap), gy + 4 * (ph + gap)
                draw = draw_glow_pad(img, draw, px, py, pw, ph, TRK_RGB[c], 1.0 if c == 1 else 0.4, f"T{c+1}")
            draw.text((gx, gy + 5 * (ph + gap) + 12), "Arrows:  LEFT off (Page 1)   ·   RIGHT BLINKING (tap for S17–S32)   ·   Any other action disarms Green/Red", font=font(12, "sb"), fill=AMBER)

        elif idx == 1:  # Panel B: Pattern Selector
            for r in range(2):
                for c in range(8):
                    px, py = gx + c * (pw + gap), gy + r * (ph + gap)
                    draw = draw_glow_pad(img, draw, px, py, pw, ph, WHITE, 1.0 if (r == 0 and c == 0) else 0.14, f"S{r*8+c+1}")
            for c in range(8):  # Row 3 meters
                px, py = gx + c * (pw + gap), gy + 2 * (ph + gap)
                br = 0.6 if c in (0, 1) else 0.0
                draw = draw_glow_pad(img, draw, px, py, pw, ph, TRK_RGB[c], br, "MTR" if br else "")
            # Row 4: Patterns P1..P8 in T2 teal!
            t2 = TRK_RGB[1]
            pat_demo = [
                (t2, 1.0,  "P1", "ACTIVE", False),
                (t2, 0.32, "P2", "filled", False),
                (t2, 1.0,  "P3", "CUED",   True),
                (GREEN, 1.0, "P4", "CREATE?", False),
                (RED,   1.0, "P5", "DEL 3s?", False),
                (WHITE, 0.14, "P6", "empty", False),
                (WHITE, 0.14, "P7", "empty", False),
                (WHITE, 0.14, "P8", "empty", False),
            ]
            for c, (col, br, l, s, bl) in enumerate(pat_demo):
                px, py = gx + c * (pw + gap), gy + 3 * (ph + gap)
                draw = draw_glow_pad(img, draw, px, py, pw, ph, col, br, l, s, blink=bl)
            for c in range(8):
                px, py = gx + c * (pw + gap), gy + 4 * (ph + gap)
                draw = draw_glow_pad(img, draw, px, py, pw, ph, TRK_RGB[c], 1.0 if c == 1 else 0.4, f"T{c+1}", "SEL" if c == 1 else "")
            draw.text((gx, gy + 5 * (ph + gap) + 12), "SELECT (86) lit WHITE  ·  Switching Track on Row 5 immediately updates Row 4 to that track's color & patterns", font=font(12, "sb"), fill=CYAN)

        elif idx == 2:  # Panel C: Drum Sequencer (Released All-Drums Color Avg + Playhead!)
            for r in range(2):
                for c in range(8):
                    px, py = gx + c * (pw + gap), gy + r * (ph + gap)
                    d = r * 6 + c + 1
                    if c < 6 and d <= 11:
                        draw = draw_glow_pad(img, draw, px, py, pw, ph, DRUM_RGB[d - 1], 0.85, DRUM_SHORT[d - 1])
                    else:
                        draw = draw_glow_pad(img, draw, px, py, pw, ph, (0, 0, 0), 0.0)
            # Rows 3-4: 16 steps while playing! Active = 50% (0.62 visual), Playhead on step 5 (index 4) = 100%!
            avg_kck_ch = (255, 138, 16)   # Kick(red) + CH(yellow) -> Vivid Orange!
            avg_kck_tm = (176, 86, 224)   # Kick(red) + Tom2(blue) -> Vivid Violet!
            step_defs = {
                0:  (avg_kck_ch,  0.62, "1",  "K+CH"),
                2:  (DRUM_RGB[2], 0.62, "3",  "CH"),
                4:  (DRUM_RGB[1], 1.00, "5*", "PLAYHD"),  # Live playhead at 100%!
                6:  (DRUM_RGB[2], 0.62, "7",  "CH"),
                8:  (avg_kck_tm,  0.62, "9",  "K+T2"),
                10: (DRUM_RGB[2], 0.62, "11", "CH"),
                12: (DRUM_RGB[1], 0.62, "13", "SNR"),
                14: (DRUM_RGB[3], 0.62, "15", "OH"),
            }
            for s in range(16):
                r, c = 2 + s // 8, s % 8
                px, py = gx + c * (pw + gap), gy + r * (ph + gap)
                if s in step_defs:
                    col, br, l, sub_s = step_defs[s]
                    draw = draw_glow_pad(img, draw, px, py, pw, ph, col, br, l, sub_s, blink=(s == 4))
                else:
                    draw = draw_glow_pad(img, draw, px, py, pw, ph, WHITE, 0.14, str(s + 1), "")
            for c in range(8):
                px, py = gx + c * (pw + gap), gy + 4 * (ph + gap)
                draw = draw_glow_pad(img, draw, px, py, pw, ph, TRK_RGB[c], 1.0 if c == 0 else 0.38, f"T{c+1}", "exit" if c == 1 else "")
            draw.text((gx, gy + 5 * (ph + gap) + 12), "Playing: active steps dim to 50% so Playhead (5*) pops at 100% & auto-scrolls pages >16  ·  Hold drum to edit", font=font(12, "sb"), fill=AMBER)

        elif idx == 3:  # Panel D: Solo / Mute Red Meters
            for r in range(2):
                for c in range(8):
                    px, py = gx + c * (pw + gap), gy + r * (ph + gap)
                    draw = draw_glow_pad(img, draw, px, py, pw, ph, WHITE, 1.0 if (r == 0 and c == 0) else 0.14, f"S{r*8+c+1}")
            for c in range(8):
                px = gx + c * (pw + gap)
                py2, py3 = gy + 2 * (ph + gap), gy + 3 * (ph + gap)
                if c in (1, 5):  # T2 & T6 multi-track SOLOED -> live meters!
                    draw = draw_glow_pad(img, draw, px, py2, pw, ph, TRK_RGB[c], 0.72, "SOLO", "live")
                    draw = draw_glow_pad(img, draw, px, py3, pw, ph, TRK_RGB[c], 1.00, "SOLO", "live")
                else:            # All others silenced -> SOLID RED meter pads!
                    draw = draw_glow_pad(img, draw, px, py2, pw, ph, RED, 0.48, "MUTED")
                    draw = draw_glow_pad(img, draw, px, py3, pw, ph, RED, 0.48, "MUTED")
            for c in range(8):
                px, py = gx + c * (pw + gap), gy + 4 * (ph + gap)
                solo = c in (1, 5)
                draw = draw_glow_pad(img, draw, px, py, pw, ph, TRK_RGB[c], 1.0 if solo else 0.18, f"T{c+1}", "SOLO" if solo else "silenced")
            draw.text((gx, gy + 5 * (ph + gap) + 12), "Additive Multi-Track Solo: Hold SOLO (83) + tap T2 & T6 -> T2 & T6 play, all other columns glow RED", font=font(12, "sb"), fill=RED)

    img.save(out_path)
    print(f"Wrote {out_path}")


# =============================================================================
# GRAPHIC 3: M-VAVE FM-1 + BLE LCP v1 + TouchOSC v0.9 System Diagram (1680 x 760)
# =============================================================================
def render_fm1_link(out_path, preview_png_path):
    W, H = 1680, 760
    img = Image.new("RGB", (W, H), BG)
    draw = ImageDraw.Draw(img)

    draw.text((40, 24), "M-VAVE FM-1  <->  LCP v1 (BLE MIDI)  <->  TouchOSC v0.9 Companion", font=font(28, "bd"), fill=TEXT)
    draw.text((40, 60), "Bidirectional state sync, FM-1 keyboard LED mirroring, automatic octave scrolling, and COND+Snap equivalence lighting", font=font(15, "md"), fill=DIM)

    # --- Left: M-VAVE FM-1 Hardware Mockup ---
    fx, fy, fw, fh = 40, 112, 660, 560
    draw.rounded_rectangle([fx, fy, fx + fw, fy + fh], radius=22, fill=(20, 20, 24), outline=(74, 74, 84), width=2)
    draw.text((fx + 26, fy + 16), "M-VAVE FM-1  ·  LOOM-8 v0.30 Controller Link", font=font(14, "bd"), fill=DIM)

    # OLED Screen (240x240 scaled -> 220x210)
    sx, sy, sw, sh = fx + 26, fy + 48, 250, 224
    draw.rounded_rectangle([sx - 4, sy - 4, sx + sw + 4, sy + sh + 4], radius=10, fill=(8, 8, 10), outline=(66, 66, 76), width=2)
    draw.rounded_rectangle([sx, sy, sx + sw, sy + sh], radius=7, fill=(0, 0, 0))
    # Simulated FM-1 Engine screen (b/w theme)
    draw.rounded_rectangle([sx + 8, sy + 8, sx + 44, sy + 28], radius=4, fill=TRK_RGB[1])
    text_c(draw, sx + 26, sy + 18, "T2", font(12, "bd"), (0, 0, 0))
    draw.text((sx + 52, sy + 11), "Engine  ·  warm bass", font=font(12, "bd"), fill=TEXT)
    draw.text((sx + 196, sy + 11), "126.0", font=font(12, "sb"), fill=DIM)
    # Waveform graphic
    pts = []
    for x_i in range(218):
        yv = int(sy + 92 + 32 * math.sin(x_i * 0.085) * math.cos(x_i * 0.02))
        pts.append((sx + 16 + x_i, yv))
    draw.line(pts, fill=TRK_RGB[1], width=2)
    # Tag & 4 knobs on OLED
    draw.text((sx + 12, sy + 142), "T2 knit > P2 > S1    [oct -1: F2–G4]", font=font(11, "sb"), fill=CYAN)
    kn_demo = [("wave", "saw"), ("detune", "14"), ("voices", "4"), ("width", "68%")]
    for i, (kn, kv) in enumerate(kn_demo):
        kx = sx + 12 + i * 58
        draw.rounded_rectangle([kx, sy + 162, kx + 52, sy + 214], radius=5, fill=(26, 26, 30))
        text_c(draw, kx + 26, sy + 174, kn, font(10, "md"), DIM)
        text_c(draw, kx + 26, sy + 194, kv, font(13, "bd"), WHITE)
        draw.rectangle([kx + 6, sy + 206, kx + 38, sy + 210], fill=TRK_RGB[1])

    # FM-1 4 Physical Knobs + Page Buttons on right half of FM-1
    for i, lbl in enumerate(["K1", "K2", "K3", "K4"]):
        draw_knob(draw, fx + 340 + i * 78, fy + 92, 24, lbl, "", -45 + i * 35, accent=TRK_RGB[1])

    pbtns = [("SEQ", False), ("EDIT", True), ("ENV", False), ("FX", False),
             ("LFO", False), ("ARP", False), ("GLO", False), ("HOME", False),
             ("SEL", False), ("SAVE", False), ("REC", False), ("PLAY", False)]
    for i, (bl, lit) in enumerate(pbtns):
        r, c = i // 4, i % 4
        bx = fx + 306 + c * 82
        by = fy + 162 + r * 38
        draw = draw_soft_btn(img, draw, bx, by, 70, 28, bl, led_rgb=WHITE if lit else None)

    # FM-1 27-Key Illuminated Keyboard (F2..G4 after Auto-Octave Scroll!)
    ky0 = fy + 314
    draw.text((fx + 26, ky0 - 22), "FM-1 27-KEY ILLUMINATED KEYBOARD  (F2–G4 · Auto-Scrolled to oct -1 · COND+Snap Active!)", font=font(12, "bd"), fill=AMBER)
    # 16 white keys (F, G, A, B, C, D, E, F, G, A, B, C, D, E, F, G)
    w_names = ["F2","G2","A2","B2","C3","D3","E3","F3","G3","A3","B3","C4","D4","E4","F4","G4"]
    kw = 38
    kx_base = fx + 26
    for i, nm in enumerate(w_names):
        kx = kx_base + i * kw
        # Highlight C4 (index 11) as SNAP SIBLING when C#4 is played on APC!
        is_lit = (i == 11)
        fill = WHITE if is_lit else (38, 38, 46)
        bdr = CYAN if is_lit else (72, 72, 82)
        if is_lit:
            glow = Image.new("RGBA", img.size, (0, 0, 0, 0))
            gd = ImageDraw.Draw(glow)
            gd.rounded_rectangle([kx - 3, ky0 - 3, kx + kw + 3, ky0 + 168], radius=8, fill=(*CYAN, 110))
            glow = glow.filter(ImageFilter.GaussianBlur(6))
            img.paste(Image.alpha_composite(img.convert("RGBA"), glow).convert("RGB"))
            draw = ImageDraw.Draw(img)
        draw.rounded_rectangle([kx + 1, ky0, kx + kw - 2, ky0 + 164], radius=5, fill=fill, outline=bdr, width=2 if is_lit else 1)
        text_c(draw, kx + kw // 2, ky0 + 146, nm, font(11, "bd"), (10, 10, 14) if is_lit else DIM)

    # 11 black keys (F#, G#, A#, C#, D#, F#, G#, A#, C#, D#, F#)
    b_slots = [0, 1, 2, 4, 5, 7, 8, 9, 11, 12, 14]
    bw, bh = 24, 96
    for b_idx, w_i in enumerate(b_slots):
        bx = kx_base + (w_i + 1) * kw - bw // 2
        is_lit = (b_idx == 8)  # C#4 held on APC!
        fill = WHITE if is_lit else (14, 14, 18)
        bdr = CYAN if is_lit else (64, 64, 74)
        if is_lit:
            glow = Image.new("RGBA", img.size, (0, 0, 0, 0))
            gd = ImageDraw.Draw(glow)
            gd.rounded_rectangle([bx - 3, ky0 - 3, bx + bw + 3, ky0 + bh + 3], radius=6, fill=(*CYAN, 120))
            glow = glow.filter(ImageFilter.GaussianBlur(5))
            img.paste(Image.alpha_composite(img.convert("RGBA"), glow).convert("RGB"))
            draw = ImageDraw.Draw(img)
        draw.rounded_rectangle([bx, ky0, bx + bw, ky0 + bh], radius=4, fill=fill, outline=bdr, width=2 if is_lit else 1)

    # Callout under FM-1 keyboard
    draw.rounded_rectangle([fx + 26, ky0 + 178, fx + fw - 26, ky0 + 232], radius=8, fill=(28, 28, 36), outline=CYAN, width=1)
    draw.text((fx + 38, ky0 + 186), "COND + SNAP EQUIVALENCE LIGHTING + AUTO-OCTAVE:", font=font(12, "bd"), fill=CYAN)
    draw.text((fx + 38, ky0 + 206), "Holding C#4 on APC lights BOTH C4 + C#4 on FM-1 (same snapped C-major note); out-of-range notes scroll ui.oct!", font=font(12, "md"), fill=TEXT)

    # --- Center: Bidirectional LCP v1 Link Column ---
    mx0, my0, mw, mh = 724, 152, 232, 470
    draw.rounded_rectangle([mx0, my0, mx0 + mw, my0 + mh], radius=14, fill=(22, 22, 28), outline=LINE, width=1)
    text_c(draw, mx0 + mw // 2, my0 + 26, "LCP v1 OVER BLE MIDI", font(14, "bd"), TEXT)
    text_c(draw, mx0 + mw // 2, my0 + 46, "F0 7D 4C 43 01 <msg> ... F7", font(11, "md"), CYAN)

    # FM-1 -> TouchOSC block
    draw.rounded_rectangle([mx0 + 12, my0 + 70, mx0 + mw - 12, my0 + 266], radius=10, fill=(28, 34, 34), outline=CYAN, width=1)
    draw.text((mx0 + 22, my0 + 80), "FM-1  ->  TouchOSC / APC", font=font(12, "bd"), fill=CYAN)
    fw_to_app = [
        "• Track info, exact RGB & theme",
        "• 8-track real post-fader meters",
        "• Live screen-mirrored Row 2",
        "• Scene mask & cue state",
        "• 64-bit Pattern filled mask",
        "• All-11-drum 16-step grids",
        "• Step-locked live Playhead",
        "• Transport, BPM & Mute/Solo",
    ]
    for i, ln in enumerate(fw_to_app):
        draw.text((mx0 + 22, my0 + 104 + i * 19), ln, font=font(11, "md"), fill=TEXT)

    # TouchOSC -> FM-1 block
    draw.rounded_rectangle([mx0 + 12, my0 + 284, mx0 + mw - 12, my0 + 454], radius=10, fill=(34, 28, 34), outline=TRK_RGB[0], width=1)
    draw.text((mx0 + 22, my0 + 294), "APC / TouchOSC  ->  FM-1", font=font(12, "bd"), fill=TRK_RGB[0])
    app_to_fw = [
        "• Quantized encoder deltas",
        "• Scene select / create / clear",
        "• Pattern select / clear",
        "• Drum step toggle (undoable)",
        "• Multi-track Solo & Mix Mute",
        "• Free arrows: SEL / View",
        "• Piano notes + local Sustain",
    ]
    for i, ln in enumerate(app_to_fw):
        draw.text((mx0 + 22, my0 + 318 + i * 19), ln, font=font(11, "md"), fill=TEXT)

    # --- Right: TouchOSC v0.9 Display inside Landscape iPhone Bezel ---
    ix, iy, iw, ih = 980, 152, 660, 342
    draw.rounded_rectangle([ix, iy, ix + iw, iy + ih], radius=30, fill=(16, 16, 20), outline=(88, 88, 98), width=3)
    if os.path.exists(preview_png_path):
        pv = Image.open(preview_png_path).convert("RGB").resize((624, 281), Image.Resampling.LANCZOS)
        img.paste(pv, (ix + 18, iy + 30))
        draw = ImageDraw.Draw(img)
        draw.rounded_rectangle([ix + 18, iy + 30, ix + 18 + 624, iy + 30 + 281], radius=8, outline=(58, 58, 66), width=1)
    text_c(draw, ix + iw // 2, iy + 15, "iPhone · TouchOSC v0.9 (Pure Display Companion — Zero Buttons)", font(12, "bd"), DIM)

    # Architecture highlights box under iPhone
    draw.rounded_rectangle([ix, iy + ih + 20, ix + iw, fy + fh], radius=14, fill=CHASSIS, outline=LINE, width=1)
    draw.text((ix + 20, iy + ih + 34), "PERSONAL BUILD BUDGET & ARCHITECTURE", font=font(14, "bd"), fill=TEXT)
    highlights = [
        ("Zero-bloat FM-1:", "bt_audio & ble_central off -> ~40 KB free flash, ~35 KB free SRAM; all 14 engines & 2 cores kept."),
        ("Smart Split:", "Heavy UX (create/delete guards, color averaging, discrete knob detents, sustain) runs in TouchOSC."),
        ("Display Mirror:", "App matches FM-1 b/w RGB verbatim (bold white values, light gray names, Home track/pattern list)."),
    ]
    for i, (k, v) in enumerate(highlights):
        hy = iy + ih + 64 + i * 32
        draw.text((ix + 20, hy), k, font=font(12, "bd"), fill=AMBER if i == 0 else (CYAN if i == 1 else TEXT))
        draw.text((ix + 124, hy), v, font=font(12, "md"), fill=DIM)

    draw.text((40, H - 42), "LOOM-8 v0.30 Controller Link · Standard (loom-0.30.fwsc) & SD Card (loom-card-0.30.fwsc) + LOOM-Control-v0.9.tosc", font=font(13, "md"), fill=FAINT)
    img.save(out_path)
    print(f"Wrote {out_path}")


def main():
    docs_img = os.path.join(ROOT, "docs", "img")
    os.makedirs(docs_img, exist_ok=True)
    preview_src = os.path.join(docs_img, "touchosc-v09-preview.png")

    # Generate fresh TouchOSC v0.9 preview first
    sys.path.insert(0, os.path.join(ROOT, "tools", "loom_control"))
    import build_tosc
    with open(build_tosc.LUA_PATH, "r", encoding="utf-8") as f:
        xml_bytes = build_tosc.build_xml(f.read())
    build_tosc.render_preview(xml_bytes, preview_src, sample_linked=True)

    p1 = os.path.join(docs_img, "apc-key25-map.png")
    p2 = os.path.join(docs_img, "pad-modes-visual.png")
    p3 = os.path.join(docs_img, "fm1-companion-link.png")
    render_apc_map(p1)
    render_pad_modes(p2)
    render_fm1_link(p3, preview_src)

    # Optionally mirror into an artifact directory passed as argv[1]
    if len(sys.argv) > 1:
        art_dir = sys.argv[1]
        os.makedirs(art_dir, exist_ok=True)
        for src in (p1, p2, p3, preview_src):
            shutil.copy2(src, os.path.join(art_dir, os.path.basename(src)))
        print(f"Copied 4 graphics to {art_dir}")


if __name__ == "__main__":
    main()
