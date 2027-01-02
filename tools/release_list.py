#!/usr/bin/env python3
# SPDX-License-Identifier: MPL-2.0
"""SPOOL-8's releases as the apps find them: the folder releases/ of the site, which tools/publish_installer.sh keeps from one time to the
next. tools/release_key.py signs the list.

  releases.json, releases.sig             the list (clients/shared, update/Release.kt) and its signatures
  VERSION/spool-8-VERSION.fwsc            a release's files: its packages, their resource regions, and the FM-1's pages for the app
  VERSION/spool-8-VERSION-res.bin         to draw (clients/mirror). Once published they never change and never go: an app finds the
  VERSION/spool-8-VERSION-pages.wasm      pages of an older FM-1 there
  VERSION/spool-8-sd-VERSION...           the same of SPOOL-8 SD
  sounds/NAME-SUM.EXT                     LOOM-8's own sounds, which no package has and a first install brings: the standard edition's sample
                                          bank as one image, and the SD's files for the card. Most releases have the same ones, so each is
                                          there once, its sum in its name, and the list says which a release has

  tools/release_list.py add FOLDER VERSION [--notes FILE] [--date YYYY-MM-DD] [--tag TAG] [--built DIR] [--pages DIR]
      a release into the folder and its list, from what ./build.sh --release VERSION, ./build.sh --card --release VERSION and
      clients/mirror/build.py web built (--built app/build, --pages clients/mirror/build/web). FILE: what is new, a sentence a line;
      a new release needs it. TAG: the release's, and the pages are built here, once the source they come from is seen to be as in it.
      A release that is there already, its packages the same, only gets new notes, if any are given, and keeps its pages, whatever has
      become of their source since
  tools/release_list.py check FOLDER [--before FOLDER]
      all of it: the files as the list says, nothing else there, and against the folder as it was before, nothing changed or gone

What it says of a release it reads in the packages themselves: their identity, version and edition, and their numbers, which the
firmware has as the text "SPOOL-8 build 48 interface 1" (from 0.48). The build number goes up with every release; the interface is the
app's own of the same source (AppInterface.NEWEST). The pages say whose values they draw as "SPOOL-8 pages 03921" (app/mirror.h
MIR_ID), and a firmware that says so too has to have the same: an app would fetch them in vain."""
import argparse
import json
import re
import shutil
import struct
import subprocess
import sys
import tempfile
from datetime import date
from hashlib import sha256
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path[:0] = [str(ROOT / "tools"), str(ROOT / "base" / "tools")]
import fm1pkg_make as fwsc  # noqa: E402
from fm1_resources import ResError, payload_of  # noqa: E402
from make_site import product_of  # noqa: E402

RELEASE_KT = ROOT / "clients/shared/src/commonMain/kotlin/com/gabrii/spool8/update/Release.kt"
EDITIONS = {"standard": ("loom", "spool-8", "FM-1_10", "std"), "card": ("loom-card", "spool-8-sd", "FM-1_16", "card")}
CORE = [b"mir_" + n for n in b"reset feed frame list ask io left waits".split()]     # (what an app calls of the pages: clients/mirror/core/api.h)
FILES = {"firmware": ".fwsc", "resources": "-res.bin", "core": "-pages.wasm"}
SOUNDS = "sounds"                             # (a folder that no version can be called)
SOUND_TOOLS = ("gen_samples.py", "gen_909res.py", "sampleio.py", "factory_files.py", "pack_csp.c")      # (and what is in app/)
UNNUMBERED = (0, 47)                          # (the last version whose firmware has no build number)
MOST_BYTES = 400_000_000                      # of the folder: GitHub Pages serves a site of up to 1 GB, and the rest of it takes ~20 MB


def fail(why):
    raise SystemExit(f"release_list: {why}")


def app_number(name):
    """one of Release.kt's constants, which the app has too"""
    m = re.search(rf"const val {name} = ([\d_]+)", RELEASE_KT.read_text(encoding="utf-8"))
    return int(m[1]) if m else fail(f"no {name} in {RELEASE_KT}")


