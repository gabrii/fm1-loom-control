#!/usr/bin/env python3
# SPDX-License-Identifier: MPL-2.0
"""Measure Standard & SD Card release Flash/SRAM/.cache_ram deltas between two checkouts for PR bodies.

Builds (or parses saved logs from) `./build.sh --release <ver>` and `./build.sh --card --release <ver>`
on a baseline checkout (e.g. clean upstream/main) and a candidate PR worktree, restores any
touched `firmware.json` files automatically, and prints a ready-to-paste Markdown table.

Examples:
  # 1. Measure directly across two checkouts (builds Standard & SD Card on both):
  python3 tools/pr_size_delta.py --base /Users/gab/side/fm1-main --cand /Users/gab/side/fm1-my-pr --ver 0.43

  # 2. Parse already-captured build logs without rebuilding:
  python3 tools/pr_size_delta.py --parse \\
      --base-std /tmp/base_std.log --base-card /tmp/base_card.log \\
      --cand-std /tmp/cand_std.log --cand-card /tmp/cand_card.log
"""
from __future__ import annotations

import argparse
import os
import re
import subprocess
import sys
from pathlib import Path

IMG_RE = re.compile(
    r"ok\s+image\s+(\d+)\s+B;\s+SRAM\s+(\d+)\s+B\s+of\s+(\d+):\s+"
    r"RAM code\s+(\d+)\s+B,\s+\.data\+\.bss\s+(\d+)\s+B,\s+pool\s+(\d+)\s+B;\s+"
    r"free\s+(\d+)\s+B"
)
CACHE_RE = re.compile(
    r"ok\s+cache RAM:\s+.*?(\d+)\s+B\s+of\s+objects\s+in\s+\.cache_ram,\s+(\d+)\s+B\s+for\s+the\s+app"
)
FW_JSON_CANDIDATES = (
    "firmware.json",
    "app/web/install/firmware.json",
    "app/web/install/card/firmware.json",
)


def parse_build_log(text: str) -> dict[str, int]:
    m = IMG_RE.search(text)
    if not m:
        raise ValueError("Could not find `ok    image ... B; SRAM ...` line in build output")
    out = {
        "image": int(m.group(1)),
        "sram_used": int(m.group(2)),
        "sram_total": int(m.group(3)),
        "ram_code": int(m.group(4)),
        "data_bss": int(m.group(5)),
        "pool": int(m.group(6)),
        "sram_free": int(m.group(7)),
    }
    mc = CACHE_RE.search(text)
    if mc:
        out["cache_used"] = int(mc.group(1))
        out["cache_free"] = int(mc.group(2))
    return out


def run_release_build(repo: Path, ver: str, card: bool, run_boot_pack: bool) -> dict[str, int]:
    backups: dict[Path, bytes] = {}
    for rel in FW_JSON_CANDIDATES:
        p = repo / rel
        if p.exists():
            backups[p] = p.read_bytes()
    env = os.environ.copy()
    if "PYTHON" not in env:
        pyenv_py = Path("/Users/gab/.pyenv/versions/3.11.5/bin/python")
        env["PYTHON"] = str(pyenv_py) if pyenv_py.exists() else sys.executable
    if "AC79_SDK" not in env:
        local_sdk = Path(__file__).resolve().parents[1] / "base/.toolchain/ac79-sdk"
        if local_sdk.exists():
            env["AC79_SDK"] = str(local_sdk)
    upkr_default = Path.home() / ".cargo/bin/upkr"
    if "UPKR" not in env and upkr_default.exists():
        env["UPKR"] = str(upkr_default)
    cmd = ["sh", "build.sh", *(("--card",) if card else ()), "--release", ver]
    try:
        r = subprocess.run(cmd, cwd=repo, env=env, capture_output=True, text=True)
        if r.returncode != 0:
            sys.stderr.write(r.stdout + "\n" + r.stderr + "\n")
            raise SystemExit(f"build failed in {repo} ({' '.join(cmd)})")
        if run_boot_pack:
            bp = subprocess.run(
                ["sh", "base/tests/boot_pack_test.sh", str(repo / "app/build")],
                cwd=repo,
                env=env,
                capture_output=True,
                text=True,
            )
            if bp.returncode != 0:
                sys.stderr.write(bp.stdout + "\n" + bp.stderr + "\n")
                raise SystemExit(f"boot_pack_test.sh failed in {repo}")
        return parse_build_log(r.stdout + "\n" + r.stderr)
    finally:
        for p, data in backups.items():
            p.write_bytes(data)


