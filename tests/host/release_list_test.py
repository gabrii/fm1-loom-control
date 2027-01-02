# SPDX-License-Identifier: MPL-2.0
"""tools/release_list.py and tools/release_key.py: releases of made-up packages into a folder, what they refuse, and the signature, with keys
made here and, on a Mac, a keychain of its own that is gone afterwards (never the login one)."""
import base64
import contextlib
import io
import json
import os
import re
import shutil
import struct
import subprocess
import sys
import tempfile
import zlib
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools"))
import release_key as rk  # noqa: E402
import release_list as rl  # noqa: E402

fwsc = rl.fwsc
fwsc.sdk_file = lambda rel: bytes(range(64)) * 8                      # (the SDK's files, which aren't what is tested)
made_by_the_tool, sounds = rl.make_sounds, {"standard": {"bank.bin": b"the bank"}, "card": {"orch hit.wav": b"a hit", "9hh.csp": b"a hat"}}
rl.make_sounds = lambda: sounds
fails = []


def check(ok, what):
    print(f"{what:<86} {'ok' if ok else 'FAIL'}")
    if not ok:
        fails.append(what)


def said(work, *args):
    """what it prints, or why it refuses"""
    out = io.StringIO()
    try:
        with contextlib.redirect_stdout(out):
            work(*args)
    except SystemExit as e:
        return f"refused: {e}"
    return out.getvalue()


def region(text):
    head = struct.pack("<3I", 0x31534552, len(text), zlib.crc32(text)).ljust(28, b"\0")
    return head + struct.pack("<I", zlib.crc32(head)) + text


def package(version, card=False, numbers="SPOOL-8 build 48 interface 1", res=b"fonts", name=b"SPOOL-8\0", product=None):
    n = [int(x) for x in re.match(r"[\d.]+", version)[0].split(".")] + [0, 0]
    product = product or ("FM-1_16" if card else "FM-1_10") + "%02d%02d%02d" % tuple(n[:3])
    app = b"\1code\0" + name + (b"LOOM-8 SD %s\0" % version.upper().encode() if card else b"") + b"LOOM-8 %s\0" % version.upper().encode() + numbers.encode() + b"\0more"
    return fwsc.ufw(fwsc.flash_image(app, fwsc.KEY), b"FELUCCA-LOADER-1" * 9, product, region(res), 0xB3000)


IDS = {"std": b"SPOOL-8 pages 03921\0", "card": b"SPOOL-8 pages 15142\0"}


def build(at, version, numbers="SPOOL-8 build 48 interface 1", std=None, card=None):
    """what the builds leave behind: app/build and clients/mirror/build/web"""
    at.mkdir(exist_ok=True)
    for stem, raw in (("loom", std or package(version, False, numbers)), ("loom-card", card or package(version, True, numbers))):
        (at / f"{stem}-{version}.fwsc").write_bytes(raw)
        (at / f"{stem}-{version}-res.bin").write_bytes(region(b"fonts"))
    for ed in ("std", "card"):
        (at / f"mirror_{ed}.wasm").write_bytes(b"\0asm\1\0\0\0 " + b" ".join(rl.CORE) + IDS[ed] + ed.encode() + version.encode())


def copy_of(folder, to):
    subprocess.run(["cp", "-R", str(folder), str(to)], check=True)
    return to


def real_sounds(work):
    """the tool's own: what the app puts on an FM-1, against what the site's installers do"""
    made = made_by_the_tool()
    sys.path.insert(0, str(ROOT / "tools"))
    import factory_files
    import gen_samples
    import sampleio
    (name, bank), = made["standard"].items()
    check(len(bank) <= sampleio.BANK_SIZE and max(map(len, (bank, *made["card"].values()))) <= rl.app_number("MAX_FILE"),
          f"LOOM-8's own sounds: {name} fits the FM-1's sample bank ({len(bank):,} of {sampleio.BANK_SIZE:,} B)")
    check({*made["card"]} == {*(f"{n}.wav" for n in gen_samples.names()), *(f"9{n}.csp" for n in factory_files.CYMBALS)}, "the card's: every factory row's, and the 909 cymbals")
    if node := shutil.which("node"):
        for of, samples in (("breaks", gen_samples.breaks()), ("factory", gen_samples.factory_set()), ("bank", None)):
            (work / f"{of}.bin").write_bytes(sampleio.user_bank(samples) if samples else bank)
        code = f"""import {{ readFileSync }} from "fs";
            const {{ keptOf, factoryOf, build }} = await import("{(ROOT / 'app/web/samples/loom_samples.js').as_uri()}");
            const read = (name) => new Uint8Array(readFileSync("{work}/" + name + ".bin"));
            const img = build([...keptOf(read("breaks")), ...factoryOf(read("factory"))]).img;
            process.exit(Buffer.compare(Buffer.from(img), Buffer.from(read("bank"))) ? 1 : 0);"""
        check(subprocess.run([node, "--input-type=module", "-e", code]).returncode == 0, "the bank is the one that the site's installer makes for an FM-1 without samples")


