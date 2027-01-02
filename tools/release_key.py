#!/usr/bin/env python3
# SPDX-License-Identifier: MPL-2.0
"""The key that signs the list of SPOOL-8's releases (tools/release_list.py makes the list), so that the app takes no other's: ECDSA on
P-256 with SHA-256. Its private half is in this Mac's login keychain, its public half in the app (RELEASE_KEYS in Signature.kt).

  tools/release_key.py make COPY.pem         a new key, into the keychain, and a copy of it in COPY.pem, to keep offline: best at once on a
                                             stick (/Volumes/STICK/spool-8-key.pem), as what was on this Mac's disk may stay in its backups
  tools/release_key.py restore COPY.pem      that copy into a keychain: another Mac's, or this one's when it lost it
  tools/release_key.py public [COPY.pem]     the lines for RELEASE_KEYS: of the keychain's keys, or of a copy
  tools/release_key.py sign RELEASES.json    signs it, into RELEASES.sig beside it, with every key of RELEASE_KEYS that is here
  tools/release_key.py check RELEASES.json   its signature, as the app checks it
  tools/release_key.py apps                  whether apps may be published: not while RELEASE_KEYS is empty

  --keychain FILE   another keychain than the login one
  --also COPY.pem   sign with this key too, one that RELEASE_KEYS has no more but apps in use still do

Signing asks for no password and shows no window while the Mac is unlocked. That is also the risk: any program that runs as you on
this Mac can read the key then. The copy is as good as the key. Nothing here ever shows the private half on the screen.

Who has the key can make a list of releases that the apps take, but still has to get it onto the site, or between the site and a phone. A
program on this Mac may do that too, as gh is signed in here: the key guards against whoever gets hold of the site or the network, not of
this Mac. When it may have got out: make another, put its line in RELEASE_KEYS in the old one's place, publish the apps, and sign with both
(--also) until the old apps are gone. To replace one that is only lost or old, leave both lines in until then.

Needs openssl (the Mac's own does) and, for the keychain, a Mac."""
import argparse
import base64
import hashlib
import os
import re
import shutil
import subprocess
import sys
import tempfile
from datetime import date
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
KEYS_FILE = ROOT / "clients/shared/src/commonMain/kotlin/com/gabrii/spool8/update/Signature.kt"
SERVICE = "SPOOL-8 releases"                                  # (the keychain's name for them; the account is the key's own, name_of)
SPKI_HEAD = bytes.fromhex("3059301306072a8648ce3d020106082a8648ce3d030107034200")     # (what a public key on P-256 begins with)
MOST_LINES = 8                                                # (Signature.kt MOST_SIGNATURES)


def fail(why):
    raise SystemExit(f"release_key: {why}")


def openssl(*args, give=b"", key=None):
    """runs it with `give` on its input and the private key, if any, on a pipe of its own, the last argument: never in a file or an argument"""
    tool = "/usr/bin/openssl" if Path("/usr/bin/openssl").exists() else shutil.which("openssl") or fail("no openssl")
    fds = ()
    if key is not None:
        r, w = os.pipe()
        os.write(w, key)
        os.close(w)
        fds, args = (r,), (*args, f"/dev/fd/{r}")
    try:
        p = subprocess.run([tool, *args], input=give, capture_output=True, pass_fds=fds)
    finally:
        for fd in fds:
            os.close(fd)
    if p.returncode:
        fail(f"openssl {args[0]} failed: {p.stderr.decode(errors='replace').strip()[:300]}")
    return p.stdout


def public_of(key):
    """a private key's public half, as RELEASE_KEYS has it"""
    der = openssl("ec", "-pubout", "-outform", "DER", give=key)
    if len(der) != 91 or not der.startswith(SPKI_HEAD):
        fail("not a key on P-256")
    return base64.b64encode(der).decode()


def name_of(public):
    """a key's short name: what it's called in the keychain"""
    return hashlib.sha256(base64.b64decode(public)).hexdigest()[:16]