def parts(raw, what):
    """a package's parts, every sum in it checked: {type: bytes} (base/web/fm1pkg.js checkUfw)"""
    if len(raw) < 0x800:
        fail(f"{what}: not an FM-1 package")
    image = b"".join(raw[i * 0x30:i * 0x30 + 0x2F] for i in range(20)) + raw[20 * 0x30:]
    plain = lambda at, n: (b := bytearray(image[at:at + n]), fwsc.enc(b, 0, n))[0]
    head = plain(0, 0x40)
    total, n = struct.unpack_from("<IH", head, 4)
    if fwsc.crc16(head[2:]) != struct.unpack_from("<H", head)[0] or total != len(image):
        fail(f"{what}: not an FM-1 package, or cut off")
    if fwsc.crc16(image[0x40:0x40 + n * 0x50]) != struct.unpack_from("<H", head, 2)[0]:
        fail(f"{what}: its list of parts is damaged")
    out = {}
    for i in range(n):
        kind, _, crc, _, off, size = struct.unpack_from("<HHHHII", plain(0x40 + i * 0x50, 0x50))
        out[kind] = image[off:off + size]
        if len(out[kind]) != size or fwsc.crc16(out[kind]) != crc:
            fail(f"{what}: damaged (part {kind})")
    return out


def app_of(flash):
    """the app's own image in a package's flash.bin: its texts are as the source has them"""
    area = bytearray(flash[0x4000:])
    fwsc.sfc(area, 0, len(area), 0, fwsc.KEY)
    return bytes(area[fwsc.APP_HEAD:])


def pages_id(raw, what):
    """the number of the values that a firmware's pages draw, as it or the app's core of them says, or None"""
    told = {int(x) for x in re.findall(rb"SPOOL-8 pages (\d{5})", raw)}
    if len(told) > 1:
        fail(f"{what}: it has more than one number for its pages: {sorted(told)}")
    return told.pop() if told else None


def read_package(path):
    """what a package says of itself: {product, edition, version, build, interface, pages}, its parts found whole"""
    raw = Path(path).read_bytes()
    got = parts(raw, path)
    product, app = product_of(raw), app_of(got.get(0, b""))
    edition = next((ed for ed, (_, _, prefix, _) in EDITIONS.items() if re.fullmatch(prefix + r"\d{6}", product)), None)
    if not edition:
        fail(f"{path}: its identity, {product!r}, is no release's of SPOOL-8")
    if b"FELUCCA-LOADER-1" not in raw or 100 not in got:
        fail(f"{path}: no update loader in it")
    if b"SPOOL-8\0" not in app:
        fail(f"{path}: it isn't SPOOL-8 (LOOM-8's own?)")
    # (what it answers a program: LOOM-8 VERSION, as upstream's pages look for it, and LOOM-8 SD VERSION)
    names = re.findall(rb"LOOM-8 (SD )?(\d+\.\d+[^\0 ]*)\0", app)
    if any(sd for sd, _ in names) != (edition == "card") or len({v for _, v in names}) != 1:
        fail(f"{path}: identity {product} and the names in it, {names}, don't go together")
    version = names[0][1].decode()
    digits = re.match(r"(\d+)\.(\d+)(?:\.(\d+))?", version)
    if product[-6:] != "%02d%02d%02d" % tuple(int(x or 0) for x in digits.groups()):
        fail(f"{path}: identity {product}, but version {version}")
    told = {(int(m[1]), int(m[2])) for m in re.finditer(rb"SPOOL-8 build (\d+) interface (\d+)\0", app)}
    if len(told) > 1:
        fail(f"{path}: it has more than one build number: {sorted(told)}")
    build, interface = told.pop() if told else (None, None)
    return {"product": product, "edition": edition, "version": version, "build": build, "interface": interface,
            "pages": pages_id(app, path), "res": got.get(fwsc.RES_TYPE, b"")}


