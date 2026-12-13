#!/usr/bin/env python3
# SPDX-License-Identifier: MPL-2.0
"""Build a minimal installer-only GitHub Pages site for LOOM-8 Control (standard + optional SD card build).

Outputs:
  .nojekyll
  index.html                         instant redirect to install/
  install/index.html                 Web MIDI installer for standard LOOM-8 Control
  install/card/index.html            Web MIDI installer for LOOM-8 Control SD (when CARD_PKG given)
  backup/index.html                  Web MIDI backup & restore for standard build
  backup/card/index.html             Web MIDI backup & restore for SD card build (when CARD_PKG given)
  samples/factory.bin                LOOM-8 factory sample bank (written by install_app.js on fresh installs)
  fonts/                             local Barlow fonts
  firmware/loom-VERSION.fwsc         standard firmware package (+ -res.bin)
  firmware/loom-card-VERSION.fwsc    SD card firmware package (+ -res.bin + firmware/factory/*)
  firmware/m-bootloader-X.Y.fwsc     optional recovery bootloader + licence texts

Usage:
  tools/make_installer_pages.py app/build/loom-0.35-rc1.fwsc 0.35-rc1 build/installer_pages [app/build/loom-card-0.35-rc1.fwsc]
"""
import hashlib
import json
import re
import shutil
import sys
import zlib
from pathlib import Path

SRC = Path(__file__).resolve().parents[1]
BASE = SRC / "base"
sys.path.insert(0, str(BASE / "tools"))
sys.path.insert(0, str(SRC / "tools"))
import make_site as base_site  # noqa: E402
from make_site import product_of, strip_module  # noqa: E402

TITLE = "LOOM-8 Control"
REPO = "https://github.com/gabrii/fm1-loom-control"
RELEASES = REPO + "/releases"
MCARD = "https://github.com/jvitkauskas/m-card"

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
.lm-top { max-width: 560px; margin: 0 auto; display: flex; flex-wrap: wrap; align-items: center; gap: .4rem 1.1rem;
          padding: 18px 16px 12px; border-bottom: 1px solid var(--rule); font: 600 0.95rem/1.4 -apple-system, BlinkMacSystemFont, "Helvetica Neue", Arial, sans-serif; }
.lm-top .lm-brand { display: inline-flex; align-items: center; gap: .55rem; color: var(--ink); text-decoration: none;
                    font: 700 1.2rem/1 -apple-system, BlinkMacSystemFont, "Helvetica Neue", Arial, sans-serif; letter-spacing: .01em; }
