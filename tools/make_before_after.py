#!/usr/bin/env python3
# SPDX-License-Identifier: MPL-2.0
"""Generate crisp single-image BEFORE / AFTER side-by-side PNG collages for LOOM-8 PRs.

Matches the visual style used across LOOM-8 upstream PRs:
  - Dark canvas (#121216) with subtle 1px frames around each 240x240 simulator screenshot
  - Left column label:  "BEFORE (main)" in muted gray
  - Right column label: "AFTER (<label>)" in crisp teal accent (customizable)
  - Optional subtitle directly below the column headers (scenario context)
  - Supports single pair, multi-row stacked pairs (e.g. switch-pill N=2/N=4 progressions),
    and batch folder mode (--before-dir / --after-dir / --out-dir).

Examples:
  # 1. Single BEFORE / AFTER comparison PNG:
  python3 tools/make_before_after.py \\
      /tmp/before/01_cond.png /tmp/after/01_cond.png /tmp/pr/01_cond_compare.png \\
      --after-label "Cm in C major" \\
      --subtitle "COND Engine: C Eb G in C major"

  # 2. Multi-row stacked progression (e.g. 4 rows showing each option selected):
  python3 tools/make_before_after.py --rows \\
      /tmp/b_r1.png:/tmp/a_r1.png /tmp/b_r2.png:/tmp/a_r2.png \\
      --out /tmp/pr/progression.png \\
      --after-label "feathered 1.5px switch pills" \\
      --subtitle "N=4 list knob progression (rows 1..4)"

  # 3. Batch-pair every matching *.png across two folders:
  python3 tools/make_before_after.py \\
      --before-dir /tmp/before --after-dir /tmp/after --out-dir /tmp/pr \\
      --after-label "new UX"
"""
from __future__ import annotations

import argparse
import sys
from pathlib import Path
from PIL import Image, ImageDraw, ImageFont

ROOT = Path(__file__).resolve().parents[1]
FONT_SEMI = ROOT / "base/assets/fonts/BarlowSemiCondensed-SemiBold.ttf"
FONT_MED = ROOT / "base/assets/fonts/BarlowSemiCondensed-Medium.ttf"

BG = (18, 18, 22)
FRAME = (46, 46, 56)
COL_BEFORE = (186, 188, 198)
COL_AFTER = (108, 218, 206)
COL_SUB = (142, 146, 158)


def load_font(path: Path, size: int) -> ImageFont.FreeTypeFont | ImageFont.ImageFont:
    if path.exists():
        return ImageFont.truetype(str(path), size)
    return ImageFont.load_default()


def parse_hex_rgb(s: str) -> tuple[int, int, int]:
    h = s.lstrip("#")
    if len(h) != 6:
        raise ValueError(f"Expected 6-digit hex color, got {s!r}")
    return (int(h[0:2], 16), int(h[2:4], 16), int(h[4:6], 16))


def open_scaled(path: Path, scale: int) -> Image.Image:
    im = Image.open(path).convert("RGB")
    if scale > 1:
        im = im.resize((im.width * scale, im.height * scale), Image.Resampling.NEAREST)
    return im


