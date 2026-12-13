#!/usr/bin/env python3
# SPDX-License-Identifier: MPL-2.0
"""Build a minimal installer-only GitHub Pages site for LOOM-8 Control.

Outputs:
  .nojekyll
  index.html                     instant redirect to install/
  install/index.html             Web MIDI firmware installer (Chrome / Edge)
  backup/index.html              Web MIDI project/preset/sample backup & restore
  fonts/                         local Barlow fonts
  firmware/loom-VERSION.fwsc     installable firmware package
  firmware/loom-VERSION-res.bin  resource region (written automatically after firmware)
  firmware/m-bootloader-X.Y.fwsc optional recovery bootloader + licence texts

Usage:
  tools/make_installer_pages.py app/build/loom-0.35-rc1.fwsc 0.35-rc1 build/installer_pages
"""
import hashlib
import json
import re
import shutil
import sys
from pathlib import Path

SRC = Path(__file__).resolve().parents[1]
BASE = SRC / "base"
sys.path.insert(0, str(BASE / "tools"))
import make_site as base_site  # noqa: E402
from make_site import product_of, strip_module  # noqa: E402

TITLE = "LOOM-8 Control"
REPO = "https://github.com/gabrii/fm1-loom-control"
RELEASES = REPO + "/releases"

# THEMES[THEME_BW].ink[0..7] from app/pages.c
TRACKS = ("#ff5caa", "#28ccc0", "#f4c83c", "#6898ff", "#ff8840", "#6ed86e", "#b288ff", "#d6b088")

PALETTE = {
    "light": {"bg": "#f4f3f1", "card": "#ffffff", "now": "#e8e7e4", "rule": "#dcdbd8", "muted": "#5f5f67", "ink": "#1c1c20",
              "accent": "#b0285f", "on": "#ffffff", "teal": "#2a7a72", "bad": "#b3261e", "focus": "#2f5f9a", "wave": "#9a9aa2"},
    "dark": {"bg": "#101014", "card": "#18181e", "now": "#24242c", "rule": "#2e2e36", "muted": "#96969c", "ink": "#ebebee",
             "accent": "#ff5caa", "on": "#1a0010", "teal": "#28ccc0", "bad": "#ff8a80", "focus": "#6898ff", "wave": "#5a5a62"},
}


def tokens(p):
    names = {"bg": ("ground", "bg"), "card": ("card", "panel"), "now": ("now",), "rule": ("rule", "line"),
             "muted": ("muted", "dim"), "ink": ("ink", "fg"), "accent": ("accent",), "on": ("on-accent", "keytext"),
             "teal": ("teal",), "bad": ("bad", "red"), "focus": ("focus",), "wave": ("wave",)}
    out = [f"--{n}: {p[k]};" for k, ns in names.items() for n in ns]
    out.append(f"--key: {p['ink']};")
    return " ".join(out)


SITE_CSS = """<style>
:root { %s color-scheme: light; }
@media (prefers-color-scheme: dark) { :root:not([data-theme="light"]) { %s color-scheme: dark; } }
:root[data-theme="dark"] { %s color-scheme: dark; }
.lm-top { max-width: 520px; margin: 0 auto; display: flex; flex-wrap: wrap; align-items: center; gap: .4rem 1.2rem;
          padding: 18px 16px 12px; border-bottom: 1px solid var(--rule); font: 600 0.95rem/1.4 -apple-system, BlinkMacSystemFont, "Helvetica Neue", Arial, sans-serif; }
.lm-top .lm-brand { display: inline-flex; align-items: center; gap: .55rem; color: var(--ink); text-decoration: none;
                    font: 700 1.2rem/1 -apple-system, BlinkMacSystemFont, "Helvetica Neue", Arial, sans-serif; letter-spacing: .01em; }
.lm-top .lm-threads { display: inline-flex; gap: 3px; }
.lm-top .lm-threads i { width: 4px; height: 16px; border-radius: 2px; }
.lm-top nav { display: flex; flex-wrap: wrap; gap: .2rem 1rem; margin-left: auto; }
.lm-top nav a { color: var(--muted); text-decoration: none; padding: 2px 0; border-bottom: 2px solid transparent; }
.lm-top nav a:hover, .lm-top nav a:focus-visible { color: var(--ink); }
.lm-top nav a[aria-current="page"] { color: var(--ink); border-bottom-color: var(--accent); }
main { padding-top: 28px; }
@media (max-width: 520px) { .lm-top nav { margin-left: 0; width: 100%%; } }
</style>""" % (tokens(PALETTE["light"]), tokens(PALETTE["dark"]), tokens(PALETTE["dark"]))