def key_tests():
    one, two, doc, sig = tmp / "key1.pem", tmp / "key2.pem", site / "releases.json", site / "releases.sig"
    signing = lambda also=(): said(rk.sign, doc, chain, list(also) or ([] if mac else [one]))
    knows()
    free = said(rk.apps, doc)
    check(free.startswith("warning: nothing is signed yet") and free.count("\n") == 1, "no key yet: apps may be published, with a warning in one line")
    check(said(rk.apps, tmp / "none.json") == free, "and before there is a list")
    check(said(rk.sign, doc, chain, []) == "releases.json: not signed\n" == said(rk.check, doc) and not sig.exists(), "the list goes out without a signature")
    made = []
    for n in (1, 2):
        copy = tmp / f"key{n}.pem"
        got = said(rk.make, copy, chain)
        public = rk.public_of(rk.read_copy(copy))
        made.append(public)
        check(public in got and "PRIVATE" not in got and oct(copy.stat().st_mode)[-3:] == "600", f"key {n}: made, its public half said, its copy only mine to read")
    check("is there already" in said(rk.make, tmp / "key1.pem", chain), "a copy is never written over")
    check("git repository" in said(rk.make, ROOT / "build-key.pem", chain) and not (ROOT / "build-key.pem").exists(), "and never into a repository")
    check("goes there first" in signing([one]), "a key that the app doesn't know yet: nothing is signed with it")
    knows(made[0])
    check("1 key(s)" in said(rk.apps, doc), "a key in the app: apps may be published, and the list isn't signed yet")
    check("isn't signed" in said(rk.check, doc), "a list without a signature: refused")
    check(rk.name_of(made[0]) in signing() and len(sig.read_text().split()) == 1, "signed" + (" with the keychain's key, without a question" if mac else ""))
    check("1 key(s)" in said(rk.apps, doc), "the list is signed, by a key of the app's: apps may be published")
    once = sig.read_bytes()
    for keys, what in (((), "no key"), ((made[1],), "only another key")):
        knows(*keys)
        no = [said(rk.apps, doc), *([] if keys else [signing([]) if mac else said(rk.sign, doc, chain, []), said(rk.check, doc)])]
        check(all(x.startswith("refused") and "signed already" in x for x in no) and sig.read_bytes() == once, f"back to a source with {what}: refused")
    site_has = {"releases.json": doc.read_bytes(), "releases.sig": once}
    asked, rk.on_site = rk.on_site, lambda name: site_has.get(name)
    check("signed already" in said(rk.apps, None), "the same when it is the site that is asked")
    knows(made[0])
    check("1 key(s)" in said(rk.apps, None) and rk.name_of(made[0]) in said(rk.check, None), "and with the key: as it should be")
    knows()
    del site_has["releases.sig"]
    check(said(rk.apps, None) == free and "not signed" in said(rk.check, None), "a site whose list isn't signed")
    site_has.clear()
    check(said(rk.apps, None) == free and "no list yet" in said(rk.check, None), "a site without a list")

    def offline(name):
        raise OSError("no route")
    rk.on_site = offline
    check("can't be reached" in (got := said(rk.apps, None)) and not got.startswith("refused") and said(rk.check, None).startswith("refused"), "no network: said")
    rk.on_site = asked
    knows(made[0])
    check(signing() and sig.read_bytes() == once, "asked again: it is signed already")
    check(said(rl.check, site, before).startswith("releases/"), "the signature isn't taken for a file too many")
    doc.write_bytes(text)
    check("none of its signatures" in said(rk.check, doc), "another list with that signature: refused")
    signing()
    check(len(sig.read_text().split()) == 2, "signed again: the list before keeps its signature beside it")
    knows(made[1])
    if mac:
        security("delete-generic-password", "-a", rk.name_of(made[1]), "-s", rk.SERVICE, chain)
        check("none of RELEASE_KEYS is in this keychain" in signing(), "a key that this keychain hasn't: said")
        said_back = said(lambda: print(rk.store(rk.read_copy(two), chain)))
        check(made[1] in said_back and rk.name_of(made[1]) in signing(), "back from its copy: signs again")
    sig.unlink()
    signing([one])
    knows(made[0])
    a = said(rk.check, doc)
    knows(made[1])
    check(rk.name_of(made[0]) in a and (not mac or rk.name_of(made[1]) in said(rk.check, doc)), "signed with two: apps with either key take it")
    knows(base64.b64encode(rk.SPKI_HEAD + b"\4" + b"\xff" * 64).decode(), made[0])
    check("2 key(s)" in said(rk.apps, doc), "a key with // in it is no comment")
    knows("AAAA")
    check("isn't a line of" in said(rk.apps, doc), "a line that is no key: said")