def app_keys():
    """the public keys the app knows"""
    m = re.search(r"val RELEASE_KEYS: List<String> = listOf\((.*?)^\)", KEYS_FILE.read_text(encoding="utf-8"), re.S | re.M)
    if not m:
        fail(f"no RELEASE_KEYS in {KEYS_FILE}")
    lines = [re.sub(r"//.*", "", x).strip() for x in m[1].splitlines()]
    keys = []
    for x in filter(None, lines):
        k = re.fullmatch(r'"([A-Za-z0-9+/=]+)",', x)
        if not k or len(raw := base64.b64decode(k[1])) != 91 or not raw.startswith(SPKI_HEAD):
            fail(f"RELEASE_KEYS: {x!r} isn't a line of `tools/release_key.py public`")
        keys.append(k[1])
    return keys


def line(public, what):
    return f'    "{public}", // {what}'


# ---- the keychain. Its own program reads it, and is the one that the item lets in without asking

def security(*args, give=None):
    if sys.platform != "darwin":
        fail("the keychain is a Mac's: --also COPY.pem signs without it")
    return subprocess.run(["/usr/bin/security", *args], input=give, capture_output=True, text=True, timeout=60)


def store(key, keychain):
    """into the keychain, unless it's there"""
    public = public_of(key)
    name = name_of(public)
    if stored(name, keychain) is None:
        text = base64.b64encode(key).decode()
        # (the command on its input, as other programs see arguments)
        where = f' "{keychain}"' if keychain else ""
        p = security("-i", give=f'add-generic-password -a {name} -s "{SERVICE}" -l "{SERVICE}" -D "signing key" '
                                f'-j "{public}" -T /usr/bin/security -w {text}{where}\n')
        if stored(name, keychain) != key:
            fail(f"the keychain didn't take it: {(p.stderr or p.stdout).strip()[:300]}")
    return public


def stored(name, keychain):
    """a private key from the keychain, or None"""
    p = security("find-generic-password", "-a", name, "-s", SERVICE, "-w", *([keychain] if keychain else []))
    if p.returncode == 44:                                    # (errSecItemNotFound)
        return None
    if p.returncode:
        fail(f"the keychain didn't give it: {p.stderr.strip()[:300]}")
    return base64.b64decode(p.stdout.strip())


# ---- what is asked

def read_copy(path):
    text = Path(path).read_bytes()
    m = re.search(rb"-----BEGIN EC PRIVATE KEY-----.*?-----END EC PRIVATE KEY-----\n?", text, re.S)
    return m[0] if m else fail(f"{path}: no key of `tools/release_key.py make`")


def make(copy, keychain):
    copy = Path(copy).resolve()
    if copy.exists():
        fail(f"{copy} is there already")
    if subprocess.run(["git", "-C", str(copy.parent), "rev-parse", "--git-dir"], capture_output=True).returncode == 0:
        fail(f"{copy} would be in a git repository: give it another folder")
    key = openssl("ecparam", "-name", "prime256v1", "-genkey", "-noout")
    public = public_of(key)
    words = (f"The key that signs SPOOL-8's list of releases, made on {date.today().isoformat()}.\n"
             "Whoever has this can sign a list that the apps take for SPOOL-8's own. Keep it offline: on paper, or on a stick in a\n"
             "drawer. Back into a keychain, from a file with these lines: tools/release_key.py restore FILE\n"
             f"Its public half: {public}\n\n").encode()
    with open(os.open(copy, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600), "wb") as f:
        f.write(words + key)
    if read_copy(copy) != key:
        fail(f"{copy} isn't what was written")
    store(key, keychain)
    print(f"made, and in the keychain as \"{SERVICE}\", {name_of(public)}\n"
          f"its copy: {copy}\n  keep it offline, on a stick or printed, and nowhere on this Mac\n"
          f"for RELEASE_KEYS in {KEYS_FILE.name}:\n{line(public, f'{date.today():%Y-%m}')}")