def read_files(version, built, pages):
    """a release's files, checked against one another -> (what it says of itself, {edition: {kind: path}}); without pages: its packages alone"""
    said, files = {}, {}
    for ed, (stem, _, _, core) in EDITIONS.items():
        pkg, res = built / f"{stem}-{version}.fwsc", built / f"{stem}-{version}-res.bin"
        for f in (pkg, res):
            if not f.is_file():
                fail(f"no {f}: run ./build.sh {'--card ' if ed == 'card' else ''}--release {version} first")
        said[ed] = read_package(pkg)
        if said[ed]["edition"] != ed or said[ed]["version"].upper() != version.upper():
            fail(f"{pkg}: it is {said[ed]['version']}, {said[ed]['edition']}")
        region = res.read_bytes()
        try:
            payload_of(region)
        except ResError as e:
            fail(f"{res}: {e}")
        if said[ed]["res"].rstrip(b"\xff") != region.rstrip(b"\xff"):
            fail(f"{res}: not the resources that are in {pkg.name}")
        files[ed] = {"firmware": pkg, "resources": res}
        if not pages:
            continue
        wasm = pages / f"mirror_{core}.wasm"
        if not wasm.is_file():
            fail(f"no {wasm}: run clients/mirror/build.py web first")
        code = wasm.read_bytes()
        if not code.startswith(b"\0asm\1\0\0\0") or any(name not in code for name in CORE):
            fail(f"{wasm}: not the FM-1's pages (clients/mirror/core/api.h)")
        its = pages_id(code, wasm)
        if its is None:
            fail(f"{wasm}: it doesn't say whose values it draws (app/controller.c pages_id)")
        if said[ed]["pages"] is None:
            print(f"{pkg.name} doesn't say which values its pages draw, so that the app's are of the same ones isn't checked")
        elif its != said[ed]["pages"]:
            fail(f"{wasm}: the pages of another firmware: they draw the values {its}, {pkg.name} has {said[ed]['pages']}")
        files[ed]["core"] = wasm
    if pages and files["standard"]["core"].read_bytes() == files["card"]["core"].read_bytes():
        fail("both editions have the same pages")
    std, card = said["standard"], said["card"]
    if (std["build"], std["interface"]) != (card["build"], card["interface"]):
        fail(f"the editions have other numbers: {std['build']}/{std['interface']} and {card['build']}/{card['interface']}")
    return std, files


def of(text):
    """a version's numbers"""
    m = re.fullmatch(r"(\d+)\.(\d+)(?:\.(\d+))?(-[A-Za-z0-9]+)?", text)
    return tuple(int(x or 0) for x in m.groups()[:3]) if m else fail(f"{text!r} is no version")


def read_list(folder):
    f = folder / "releases.json"
    if not f.exists():
        if folder.exists() and any(folder.iterdir()):
            fail(f"{folder} has files but no list")
        return {"format": app_number("FORMAT"), "serial": 0, "releases": []}
    return json.loads(f.read_text(encoding="utf-8"))


def write_list(folder, was, now):
    """only when something in it changed, and with the next number then"""
    if now == was and was["serial"]:
        return print(f"the list stays as it was ({was['serial']})")
    now = {**now, "format": app_number("FORMAT"), "serial": was["serial"] + 1}
    text = json.dumps(now, ensure_ascii=False, indent=1) + "\n"
    if len(text.encode()) > app_number("MAX_LIST"):
        fail("the list is longer than the apps read (Release.kt MAX_LIST)")
    folder.mkdir(parents=True, exist_ok=True)
    (folder / "releases.json").write_text(text, encoding="utf-8")
    print(f"list {now['serial']}: {', '.join(r['version'] for r in now['releases']) or 'no release yet'}")


def make_sounds():
    """LOOM-8's own sounds as a first install puts them on the FM-1: {edition: {the name on the card: bytes}}. The standard edition's bank is the
    one that the site's installer makes for an FM-1 without samples (app/web/install_app.js): the four breaks, which the slice engine's presets
    play, and the factory set behind them. They nearly fill it, so they are for a first install only. The SD's are as on the site too"""
    import factory_files
    import gen_samples
    import sampleio
    card = {}
    with tempfile.TemporaryDirectory() as d:
        for name, *sound in factory_files.files():
            f = Path(d, f"{name}.wav")
            factory_files.wav(f, *sound)
            card[f.name] = f.read_bytes()
    card.update(factory_files.cymbals())
    return {"standard": {"bank.bin": sampleio.user_bank(gen_samples.breaks() + gen_samples.factory_set())}, "card": card}


