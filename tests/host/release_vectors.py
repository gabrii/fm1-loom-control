#!/usr/bin/env python3
# SPDX-License-Identifier: MPL-2.0
"""The signed lists that the app's tests check (clients/shared/src/commonTest, update/SignedList.kt), signed by tools/release_key.py's own code
with keys made for it and thrown away. Run again only when the list's format or the signatures' changes:

  python3 tests/host/release_vectors.py"""
import base64
import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools"))
import release_key as rk  # noqa: E402

OUT = ROOT / "clients/shared/src/commonTest/kotlin/com/gabrii/spool8/update/SignedList.kt"


def file(path, size):
    return {"path": path, "size": size, "sha256": f"{size:064x}"}


def sound(name, path, size):
    return {"name": name, "file": file(f"sounds/{path}", size)}


def edition(version, name):
    return {"firmware": file(f"{version}/{name}-{version}.fwsc", 723732), "resources": file(f"{version}/{name}-{version}-res.bin", 88412),
            "core": file(f"{version}/{name}-{version}-pages.wasm", 253802), "later": {"a": 1}}


def release(version, build, interface, **sounds):
    """(without sounds, as one from before they were in the list)"""
    of = lambda ed, name: {**edition(version, name), **({"sounds": sounds[ed]} if sounds else {})}
    return {"version": version, "build": build, "interface": interface, "date": "2027-01-31", "notes": ["Chords of eight notes, “à la carte”."],
            "standard": of("standard", "spool-8"), "card": of("card", "spool-8-sd"), "more": [1, 2]}


def main():
    keys = [rk.openssl("ecparam", "-name", "prime256v1", "-genkey", "-noout") for _ in range(2)]
    newest = release("0.49", 50, 2, standard=[sound("bank.bin", "bank-467b1ebb6704b93d.bin", 202438)],
                     card=[sound("orch hit.wav", "orch-hit-00000000000062ac.wav", 25260), sound("9hh.csp", "9hh-0000000000004a4c.csp", 19020)])
    text = json.dumps({"format": 1, "serial": 7, "releases": [newest, release("0.48-2", 49, 1), release("0.48", 48, 1)], "extra": "x"}, ensure_ascii=False)
    sign = lambda k: rk.openssl("dgst", "-sha256", "-sign", give=text.encode(), key=k)
    first, second, short = sign(keys[0]), sign(keys[1]), sign(keys[0])
    while short[3] >= 32:                                 # (one of 256 has a number that is a byte shorter)
        short = sign(keys[0])
    b64 = lambda b: base64.b64encode(b).decode()
    q = '"""'
    OUT.write_text(f'''package com.gabrii.spool8.update

/** A list as tools/release_list.py writes it, with more in it than this app knows, and its signatures (tests/host/release_vectors.py). */
internal object SignedList {{
    const val KEY = "{rk.public_of(keys[0])}"
    const val OTHER_KEY = "{rk.public_of(keys[1])}"
    const val SIGNATURE = "{b64(first)}"
    const val OTHER_SIGNATURE = "{b64(second)}"

    /** [KEY]'s too, its first number a byte shorter than most. */
    const val SHORT_SIGNATURE = "{b64(short)}"
    const val TEXT = {q}{text}{q}
}}
''', encoding="utf-8")


if __name__ == "__main__":
    main()