def sign(path, keychain, also):
    path = Path(path)
    data = path.read_bytes()
    keys = app_keys()
    if not keys and not also:
        fail("RELEASE_KEYS is empty, so the app checks no signature yet: make a key first")
    private = [read_copy(f) for f in also]
    if keys and sys.platform == "darwin":
        private += [k for k in (stored(name_of(p), keychain) for p in keys) if k]
    if not private:
        fail("none of RELEASE_KEYS is in this keychain: tools/release_key.py restore COPY.pem")
    sig = path.with_suffix(".sig")
    before = sig.read_text().split() if sig.exists() else []
    lines = []
    for public, key in {public_of(k): k for k in private}.items():
        lines.append(next((x for x in before if fits(public, x, data)), None)      # (signed already)
                     or base64.b64encode(openssl("dgst", "-sha256", "-sign", give=data, key=key)).decode())
    # (the last list's signatures after this one's: whoever still gets that list from a cache has them too)
    sig.write_text("\n".join((lines + [x for x in before if x not in lines])[:MOST_LINES]) + "\n")
    check(path)


def check(path):
    path = Path(path)
    data, keys = path.read_bytes(), app_keys()
    sig = path.with_suffix(".sig")
    if not keys:
        fail("RELEASE_KEYS is empty: the app checks no signature")
    if not sig.exists():
        fail(f"no {sig}")
    for n, signature in enumerate(sig.read_text().split()[:MOST_LINES]):
        for public in keys:
            if fits(public, signature, data):
                return print(f"{path.name}: signed with {name_of(public)}")
    fail(f"{path}: none of its signatures is over this list with a key of RELEASE_KEYS")


def fits(public, signature, data):
    with tempfile.TemporaryDirectory() as tmp:
        pem, sig = Path(tmp) / "key.pem", Path(tmp) / "sig"
        pem.write_text(f"-----BEGIN PUBLIC KEY-----\n{public}\n-----END PUBLIC KEY-----\n".replace(public, "\n".join(re.findall(".{1,64}", public))))
        sig.write_bytes(base64.b64decode(signature))
        tool = "/usr/bin/openssl" if Path("/usr/bin/openssl").exists() else shutil.which("openssl")
        p = subprocess.run([tool, "dgst", "-sha256", "-verify", str(pem), "-signature", str(sig)], input=data, capture_output=True)
        return p.returncode == 0


def apps():
    if not app_keys():
        fail("no app may be published yet: RELEASE_KEYS in Signature.kt is empty, so it would take a list of releases that anybody "
             "made. tools/release_key.py make COPY.pem makes the key and says what goes there")
    print(f"apps may be published: they know {len(app_keys())} key(s)")


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("what", choices=("make", "restore", "public", "sign", "check", "apps"))
    ap.add_argument("file", nargs="?")
    ap.add_argument("--keychain", help="another keychain than the login one")
    ap.add_argument("--also", action="append", default=[], metavar="COPY.pem", help="sign with this key too")
    a = ap.parse_args()
    if not a.file and a.what in ("make", "restore", "sign", "check"):
        ap.error(f"{a.what} needs a file")
    if a.what == "make":
        make(a.file, a.keychain)
    elif a.what == "restore":
        public = store(read_copy(a.file), a.keychain)
        print(f"in the keychain as \"{SERVICE}\", {name_of(public)}" + ("" if public in app_keys() else ": not in RELEASE_KEYS, where it goes as\n" + line(public, "")))
    elif a.what == "public":
        here = [public_of(read_copy(a.file))] if a.file else [k for k in app_keys() if stored(name_of(k), a.keychain)]
        print("\n".join(line(k, name_of(k)) for k in here) or "none of RELEASE_KEYS is in this keychain")
    elif a.what == "sign":
        sign(a.file, a.keychain, a.also)
    elif a.what == "check":
        check(a.file)
    else:
        apps()


if __name__ == "__main__":
    main()