def list_sounds(entry, limit):
    """all of them into the release's entry -> {path: bytes}"""
    files = {}
    for ed, sounds in make_sounds().items():
        entry[ed]["sounds"] = []
        for name, data in sounds.items():
            if len(data) > limit:
                fail(f"{name}: {len(data):,} B, and the apps take {limit:,} (Release.kt MAX_FILE)")
            f, digest = Path(name), sha256(data).hexdigest()
            path = f"{SOUNDS}/{re.sub(r'[^A-Za-z0-9_-]', '-', f.stem)}-{digest[:16]}{f.suffix}"
            entry[ed]["sounds"].append({"name": name, "file": {"path": path, "size": len(data), "sha256": digest}})
            files[path] = data
    return files


def files_of(release):
    """every file that the list has for a release (one from before they were in it has no sounds)"""
    for ed in EDITIONS:
        yield from (release[ed][kind] for kind in FILES)
        yield from (sound["file"] for sound in release[ed].get("sounds", []))


def build_pages(tag):
    """the FM-1's pages, from the release's own source: an app that draws with others' shows nothing, or something wrong"""
    own = ["app", "base", "clients/mirror", *(f"tools/{name}" for name in SOUND_TOOLS)]
    if subprocess.run(["git", "diff", "--quiet", tag, "--", *own], cwd=ROOT).returncode:
        fail(f"{', '.join(own)}: not all as in {tag} (git diff {tag}): a new release is published from its own source")
    subprocess.run([sys.executable, str(ROOT / "clients" / "mirror" / "build.py"), "web"], check=True)


def add(folder, version, notes, day, built, pages, tag=None):
    was = read_list(folder)
    why = ("a firmware from before 0.48 doesn't tell the app its build number" if of(version)[:2] <= UNNUMBERED else
           "everybody's app would offer a release candidate" if re.search(r"-rc\d*$", version, re.I) else None)
    if why:
        print(f"{version} isn't listed: {why}")
        return write_list(folder, was, was)
    old = next((r for r in was["releases"] if r["version"] == version), None)
    if not old and not notes:
        fail(f"{version} is new: --notes FILE says what is new in it, a sentence a line")
    if tag and not old:
        build_pages(tag)
    said, files = read_files(version, built, None if old else pages)
    build, interface = said["build"], said["interface"]
    if build is None:
        fail(f"{version}: its packages have no text \"SPOOL-8 build N interface M\", so an FM-1 with it couldn't tell the app what it runs, "
             "and would be offered the same release again and again")
    if interface != app_number("NEWEST"):
        fail(f"{version}: the firmware's interface is {interface}, the app's of this source {app_number('NEWEST')} (Release.kt, AppInterface.NEWEST)")
    at, entry, limit = folder / version, {}, app_number("MAX_FILE")
    for ed, kinds in files.items():
        entry[ed] = {}
        for kind, f in kinds.items():
            data = f.read_bytes()
            if len(data) > limit:
                fail(f"{f}: {len(data):,} B, and the apps take {limit:,} (Release.kt MAX_FILE)")
            entry[ed][kind] = {"path": f"{version}/{EDITIONS[ed][1]}-{version}{FILES[kind]}", "size": len(data), "sha256": sha256(data).hexdigest()}
    if old:
        if old["build"] != build or any(old[ed][kind] != f for ed in EDITIONS for kind, f in entry[ed].items()):
            fail(f"{version} is on the site with other files, and apps have them: this needs a version and a build number of its own")
        release = {**old, **({"notes": notes} if notes else {})}
    else:
        newest = max((r["build"] for r in was["releases"]), default=0)
        if build <= newest:
            fail(f"{version}: its build number is {build}, and the list has {newest} already: it goes up with every release")
        release = {"version": version, "build": build, "interface": interface, "date": day or date.today().isoformat(), "notes": notes, **entry}
        if at.exists():
            fail(f"{at} is there, and not in the list")
        sounds = {path: data for path, data in list_sounds(entry, limit).items() if not (folder / path).exists()}
        at.mkdir(parents=True)
        for ed, kinds in files.items():
            for kind, f in kinds.items():
                shutil.copyfile(f, folder / entry[ed][kind]["path"])
        new = sum(f.stat().st_size for f in at.iterdir())
        (folder / SOUNDS).mkdir(exist_ok=True)
        for path, data in sounds.items():
            (folder / path).write_bytes(data)
        more = f"{sum(map(len, sounds.values())) / 1e6:.2f} MB of sounds" if sounds else "the sounds that are there already"
        print(f"{version}: build {build}, interface {interface}, {new / 1e6:.2f} MB, and {more}")
    others = [r for r in was["releases"] if r["version"] != version]
    return write_list(folder, was, {**was, "releases": sorted([release, *others], key=lambda r: -r["build"])})