.lm-top .lm-threads { display: inline-flex; gap: 3px; }
.lm-top .lm-threads i { width: 4px; height: 16px; border-radius: 2px; }
.lm-top nav { display: flex; flex-wrap: wrap; gap: .2rem .95rem; margin-left: auto; }
.lm-top nav a { color: var(--muted); text-decoration: none; padding: 2px 0; border-bottom: 2px solid transparent; }
.lm-top nav a:hover, .lm-top nav a:focus-visible { color: var(--ink); }
.lm-top nav a[aria-current="page"] { color: var(--ink); border-bottom-color: var(--accent); }
main { padding-top: 28px; }
@media (max-width: 560px) { .lm-top nav { margin-left: 0; width: 100%%; } }
</style>""" % (tokens(PALETTE["light"]), tokens(PALETTE["dark"]), tokens(PALETTE["dark"]))


def dress(page, here, has_card=False):
    up = "../" * here.count("/")
    threads = "".join(f'<i style="background:{c}"></i>' for c in TRACKS)
    items = [("install/", "Install")]
    if has_card:
        items.append(("install/card/", "SD Card"))
    items.append(("backup/", "Backup"))
    links = []
    for path, label in items:
        active = here == path or (path == "backup/" and here.startswith("backup/"))
        links.append(f'<a href="{up}{path}"' + (' aria-current="page"' if active else "") + f'>{label}</a>')
    links.append(f'<a href="{RELEASES}">Releases (APK)</a>')
    links.append(f'<a href="{REPO}">GitHub</a>')
    top = (f'<header class="lm-top"><a class="lm-brand" href="{up}install/">'
           f'<span class="lm-threads" aria-hidden="true">{threads}</span>{TITLE}</a>'
           f'<nav aria-label="{TITLE}">{"".join(links)}</nav></header>')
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


def files_js():
    body = strip_module((BASE / "web" / "fm1files.js").read_text(encoding="utf-8"))
    return ("const { CardFiles, CardError, PortLink, findCard, DriveFiles, chooseDrive } = (() => {\n" + body +
            "\nreturn { CardFiles, CardError, PortLink, findCard, DriveFiles, chooseDrive };\n})();\n")


def card_js(*parts):
    return (strip_module((SRC / "app" / "web" / "samples" / "loom_samples.js").read_text(encoding="utf-8")) + "\n" +
            files_js() + strip_module((SRC / "app" / "web" / "card_migrate.js").read_text(encoding="utf-8")) + "\n" +
            "\n".join((SRC / "app" / "web" / q).read_text(encoding="utf-8") for q in parts))


def write_factory_files(out):
    import factory_files as ff
    d = out / "firmware" / "factory"
    d.mkdir(parents=True)
    index = []
    for name, x, rate, root, loop in ff.files():
        f = d / f"{name}.wav"
        ff.wav(f, x, rate, root, loop)
        b = f.read_bytes()
        index.append({"name": f.name, "size": len(b), "crc": zlib.crc32(b)})
    for name, b in ff.cymbals():
        (d / name).write_bytes(b)
        index.append({"name": name, "size": len(b), "crc": zlib.crc32(b)})
    (d / "index.json").write_text(json.dumps(index), encoding="utf-8")


def build_backup_pages(conf, out, has_card):
    extras = ("const EXTRAS = (() => {\n" +
              strip_module((SRC / "app" / "web" / "samples" / "loom_samples.js").read_text(encoding="utf-8")) + "\n" +
              (SRC / "app" / "web" / "backup" / "extras.js").read_text(encoding="utf-8") + "})();")
    note = ("\n  <li>Your samples are included in the backup file too. Restoring sends them after the FM-1 confirms "
            "on its screen (about 20 seconds extra).</li>")
    if has_card:
        note += ("\n  <li>For LOOM-8 Control SD (m-card / USB drive), use <a href=\"card/\">its backup page</a>. "
                 "To move to SD, back up here, install LOOM-8 Control SD, then restore there.</li>")
    terminal = ("You can also back up from a terminal: <code>python3 base/tools/fm1_backup.py</code> for projects and "
                "presets, and <code>python3 tools/loom_samples.py backup</code> / <code>restore</code> for samples.")
    pages = base_site.tool_pages(SRC / "app", conf, {
        "NAME": TITLE, "EXTRAS_JS": extras, "EXTRA": note, "TERMINAL": terminal,
    })
    std_html = pages["backup/index.html"].replace('href="../"', 'href="../install/"')
    (out / "backup" / "index.html").write_text(dress(std_html, "backup/", has_card), encoding="utf-8")

    if has_card:
        c_extras = "const EXTRAS = (() => {\n" + card_js("backup/card_extras.js") + "})();"
        c_note = ("\n  <li>This page is for LOOM-8 Control SD. A restore copies samples from a standard backup into "
                  "the card's <code>/samples/LOOM-8 bank</code> folder. Power-cycle the FM-1 after restoring.</li>"
                  "\n  <li>With the card inserted, a backup holds your three projects, presets, and kits. Keep your "
                  "samples by copying the card's <code>FM1</code> and <code>samples</code> folders directly.</li>"
                  "\n  <li>For the standard build, use <a href=\"STD_BACKUP\">the standard backup page</a>.</li>")
        c_term = "You can also back up from a terminal: <code>python3 base/tools/fm1_backup.py</code>."
        c_page = base_site.tool_pages(SRC / "app", dict(conf, id_prefix="FM-1_16"), {
            "NAME": TITLE + " SD", "EXTRAS_JS": c_extras, "EXTRA": c_note, "TERMINAL": c_term,
        })["backup/index.html"]
        c_page = c_page.replace('href="../', 'href="../../').replace('href="../../"', 'href="../../install/card/"').replace("STD_BACKUP", "../")
        (out / "backup" / "card").mkdir(parents=True)
        (out / "backup" / "card" / "index.html").write_text(dress(c_page, "backup/card/", True), encoding="utf-8")


def main(pkg_path, version, out_dir, card_path=None):
    pkg, out = Path(pkg_path).resolve(), Path(out_dir).resolve()
    card = Path(card_path).resolve() if card_path else None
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
    for d in ("install", "backup", "firmware", "samples"):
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

    # Factory sample bank for fresh standard installs (app/web/install_app.js fetches ../samples/factory.bin)
    import gen_samples
    import sampleio
    (out / "samples" / "factory.bin").write_bytes(sampleio.user_bank(gen_samples.factory_set()))

    base_html = (BASE / "web" / "installer.html").read_text(encoding="utf-8")
    lib = "\n".join(strip_module((BASE / "web" / f).read_text(encoding="utf-8"))
                    for f in ("fm1ports.js", "fm1pkg.js", "fm1ota.js"))
    repo = conf.get("repo", REPO)
    credits = conf.get("credits", "").replace(
        "Built on fm1-base and felucca-bsp, from Felucca by Leo Kuroshita (Hügelton Instruments). ", "")

    def fill_template(title_name, res_what, res_what_ja):
        h = base_html
        for key, val in (
            ("RES", res_what),
            ("RES_JA", res_what_ja),
            ("NAME", title_name),
            ("REPO", repo),
            ("REPO_SHORT", re.sub(r"^https?://", "", repo)),
            ("LICENSE", conf.get("licence", "GPL-3.0-only")),
            ("CREDITS", " " + credits if credits else ""),
        ):
            h = h.replace("{{" + key + "}}", val)
        h = h.replace("</style>", "  .note { border-left: 4px solid var(--accent); padding: 4px 0 4px 12px; }\n</style>", 1)
        h = h.replace('<p><a href="../" data-t="manual">', f'<p><a href="{repo}" data-t="manual">', 1)
        return h

    # Standard installer (install/index.html)
    std_meta = json.dumps({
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
    std_app_js = ("(() => {\n" +
                  strip_module((SRC / "app" / "web" / "samples" / "loom_samples.js").read_text(encoding="utf-8")) +
                  "\n" + (SRC / "app" / "web" / "install_app.js").read_text(encoding="utf-8") +
                  "\nreturn { before, after };\n})()")
    std_html = fill_template(TITLE, conf["resources_what"], conf["resources_what_ja"])
    std_banner = (
        f'<p class="note"><strong>Version {version}</strong> · '
        f'<a href="../firmware/{name}">Download {name}</a> · '
        f'<a href="{RELEASES}">Android companion APK &amp; release notes</a></p>\n  '
    )
    std_html = std_html.replace('<p data-t="intro">', std_banner + '<p data-t="intro">', 1)
    if card:
        sd_note = (
            f'<p class="note">Have the <a href="{MCARD}">m-card</a> mod in your FM-1, or a USB drive and a powered '
            f'OTG cable? Install <a href="card/">LOOM-8 Control SD</a> instead: samples from a card or drive, and '
            f'room for bigger projects. Otherwise, stay with this standard build.</p>\n  '
        )
        std_html = std_html.replace('<p data-t="warn">', sd_note + '<p data-t="warn">', 1)
    std_html = std_html.replace("/*LIB*/", lib).replace("/*META*/", std_meta).replace("/*APP*/", std_app_js)
    (out / "install" / "index.html").write_text(dress(std_html, "install/", bool(card)), encoding="utf-8")

    # Optional SD card installer (install/card/index.html)
    card_summary = ""
    if card:
        c_raw = card.read_bytes()
        c_prod = product_of(c_raw)
        if not re.fullmatch(r"FM-1_16\d{6}", c_prod):
            raise SystemExit(f"{card}: identity {c_prod!r} is not a card release build (use ./build.sh --card --release {version})")
        if b"FELUCCA-LOADER-1" not in c_raw:
            raise SystemExit(f"{card}: missing update loader")
        c_name = f"loom-card-{re.sub(r'[^A-Za-z0-9.-]', '-', version)}.fwsc"
        c_res_src = card.with_name(card.stem + "-res.bin")
        c_res_name = Path(c_name).stem + "-res.bin"
        if not c_res_src.exists():
            raise SystemExit(f"missing card resource region {c_res_src}")
        try:
            payload_of(c_res_src.read_bytes())
        except ResError as e:
            raise SystemExit(f"{c_res_src}: {e}")
        shutil.copy(card, out / "firmware" / c_name)
        shutil.copy(c_res_src, out / "firmware" / c_res_name)
        c_meta = json.dumps({
            "version": version + " (SD)",
            "product": c_prod,
            "pkg": "../../firmware/" + c_name,
            "backup": True,
            "res": "../../firmware/" + c_res_name,
            "boot": {
                "pkg": "../../firmware/" + boot_name,
                "version": base_site.MBOOT_VERSION,
                "sha256": hashlib.sha256(boot.read_bytes()).hexdigest(),
            },
        })
        c_html = fill_template(TITLE + " SD", "the jacquard wavetables and the large text",
                               "jacquard のウェーブテーブル、大きな文字")
        c_html = c_html.replace('href="../', 'href="../../').replace('href="../../backup/"', 'href="../../backup/card/"')
        c_banner = (
            f'<p class="note"><strong>Version {version} (SD)</strong> · '
            f'<a href="../../firmware/{c_name}">Download {c_name}</a> · '
            f'<a href="{RELEASES}">Android companion APK &amp; release notes</a></p>\n  '
        )
        c_note = (
            f'<p class="note"><b>LOOM-8 Control SD needs a card or USB drive</b>: a FAT32 microSD card (&le; 32 GB) '
            f'in the <a href="{MCARD}">m-card</a> mod, or a FAT32 USB drive with a powered OTG cable. Without either, '
            f'install <a href="../">the standard build</a>. At the end of the install, LOOM-8\'s factory sounds and '
            f'909 cymbals are copied to the card.</p>\n  '
        )
        c_html = c_html.replace('<p data-t="intro">', c_banner + '<p data-t="intro">', 1)
        c_html = c_html.replace('<p data-t="warn">', c_note + '<p data-t="warn">', 1)
        c_app_js = "(() => {\n" + card_js("install_card.js") + "\nreturn { before, after };\n})()"
        c_html = c_html.replace("/*LIB*/", lib).replace("/*META*/", c_meta).replace("/*APP*/", c_app_js)
        (out / "install" / "card").mkdir(parents=True)
        (out / "install" / "card" / "index.html").write_text(dress(c_html, "install/card/", True), encoding="utf-8")
        write_factory_files(out)
        card_summary = f", install/card/, backup/card/, firmware/{c_name} ({len(c_raw)} B), firmware/factory/"

    build_backup_pages(conf, out, bool(card))
    (out / "index.html").write_text(REDIRECT_HTML, encoding="utf-8")
    (out / ".nojekyll").write_text("", encoding="utf-8")

    print(f"installer site: {out} -> index.html, install/, backup/, samples/factory.bin, "
          f"firmware/{name} ({len(raw)} B), firmware/{res_name}{card_summary}")


if __name__ == "__main__":
    if len(sys.argv) not in (4, 5):
        sys.exit(__doc__)
    main(*sys.argv[1:])