def dress(page, section):
    threads = "".join(f'<i style="background:{c}"></i>' for c in TRACKS)
    nav = (
        f'<a href="../install/"' + (' aria-current="page"' if section == "install" else "") + '>Install</a>'
        f'<a href="../backup/"' + (' aria-current="page"' if section == "backup" else "") + '>Backup</a>'
        f'<a href="{RELEASES}">Releases (APK)</a>'
        f'<a href="{REPO}">GitHub</a>'
    )
    top = (f'<header class="lm-top"><a class="lm-brand" href="../install/">'
           f'<span class="lm-threads" aria-hidden="true">{threads}</span>{TITLE}</a>'
           f'<nav aria-label="{TITLE}">{nav}</nav></header>')
    page = page.replace("</head>", SITE_CSS + "</head>", 1)
    return re.sub(r"(<body[^>]*>)", lambda m: m.group(1) + top, page, count=1)


REDIRECT_HTML = f"""<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta http-equiv="refresh" content="0; url=install/">
<title>{TITLE} · Installer</title>
<style>
  body {{ margin: 0; padding: 48px 16px; background: #101014; color: #ebebee;
         font: 16px/1.6 -apple-system, BlinkMacSystemFont, "Helvetica Neue", Arial, sans-serif; text-align: center; }}
  a {{ color: #ff5caa; }}
</style>
</head>
<body>
  <p>Redirecting to the <a href="install/">{TITLE} Web Installer</a>…</p>
</body>
</html>
"""


def build_backup_page(conf):
    extras = ("const EXTRAS = (() => {\n" +
              strip_module((SRC / "app" / "web" / "samples" / "loom_samples.js").read_text(encoding="utf-8")) + "\n" +
              (SRC / "app" / "web" / "backup" / "extras.js").read_text(encoding="utf-8") + "})();")
    note = ("\n  <li>Your samples are included in the backup file too. Restoring sends them after the FM-1 confirms "
            "on its screen (about 20 seconds extra).</li>")
    terminal = ("You can also back up from a terminal: <code>python3 base/tools/fm1_backup.py</code> for projects and "
                "presets, and <code>python3 tools/loom_samples.py backup</code> / <code>restore</code> for samples.")
    pages = base_site.tool_pages(SRC / "app", conf, {
        "NAME": TITLE, "EXTRAS_JS": extras, "EXTRA": note, "TERMINAL": terminal,
    })
    html = pages["backup/index.html"].replace('href="../"', 'href="../install/"')
    return dress(html, "backup")