def check(folder, before):
    now = read_list(folder)
    if not now["serial"]:
        fail(f"no list in {folder}")
    seen = {"releases.json", "releases.sig"}
    for r in now["releases"]:
        for f in files_of(r):
            at = folder / f["path"]
            if not at.is_file() or at.stat().st_size != f["size"] or sha256(at.read_bytes()).hexdigest() != f["sha256"]:
                fail(f"{at} isn't what the list says")
            seen.add(f["path"])
    builds = [r["build"] for r in now["releases"]]
    if builds != sorted(set(builds), reverse=True):
        fail(f"the build numbers don't go down through the list: {builds}")
    there = {f.relative_to(folder).as_posix(): f.stat().st_size for f in folder.rglob("*") if f.is_file()}
    if extra := sorted(set(there) - seen):
        fail(f"not in the list: {', '.join(extra[:5])}")
    size = sum(there.values())
    if size > MOST_BYTES:
        fail(f"{folder} has {size / 1e6:.0f} MB, and its limit is {MOST_BYTES / 1e6:.0f} (MOST_BYTES): a site on GitHub Pages can have 1 GB")
    if before and (before / "releases.json").exists():
        was = read_list(before)
        for f in before.rglob("*"):
            name = f.relative_to(before)
            if f.is_file() and len(name.parts) > 1 and (not (folder / name).is_file() or (folder / name).read_bytes() != f.read_bytes()):
                fail(f"{name} was published, and has changed or gone")
        facts = lambda l: {r["version"]: {k: v for k, v in r.items() if k != "notes"} for r in l["releases"]}
        if lost := [v for v, r in facts(was).items() if facts(now).get(v) != r]:
            fail(f"the list says something else of {', '.join(lost)} than before")
        if now["serial"] < was["serial"] or now["serial"] == was["serial"] and (before / "releases.json").read_bytes() != (folder / "releases.json").read_bytes():
            fail(f"the list changed, and its number ({now['serial']}) didn't go up from {was['serial']}: the apps would keep the old one")
    print(f"releases/: {len(builds)} release(s), {size / 1e6:.1f} of {MOST_BYTES / 1e6:.0f} MB, list {now['serial']}")


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = ap.add_subparsers(dest="what", required=True)
    a = sub.add_parser("add")
    a.add_argument("folder", type=Path)
    a.add_argument("version")
    a.add_argument("--notes", type=Path)
    a.add_argument("--date")
    a.add_argument("--tag")
    a.add_argument("--built", type=Path, default=ROOT / "app" / "build")
    a.add_argument("--pages", type=Path, default=ROOT / "clients" / "mirror" / "build" / "web")
    c = sub.add_parser("check")
    c.add_argument("folder", type=Path)
    c.add_argument("--before", type=Path)
    a = ap.parse_args()
    if a.what == "check":
        return check(a.folder, a.before)
    notes = [x.strip() for x in a.notes.read_text(encoding="utf-8").splitlines() if x.strip()] if a.notes else []
    return add(a.folder, a.version, notes, a.date, a.built, a.pages, a.tag)


if __name__ == "__main__":
    main()