def render_collage(
    pairs: list[tuple[Path, Path]],
    out_path: Path,
    before_label: str = "main",
    after_label: str = "after",
    subtitle: str = "",
    scale: int = 1,
    after_color: tuple[int, int, int] = COL_AFTER,
) -> Path:
    if not pairs:
        raise ValueError("No image pairs supplied")

    loaded = [(open_scaled(b, scale), open_scaled(a, scale)) for b, a in pairs]
    col_w = max(max(b.width, a.width) for b, a in loaded)
    row_hs = [max(b.height, a.height) for b, a in loaded]

    pad = 14 * scale
    gap_x = 14 * scale
    gap_y = 10 * scale
    hdr_font = load_font(FONT_SEMI, 13 * scale)
    sub_font = load_font(FONT_MED, 11 * scale)

    hdr_h = 18 * scale
    sub_h = (16 * scale) if subtitle else 0
    top_h = pad + hdr_h + sub_h + 6 * scale

    total_w = pad * 2 + col_w * 2 + gap_x
    total_h = top_h + sum(row_hs) + gap_y * (len(loaded) - 1) + pad

    canvas = Image.new("RGB", (total_w, total_h), BG)
    draw = ImageDraw.Draw(canvas)

    left_x = pad
    right_x = pad + col_w + gap_x
    b_hdr = f"BEFORE ({before_label})" if before_label else "BEFORE"
    a_hdr = f"AFTER ({after_label})" if after_label else "AFTER"

    draw.text((left_x, pad), b_hdr, fill=COL_BEFORE, font=hdr_font)
    draw.text((right_x, pad), a_hdr, fill=after_color, font=hdr_font)
    if subtitle:
        draw.text((left_x, pad + hdr_h), subtitle, fill=COL_SUB, font=sub_font)

    y = top_h
    for (im_b, im_a), rh in zip(loaded, row_hs):
        for x, im in ((left_x, im_b), (right_x, im_a)):
            draw.rectangle(
                [x - 1, y - 1, x + im.width, y + im.height],
                outline=FRAME,
                width=1,
            )
            canvas.paste(im, (x, y))
        y += rh + gap_y

    out_path.parent.mkdir(parents=True, exist_ok=True)
    canvas.save(out_path)
    return out_path


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("before", nargs="?", type=Path, help="BEFORE screenshot PNG (single-pair mode)")
    ap.add_argument("after", nargs="?", type=Path, help="AFTER screenshot PNG (single-pair mode)")
    ap.add_argument("output", nargs="?", type=Path, help="Output collage PNG (single-pair mode)")
    ap.add_argument("--rows", nargs="+", metavar="BEFORE:AFTER", help="Multi-row stacked pairs (before.png:after.png ...)")
    ap.add_argument("--out", type=Path, help="Output PNG path (for --rows mode)")
    ap.add_argument("--before-dir", type=Path, help="Batch mode: folder of BEFORE PNGs")
    ap.add_argument("--after-dir", type=Path, help="Batch mode: folder of matching AFTER PNGs")
    ap.add_argument("--out-dir", type=Path, help="Batch mode: output directory for collages")
    ap.add_argument("--before-label", default="main", help="Text inside BEFORE (...) header (default: main)")
    ap.add_argument("--after-label", default="after", help="Text inside AFTER (...) header (default: after)")
    ap.add_argument("--subtitle", default="", help="Optional context subtitle shown beneath headers")
    ap.add_argument("--scale", type=int, default=1, help="Nearest-neighbor pixel scale factor (default: 1)")
    ap.add_argument("--after-color", default="#6CDACE", help="Hex RGB accent for AFTER header (default: #6CDACE)")
    args = ap.parse_args(argv)

    accent = parse_hex_rgb(args.after_color)

    if args.rows:
        if not args.out:
            ap.error("--rows requires --out <output.png>")
        pairs = []
        for spec in args.rows:
            if ":" not in spec:
                ap.error(f"Expected BEFORE:AFTER in --rows, got {spec!r}")
            b_s, a_s = spec.split(":", 1)
            pairs.append((Path(b_s), Path(a_s)))
        out = render_collage(pairs, args.out, args.before_label, args.after_label, args.subtitle, args.scale, accent)
        print(f"wrote {out}")
        return 0

    if args.before_dir or args.after_dir or args.out_dir:
        if not (args.before_dir and args.after_dir and args.out_dir):
            ap.error("Batch mode requires --before-dir, --after-dir, and --out-dir")
        before_pngs = sorted(args.before_dir.glob("*.png"))
        matched = 0
        for b_path in before_pngs:
            a_path = args.after_dir / b_path.name
            if not a_path.exists():
                continue
            out = render_collage(
                [(b_path, a_path)],
                args.out_dir / b_path.name,
                args.before_label,
                args.after_label,
                args.subtitle or b_path.stem.replace("_", " "),
                args.scale,
                accent,
            )
            print(f"wrote {out}")
            matched += 1
        if matched == 0:
            print("error: no matching *.png filenames between --before-dir and --after-dir", file=sys.stderr)
            return 1
        return 0

    if args.before and args.after and args.output:
        out = render_collage(
            [(args.before, args.after)],
            args.output,
            args.before_label,
            args.after_label,
            args.subtitle,
            args.scale,
            accent,
        )
        print(f"wrote {out}")
        return 0

    ap.print_help()
    return 2


if __name__ == "__main__":
    raise SystemExit(main())