def fmt_delta(cur: int, base: int, pct_denom: int | None = None) -> str:
    d = cur - base
    sign = "+" if d > 0 else ""
    if pct_denom and pct_denom > 0:
        pct = (d / pct_denom) * 100.0
        return f"{sign}{d} B ({sign}{pct:.2f}%)"
    return f"{sign}{d} B"


def format_markdown(base_std: dict[str, int], cand_std: dict[str, int],
                    base_card: dict[str, int], cand_card: dict[str, int],
                    base_label: str = "main") -> str:
    lines = [
        f"## Memory impact (vs `{base_label}`)",
        "",
        "| Target | Flash (`image`) | Flash delta | Free SRAM | SRAM delta | `.cache_ram` app free |",
        "| --- | ---: | ---: | ---: | ---: | ---: |",
    ]
    for name, b, c in (("Standard (`loom.fwsc`)", base_std, cand_std),
                       ("SD Card (`loom-card.fwsc`)", base_card, cand_card)):
        flash_s = f"{c['image']:,} B"
        flash_d = fmt_delta(c["image"], b["image"], b["image"])
        sram_s = f"{c['sram_free']:,} B"
        sram_d = fmt_delta(c["sram_free"], b["sram_free"])
        if "cache_free" in c and "cache_free" in b:
            cf_s = f"{c['cache_free']:,} B ({fmt_delta(c['cache_free'], b['cache_free'])})"
        else:
            cf_s = "—"
        lines.append(f"| {name} | {flash_s} | {flash_d} | {sram_s} | {sram_d} | {cf_s} |")
    return "\n".join(lines)


def main(argv: list[str] | None = None) -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--base", type=Path, help="Baseline checkout path (e.g. upstream/main worktree)")
    ap.add_argument("--cand", type=Path, help="Candidate PR checkout path")
    ap.add_argument("--ver", default="0.43", help="Version string passed to build.sh --release (default: 0.43)")
    ap.add_argument("--base-label", default="main", help="Label for baseline in Markdown heading")
    ap.add_argument("--skip-boot-pack", action="store_true", help="Skip base/tests/boot_pack_test.sh")
    ap.add_argument("--parse", action="store_true", help="Parse 4 existing build logs instead of building")
    ap.add_argument("--base-std", type=Path)
    ap.add_argument("--base-card", type=Path)
    ap.add_argument("--cand-std", type=Path)
    ap.add_argument("--cand-card", type=Path)
    args = ap.parse_args(argv)

    if args.parse:
        if not all((args.base_std, args.base_card, args.cand_std, args.cand_card)):
            ap.error("--parse requires --base-std, --base-card, --cand-std, and --cand-card")
        b_std = parse_build_log(args.base_std.read_text())
        b_card = parse_build_log(args.base_card.read_text())
        c_std = parse_build_log(args.cand_std.read_text())
        c_card = parse_build_log(args.cand_card.read_text())
    else:
        if not (args.base and args.cand):
            ap.error("Provide --base and --cand (or --parse with 4 log files)")
        bp = not args.skip_boot_pack
        b_card = run_release_build(args.base, args.ver, card=True, run_boot_pack=bp)
        b_std = run_release_build(args.base, args.ver, card=False, run_boot_pack=bp)
        c_card = run_release_build(args.cand, args.ver, card=True, run_boot_pack=bp)
        c_std = run_release_build(args.cand, args.ver, card=False, run_boot_pack=bp)

    print(format_markdown(b_std, c_std, b_card, c_card, args.base_label))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