with tempfile.TemporaryDirectory() as tmp:
    tmp = Path(tmp)
    site, built = tmp / "releases", tmp / "built"
    add = lambda version, notes=("New.",): said(rl.add, site, version, list(notes), "2027-01-31", built, built)
    the_list = lambda: json.loads((site / "releases.json").read_text())

    # ---- the first ones
    check("isn't listed" in add("0.47-4") and the_list()["releases"] == [] and the_list()["serial"] == 1, "0.47-4: not listed, and a list with nothing in it")
    check("stays as it was" in add("0.47-4") and the_list()["serial"] == 1, "again: the same list")
    build(built, "0.48")
    check("--notes" in add("0.48", ()), "a new release without what is new in it: refused")
    first = add("0.48")
    r = the_list()["releases"][0]
    check("MB of sounds" in first and "build 48, interface 1" in first and (r["version"], r["build"], r["interface"], r["date"]) == ("0.48", 48, 1, "2027-01-31"), "0.48: its numbers, read in the packages")
    check(sorted(f.name for f in (site / "0.48").iterdir()) == ["spool-8-0.48-pages.wasm", "spool-8-0.48-res.bin", "spool-8-0.48.fwsc",
          "spool-8-sd-0.48-pages.wasm", "spool-8-sd-0.48-res.bin", "spool-8-sd-0.48.fwsc"], "its six files")
    bank, (hit, hat) = r["standard"]["sounds"][0], r["card"]["sounds"]
    check((bank["name"], hit["name"], hat["name"]) == ("bank.bin", "orch hit.wav", "9hh.csp") and hit["file"]["size"] == 5
          and re.fullmatch(r"sounds/orch-hit-[0-9a-f]{16}\.wav", hit["file"]["path"]) and hit["file"]["path"][-20:-4] == hit["file"]["sha256"][:16]
          and (site / hit["file"]["path"]).read_bytes() == b"a hit", "LOOM-8's own sounds, by their names on the card, in files with their sums in the name")
    check((site / r["card"]["firmware"]["path"]).read_bytes() == (built / "loom-card-0.48.fwsc").read_bytes(), "SPOOL-8 SD's are the card build's")
    kt = (ROOT / "clients/shared/src/commonTest/kotlin/com/gabrii/spool8/update/SignedList.kt").read_text(encoding="utf-8")
    app = json.loads(re.search(r'TEXT = """(.*?)"""', kt, re.S)[1])
    check({*r} == {*app["releases"][0]} - {"more"} and {*r["card"]} == {*app["releases"][0]["card"]} - {"later"} and {*the_list()} == {*app} - {"extra"}
          and {*r["card"]["core"]} == {*app["releases"][0]["card"]["core"]} and {*hit} == {*app["releases"][0]["card"]["sounds"][0]}, "the list has the fields of the one that the app's tests read")
    text = (site / "releases.json").read_bytes()
    (built / "mirror_std.wasm").write_bytes(b"what the source makes of it by now")
    check("stays as it was" in add("0.48", ()) and (site / "releases.json").read_bytes() == text, "the same release again, from a later source: nothing changes")
    check("list 3" in add("0.48", ("Better words.",)) and the_list()["releases"][0]["notes"] == ["Better words."], "with other words: the list only, and its number goes up")
    build(built, "0.49", "SPOOL-8 build 49 interface 1")
    sounds = {**sounds, "card": {**sounds["card"], "orch hit.wav": b"a better hit"}}
    add("0.49")
    check([x["version"] for x in the_list()["releases"]] == ["0.49", "0.48"] and "2 release(s)" in said(rl.check, site, None), "0.49: before it, and all of it checks")
    new, old = the_list()["releases"]
    check(len([*(site / "sounds").iterdir()]) == 4 and new["standard"]["sounds"] == old["standard"]["sounds"] and new["card"]["sounds"][1] == hat
          and new["card"]["sounds"][0]["file"]["path"] != hit["file"]["path"] and old["card"]["sounds"][0] == hit, "a sound that changed is there twice, the others once")
    build(built, "0.49-2", "SPOOL-8 build 50 interface 1")
    again = said(rl.add, copy_of(site, tmp / "again"), "0.49-2", ["New."], "2027-01-31", built, built)
    check("the sounds that are there already" in again and len([*(tmp / "again/sounds").iterdir()]) == 4, "a release with the same sounds brings none")

    check("isn't listed" in add("0.50-rc1") and len(the_list()["releases"]) == 2, "a release candidate: not listed, and no reason to stop")

    # ---- what isn't a release
    before = copy_of(site, tmp / "before")
    for what, why, version, numbers, std, card in (
        ("a build number that didn't go up", "goes up with every release", "0.50", "SPOOL-8 build 49 interface 1", None, None),
        ("no build number in the firmware", "no text", "0.50", "", None, None),
        ("an interface that isn't this app's", "interface is 2", "0.50", "SPOOL-8 build 50 interface 2", None, None),
        ("LOOM-8's own package", "isn't SPOOL-8", "0.50", "", package("0.50", name=b"LOOM-8\0"), None),
        ("the editions' packages swapped", "it is 0.50, card", "0.50", "", package("0.50", True), package("0.50")),
        ("editions of two builds", "other numbers", "0.50", "", package("0.50"), package("0.50", True, "SPOOL-8 build 51 interface 1")),
        ("another version inside", "it is 0.51", "0.50", "", package("0.51"), None),
        ("an identity of another version", "but version 0.50", "0.50", "", package("0.50", product="FM-1_10004900"), None),
        ("a development build", "no release's", "0.50", "", package("0.50", product="FM-1_1000"), None),
        ("the resources of another", "not the resources", "0.50", "", package("0.50", res=b"other"), None),
        ("a package cut off", "cut off", "0.50", "", package("0.50")[:-300], None),
        ("a package with a byte changed", "damaged (part 0)", "0.50", "", (lambda b: b[:5000] + bytes([b[5000] ^ 1]) + b[5001:])(package("0.50")), None),
    ):
        build(built, version, numbers, std, card)
        got = add(version)
        check(got.startswith("refused") and why in got, f"refused: {what}")
    build(built, "0.50", "SPOOL-8 build 50 interface 1")
    (built / "mirror_card.wasm").write_bytes((built / "mirror_std.wasm").read_bytes())
    check("same pages" in add("0.50"), "refused: one core for both editions")
    (built / "mirror_card.wasm").write_bytes(b"<html>")
    check("not the FM-1's pages" in add("0.50"), "refused: a core that is none")
    build(built, "0.50", "SPOOL-8 build 50 interface 1")
    good = (built / "mirror_std.wasm").read_bytes()
    (built / "mirror_std.wasm").write_bytes(good.replace(b"mir_left", b"mir_lost"))
    check("not the FM-1's pages" in add("0.50"), "refused: a core without one of the functions that the apps call")
    (built / "mirror_std.wasm").write_bytes(good.replace(IDS["std"], b""))
    check("whose values" in add("0.50"), "refused: a core that doesn't say whose values it draws")
    tells = lambda card, n: package("0.50", card, "SPOOL-8 build 50 interface 1\0SPOOL-8 pages " + n)
    build(built, "0.50", std=tells(False, "03921"), card=tells(True, "03921"))
    got = add("0.50")
    check("pages of another firmware" in got and "15142" in got and "loom-card-0.50.fwsc has 3921" in got, "refused: the pages of another firmware")
    build(built, "0.50", std=tells(False, "03921"), card=tells(True, "15142"))
    check("isn't checked" not in said(rl.read_files, "0.50", built, built), "and the firmware's own pages aren't")
    build(built, "0.48", "SPOOL-8 build 52 interface 1")
    check("is on the site with other files" in add("0.48"), "refused: other files for a version that is out")
    check(said(rl.check, site, before).startswith("releases/: 2") and not (site / "0.50").exists(), "none of them left anything behind")

    # ---- what was published stays
    def spoilt(what, why, do):
        at = copy_of(before, tmp / "spoilt")
        do(at)
        got = said(rl.check, at, before)
        check(got.startswith("refused") and why in got, f"refused: {what}")
        subprocess.run(["rm", "-r", str(at)], check=True)

    def other(at, work, serial=0):
        now = json.loads((at / "releases.json").read_text())
        work(now)
        now["serial"] += serial
        (at / "releases.json").write_text(json.dumps(now))

    spoilt("a file that isn't the list's", "isn't what the list says", lambda at: (at / "0.48/spool-8-0.48.fwsc").write_bytes(b"x"))
    spoilt("a file of an old release gone", "isn't what the list says", lambda at: (at / "0.48/spool-8-0.48.fwsc").unlink())
    spoilt("a file that isn't in the list", "not in the list", lambda at: (at / "0.48/more").write_bytes(b"x"))
    spoilt("a sound that isn't in the list", "not in the list", lambda at: (at / "sounds/more.wav").write_bytes(b"x"))
    spoilt("a sound that changed", "isn't what the list says", lambda at: (at / hit["file"]["path"]).write_bytes(b"A hit"))
    spoilt("a sound of an old release gone", "isn't what the list says", lambda at: (at / hit["file"]["path"]).unlink())

    def without(at):
        other(at, lambda l: l["releases"].pop(), 1)
        subprocess.run(["rm", "-r", str(at / "0.48"), str(at / hit["file"]["path"])], check=True)
    spoilt("an old release gone, from the list too", "has changed or gone", without)
    spoilt("an old release's number changed", "something else of 0.48", lambda at: other(at, lambda l: l["releases"][1].update(build=47), 1))
    spoilt("a list that changed and has the same number", "didn't go up", lambda at: other(at, lambda l: l["releases"][1].update(notes=["x"])))

    def without_sounds(at):
        other(at, lambda l: [l["releases"][1][ed].pop("sounds") for ed in rl.EDITIONS])
        (at / hit["file"]["path"]).unlink()
    late = copy_of(before, tmp / "late")
    without_sounds(late)
    was = copy_of(late, tmp / "late_before")
    build(built, "0.48")
    said(rl.add, late, "0.48", ["Better words still."], "2027-01-31", built, built)
    check(said(rl.check, late, was).startswith("releases/: 2") and "sounds" not in json.loads((late / "releases.json").read_text())["releases"][1]["card"],
          "a list from before it had sounds: still good, and what it says of an old release stays")
    real_sounds(tmp)

    # ---- the key and the signature
    rk.KEYS_FILE = tmp / "Signature.kt"
    knows = lambda *keys: rk.KEYS_FILE.write_text("val RELEASE_KEYS: List<String> = listOf(\n" + "".join(rk.line(k, "a key") + "\n" for k in keys) + ")\n")
    mac = sys.platform == "darwin"
    chain = str(tmp / "test.keychain") if mac else None
    security = lambda *args: subprocess.run(["security", *args], check=True, capture_output=True).stdout
    if mac:
        for args in (("create-keychain", "-p", "x"), ("set-keychain-settings",), ("unlock-keychain", "-p", "x")):
            security(*args, chain)
    else:                                                             # (without a keychain only the copies are tested)
        rk.store = lambda key, keychain: rk.public_of(key)
    try:
        key_tests()
    finally:
        if mac:
            security("delete-keychain", chain)
            check(b"test.keychain" not in security("list-keychains"), "that keychain isn't left among the Mac's")

print("release list and key:", f"FAILED: {'; '.join(fails)}" if fails else "ok")
sys.exit(1 if fails else 0)