def main(pkg_path, version, out_dir):
    pkg, out = Path(pkg_path).resolve(), Path(out_dir).resolve()
    conf = base_site.read_conf(SRC / "app" / "fm1.toml")
    raw = pkg.read_bytes()
    product = product_of(raw)
    if not re.fullmatch(re.escape(conf.get("id_prefix", "FM-1_10")) + r"\d{6}", product):
        raise SystemExit(f"{pkg}: identity {product!r} is not a release build (use ./build.sh --release {version})")
    if b"FELUCCA-LOADER-1" not in raw:
        raise SystemExit(f"{pkg}: missing update loader")

    name = f"loom-{re.sub(r'[^A-Za-z0-9.-]', '-', version)}.fwsc"
    res_src = pkg.with_name(pkg.stem + "-res.bin")
    res_name = Path(name).stem + "-res.bin"
    if not res_src.exists():
        raise SystemExit(f"missing resource region {res_src}")
    from fm1_resources import ResError, payload_of
    try:
        payload_of(res_src.read_bytes())
    except ResError as e:
        raise SystemExit(f"{res_src}: {e}")

    if out.exists():
        shutil.rmtree(out)
    for d in ("install", "backup", "firmware"):
        (out / d).mkdir(parents=True)

    shutil.copy(pkg, out / "firmware" / name)
    shutil.copy(res_src, out / "firmware" / res_name)
    boot = BASE / "web" / "m-bootloader" / f"fm1-uboot-{base_site.MBOOT_VERSION}.fwsc"
    boot_name = f"m-bootloader-{base_site.MBOOT_VERSION}.fwsc"
    shutil.copy(boot, out / "firmware" / boot_name)
    shutil.copy(BASE / "web" / "m-bootloader" / "LICENSE", out / "firmware" / "m-bootloader-LICENSE.txt")
    for lic in sorted((BASE / "LICENSES").glob("*.txt")):
        shutil.copy(lic, out / "firmware" / lic.name)
    shutil.copytree(BASE / "web" / "fonts", out / "fonts", dirs_exist_ok=True)

    html = (BASE / "web" / "installer.html").read_text(encoding="utf-8")
    lib = "\n".join(strip_module((BASE / "web" / f).read_text(encoding="utf-8"))
                    for f in ("fm1ports.js", "fm1pkg.js", "fm1ota.js"))
    meta = json.dumps({
        "version": version,
        "product": product,
        "pkg": "../firmware/" + name,
        "backup": True,
        "res": "../firmware/" + res_name,
        "boot": {
            "pkg": "../firmware/" + boot_name,
            "version": base_site.MBOOT_VERSION,
            "sha256": hashlib.sha256(boot.read_bytes()).hexdigest(),
        },
    })
    repo = conf.get("repo", REPO)
    credits = conf.get("credits", "")
    for key, val in (
        ("RES", conf.get("resources_what", "the resource region")),
        ("RES_JA", conf.get("resources_what_ja", "リソースデータ")),
        ("NAME", TITLE),
        ("REPO", repo),
        ("REPO_SHORT", re.sub(r"^https?://", "", repo)),
        ("LICENSE", conf.get("licence", "GPL-3.0-only")),
        ("CREDITS", " " + credits if credits else ""),
    ):
        html = html.replace("{{" + key + "}}", val)

    html = html.replace("/*LIB*/", lib).replace("/*META*/", meta).replace("/*APP*/", "null")
    banner = (
        f'<p class="note"><strong>Version {version}</strong> · '
        f'<a href="../firmware/{name}">Download {name}</a> · '
        f'<a href="{RELEASES}">Android companion APK &amp; release notes</a></p>\n  '
    )
    html = html.replace('<p data-t="intro">', banner + '<p data-t="intro">', 1)
    html = html.replace('<p><a href="../" data-t="manual">', f'<p><a href="{repo}" data-t="manual">', 1)

    (out / "install" / "index.html").write_text(dress(html, "install"), encoding="utf-8")
    (out / "backup" / "index.html").write_text(build_backup_page(conf), encoding="utf-8")
    (out / "index.html").write_text(REDIRECT_HTML, encoding="utf-8")
    (out / ".nojekyll").write_text("", encoding="utf-8")

    print(f"installer site: {out} -> index.html, install/, backup/, firmware/{name} ({len(raw)} B), firmware/{res_name}")


if __name__ == "__main__":
    if len(sys.argv) != 4:
        sys.exit(__doc__)
    main(*sys.argv[1:4])
