# SPDX-License-Identifier: MPL-2.0
"""The simulator driven a line at a time, for projects_test.py: its script through a pipe, what it prints through a
terminal (so it is not held back)"""
import os, pty, struct, subprocess


class PowerCut(Exception):
    pass


class Sim:
    """binary run with a script that is written as we go. nor: the flash's file (NAME_host_nor), card: the card's image"""
    def __init__(self, binary, out, nor=None, card=None, env=None, boot=300):
        e = {k: v for k, v in os.environ.items() if not k.startswith("FM1B_")}
        e.update(env or {})
        if nor:
            e["FM1B_NOR"] = nor
        if card:
            e["FM1B_SD_IMAGE"] = card
        m, s = pty.openpty()
        self.p = subprocess.Popen([binary, "/dev/stdin", out], stdin=subprocess.PIPE, stdout=s, stderr=s, env=e)
        os.close(s)
        self.fd, self.buf, self.ble, self.log = m, b"", 0, []
        if boot:
            self.do(f"wait {boot}")

    def do(self, *lines):
        """the lines run; what they printed. A FAIL, or the program's end, is an error; a power cut: PowerCut"""
        try:
            self.p.stdin.write(("\n".join(lines) + "\nexpect store_tries >-7777\n").encode())
            self.p.stdin.flush()
        except BrokenPipeError:
            pass
        while b"(>-7777)" not in self.buf:
            try:
                b = os.read(self.fd, 65536)
            except OSError:
                b = b""
            if not b:
                rc = self.p.wait()
                text = self.buf.decode(errors="replace")
                self.close()
                if rc == 75:
                    raise PowerCut(text)
                raise AssertionError(f"the simulator ended, {rc}: {text[-3000:]}")
            self.buf += b
        t, self.buf = self.buf.split(b"(>-7777)", 1)
        self.buf = self.buf.lstrip(b"\r\n")
        t = [x for x in t.decode(errors="replace").replace("\r", "").split("\n")[:-1] if x]
        for x in t:
            if "FAIL" in x:
                raise AssertionError(f"{x}   after {lines[0][:80]} ..")
        return t

    def value(self, what):
        """expect's value of what (a number)"""
        for x in self.do(f"expect {what} >-99999999"):
            if f" {what} " in x:
                return int(x.split("==")[1].split()[0])
        raise AssertionError(what)

    def frames(self, *lines):
        return [bytes.fromhex(x.split("<")[1]) for x in self.do(*lines, "sysex_out") if x.startswith("  sysex<")]

    def wire(self, f, ms=400):
        """a frame to it, its answers: the transport of loom_projects.App"""
        got = self.frames(("sysex_ble " if self.ble else "sysex ") + f.hex())
        while not got and ms > 0:
            got = self.frames("wait 5")
            ms -= 5
        return got

    def close(self):
        if self.fd is None:
            return
        self.p.stdin.close() if self.p.poll() is None else None
        try:
            while os.read(self.fd, 65536):
                pass
        except OSError:
            pass
        os.close(self.fd)
        self.fd = None
        self.p.wait()

    def __enter__(self):
        return self

    def __exit__(self, *a):
        self.close()


def store_read(path, nobj=None):
    """storesave's file: [each object's bytes, b"" for none]"""
    b, at, o = open(path, "rb").read(), 0, []
    while at < len(b):
        n = struct.unpack_from("<i", b, at)[0]
        o.append(b[at + 4:at + 4 + max(n, 0)])
        at += 4 + max(n, 0)
    return o
