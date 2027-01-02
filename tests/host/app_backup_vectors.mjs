// SPDX-License-Identifier: MPL-2.0
// What the website's own code makes of backups, for the companion app's tests (its port is clients/shared's backup/ and
// projects/UsbProjects.kt): files, what is in them, what is said of each damaged one, and what the page and the
// firmware's own backup.c (tests/host/backup_device.c) say to each other. Writes Kotlin: BackupVectors.kt.
//   tests/host/app_backup.sh [--write]     makes what this needs, and checks or writes the file
//   node tests/host/app_backup_vectors.mjs DEVICE DEVICE_NO_ROOM STANDARD.loom8 SD.loom8 NO_CARD.loom8 OUT.kt [PYTHON]
import { execFileSync, spawn } from "node:child_process";
import { mkdtempSync, readFileSync, writeFileSync } from "node:fs";
import { createInterface } from "node:readline";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { FakeFM1 } from "./fake_fm1.mjs";

const [DEVICE, NO_ROOM, STANDARD, SD, NO_CARD, OUT] = process.argv.slice(2), PY = process.argv[8] || "python3";
const bytes = (f) => Uint8Array.from(readFileSync(f)), same = (a, b) => Buffer.compare(Buffer.from(a), Buffer.from(b)) === 0;

// ---- the page's code as SPOOL-8's site has it, its card's files on link.card
const js = execFileSync(PY, ["-c", `
import re, sys
sys.path.insert(0, "tools")
import make_pages, make_installer_pages
page = make_installer_pages.our_name(make_pages.backup_tools()["backup/index.html"])
sys.stdout.write(re.search(r"// --- backup protocol: begin[^\\n]*\\n(.*?)\\n// one MIDI in/out pair", page, re.S).group(1))`],
  { encoding: "utf8", maxBuffer: 1 << 26 }).replaceAll("new CardFiles(link)", "link.card");
const { PB, EXTRAS } = new Function(`${js}\nreturn { PB, EXTRAS };`)();
const L = new Function(readFileSync("app/web/samples/loom_samples.js", "utf8").replace(/^export\s+/gm, "").replace(/^import .*?;\n/gm, "") +
  "\nreturn { BANK_HDR, BANK_SIZE, E_FACTORY, E_WT, userBank, parseHeader, pack7, unpack7, crc32, cutBytes };")();
const STD_ID = "FM-1_10004300", SD_ID = "FM-1_16004300", P = EXTRAS.pick(STD_ID).parts, PSD = EXTRAS.pick(SD_ID).parts;
const crc = (b) => PB.crc32(b);

// ---- the files
const wave = (n, f) => Int16Array.from({ length: n }, (_, i) => Math.round(20000 * Math.sin(i * f) * Math.sin(i / n * Math.PI)));
const bank = L.userBank([
  { name: "piano", s: wave(301, 0.31), root: 57, loop: [40, 300], bars: 0, rate: 22050 },
  { name: "own kick", s: wave(200, 1.3), root: 0, loop: null, bars: 0, rate: 11025, flags: L.E_FACTORY },
  { name: "table", adpcm: new Uint8Array(256).fill(9), flags: L.E_WT },
  { name: "a.b-c_d", s: wave(260, 0.9), root: 60, loop: null, bars: 1, rate: 16000, cuts: [0, 20000, 41000] },
]);
const files = {};
const whole = bytes(STANDARD);
files.standard = PB.join(whole, [{ tag: "LSMP", data: bank }]);
files.sd = PB.join(bytes(SD), [{ tag: "LSD1", data: Uint8Array.of(1) }]);
files.noCard = PB.join(bytes(NO_CARD), [{ tag: "LSD1", data: Uint8Array.of(1) }]);
files.version1 = bytes("tests/fixtures/presets_v10.bkp");
files.format19 = bytes("tests/fixtures/presets_v19.bkp");
files.format38 = bytes("tests/fixtures/format38.loom8");
// one project by itself, as the page saves it
const memory = (have) => {
  const m = new Map(Object.entries(have)), log = [];
  return { m, log, async stat(f) { return m.has(f) ? { size: m.get(f).length } : null; }, async read(f) { return m.get(f); },
    async write(f, d) { m.set(f, Uint8Array.from(d)); log.push(f); }, async mkdir() {} };
};
const table = (n, paths) => { const o = new Uint8Array(n * paths.length); paths.forEach((f, i) => o.set(new TextEncoder().encode(f), i * n)); return o; };
const CARD = { "/FM1/FM-1_16/TAB/PROJ2": table(256, ["", "/samples/a.wav", "/samples/gone.wav"]), "/FM1/FM-1_16/INST/PROJ2": table(232, ["/samples/keys/keys.sfz"]),
  "/samples/a.wav": new Uint8Array(1), "/samples/keys/keys.sfz": new Uint8Array(1) };
const objsOf = (f) => PB.parse(PB.split(f).image).objs, partOf = (f, k) => PB.partsOf(objsOf(f), P).find((x) => x.k === k).objs;
files.one = PB.join(PB.only(whole, P, 0, 0), (await P.save(new FakeFM1(L, bank), 0, partOf(whole, 0))).sections);
files.oneSd = PB.join(PB.only(bytes(SD), PSD, 1, 1), (await PSD.save({ card: memory(CARD) }, 1, partOf(files.sd, 1))).sections);

// ---- what is said of each one cut short anywhere, or with a bit changed anywhere: runs of places with the same words
const says = (f) => { try { PB.parse(PB.split(f).image); return ""; } catch (e) { return e.message; } };
const runs = (n, at) => {
  const out = [];
  for (let i = 0; i < n; i++) { const s = at(i), last = out[out.length - 1]; if (last && last[1] === s) last[2] = i; else out.push([i, s, i]); }
  return out.map(([from, said, to]) => [from, to, said]);
};
const broken = Object.fromEntries(["one", "oneSd", "version1"].map((k) => [k, {
  cut: runs(files[k].length, (i) => says(files[k].subarray(0, i))),
  flip: runs(files[k].length, (i) => { const b = files[k].slice(); b[i] ^= 4; return says(b); }),
}]));
const le = (v, n) => Array.from({ length: n }, (_, i) => (v >>> (8 * i)) & 0xFF);
const headed = (ver, n) => { const b = [...PB.MAGIC, ...le(ver, 2), ...le(n, 2), ...le(0, 4)]; b.push(...le(crc(b), 4)); return Uint8Array.from([...b, ...le(crc(b), 4)]); };
const refused = { "nothing": new Uint8Array(0), "text": new TextEncoder().encode("this is a text and not a backup of anything at all"),
  "version 0": headed(0, 0), "version 3": headed(3, 0), "no parts": headed(2, 24), "another's": (() => { const b = headed(2, 0); b[0] = 84; return b; })() };

// ---- one project moved, by size and sum (the SD edition's note of its slot taken out: the page leaves it, see
// clients/shared's Loom8Project.settingsFor)
const moved = [];
for (const [k, from, to] of [["standard", 0, 0], ["standard", 0, 2], ["standard", 2, 1], ["version1", 0, 1], ["format38", 0, 1], ["sd", 1, 1], ["sd", 1, 0], ["sd", 0, 2]]) {
  const b = PB.only(PB.split(files[k]).image, P, from, to), o = PB.parse(b).objs[1 + 7 * to].data;
  if (o.length && (from !== to || to === 0)) {
    const at = o.byteOffset - b.byteOffset;
    b[at + 32] &= 15;
    b.set(le(crc(b.slice(at, at + o.length)), 4), at - 4);
    b.set(le(crc(b.subarray(0, b.length - 4)), 4), b.length - 4);
  }
  moved.push([k, from, to, b.length, crc(b.subarray(0, b.length - 4))]);         // (a sum with its own bytes after it is the same for all)
}

// ---- a standard edition's samples on a card
const toCard = memory({ "/FM1/FM-1_16/TAB/CUR": new Uint8Array(8192) });
await EXTRAS.pick(SD_ID).find((x) => x.tag === "LSMP").restore({ card: toCard }, bank);
const onCard = toCard.log.map((f) => [f, toCard.m.get(f).length, crc(toCard.m.get(f))]);

// ---- the page and backup.c: every byte each of them says, as a sum
const dir = mkdtempSync(join(tmpdir(), "app-backup-"));
class Device {
  constructor(exe) {
    this.p = spawn(exe, { stdio: ["pipe", "pipe", "inherit"] });
    this.q = []; this.said = []; this.heard = []; this.waiting = [];
    createInterface({ input: this.p.stdout }).on("line", (l) => {
      if (l === "ok") this.waiting.shift()?.();
      else { const m = [...Buffer.from(l.slice(3), "hex")]; this.q.push(m); this.said.push(...m); }
    });
    this.last = new Promise((r) => this.waiting.push(r));          // (its first "ok": it listens)
  }
  line(l) { const before = this.last; this.last = new Promise((r) => this.waiting.push(r)); this.p.stdin.write(l + "\n"); return before.then(() => this.last); }
  send(m) { this.heard.push(...m); this.line("sx " + Buffer.from(m).toString("hex")); return true; }
  drain() { this.q.length = 0; }
  async read(ms) { await this.last; if (!this.q.length) await this.line(`run ${Math.min(ms, 20)}`); return this.q.shift() || null; }
  close() { this.p.stdin.end(); }
}
const spoken = {};
async function speak(name, exe, has, setup, work) {
  const d = new Device(exe), f = join(dir, "has.loom8");
  writeFileSync(f, has);
  await d.line(`load ${f}`);
  for (const l of setup) await d.line(l);
  const got = await work(d);
  await d.line("run 50");
  await d.line(`dump ${f}`);
  d.close();
  spoken[name] = [d.said.length, crc(d.said), d.heard.length, crc(d.heard), got];
  return bytes(f);
}
const nothing = PB.only(whole, { ...P, n: 0 }, 9, 9), empty = PB.only(whole, P, 1, 1);
const expect = (ok, what) => { if (!ok) { console.log(`FAIL ${what}`); process.exit(1); } console.log(`  ok   ${what}`); };
await speak("save", DEVICE, whole, [], async (d) => { const r = await PB.backup(d); expect(same(r.image, whole), "backup.c's backup is the file it had"); return 0; });
expect(same(await speak("restore", DEVICE, empty, [], (d) => PB.restore(d, whole)), whole), "backup.c restored the whole file");
const one = PB.only(whole, P, 0, 1), both = objsOf(await speak("restore one", DEVICE, whole, [], (d) => PB.restore(d, one)));
expect(both.every((o, i) => same(o.data, objsOf(whole)[i >= 8 && i < 15 ? i - 7 : i].data)), "backup.c put one project in slot 2, the rest as it was");
for (const [name, setup] of [["HOME", ["answer 0"]], ["nobody", ["answer -2"]], ["playing", ["playing 1"]]])
  expect(same(await speak(name, DEVICE, whole, setup, (d) => PB.restore(d, one)), whole), `backup.c, ${name}: nothing changed`);
expect(same(await speak("no room", NO_ROOM, whole, [], (d) => PB.restore(d, whole)), whole), "backup.c with no room to stage: written after SEL");

// ---- what the page says when it goes wrong
Object.assign(PB.DELAY, { poll: 2, idle: 30, ask: 60, first: 15 });
const frames = []; for (let at = 0; at < whole.length; at += 128) frames.push(PB.frame(PB.BU_REQ, [...le(at, 4), ...whole.subarray(at, at + 128)]));
const end = (n, c, status) => PB.frame(PB.BU_END, [...le(n, 4), ...le(c, 4), status, 0]), good = end(whole.length, crc(whole), 0);
const link = (msgs, lost = false) => ({ q: [], lost: false, drain() {}, send() { this.q.push(...msgs); msgs = []; return true; },
  async read(ms) { const m = this.q.shift(); if (!m) { this.lost = lost; await new Promise((r) => setTimeout(r, ms)); } return m || null; } });
const why = async (p) => { try { await p; return ""; } catch (e) { return e.message; } };
const ask = (addr, n) => PB.frame(0x30, [0, ...le(addr, 4), ...le(n, 3)]);
const said = {
  "save, no answer": await why(PB.backup(link([]))),
  "save, stopped": await why(PB.backup(link(frames.slice(0, 9)))),
  "save, unplugged": await why(PB.backup(link(frames.slice(0, 9), true))),
  "save, a piece lost": await why(PB.backup(link([...frames.slice(0, 9), ...frames.slice(10), good]))),
  "save, unreadable": await why(PB.backup(link([...frames.slice(0, 9), end(9 * 128, 0, 1)]))),
  "save, damaged": await why(PB.backup(link([...frames, end(whole.length, 5, 0)]))),
  "restore, no answer": await why(PB.restore(link([]), whole)),
  "restore, stopped": await why(PB.restore(link([ask(0, 16)]), whole)),
  "restore, unplugged": await why(PB.restore(link([ask(0, 16)], true), whole)),
  "restore, outside": await why(PB.restore(link([ask(0x100000, 16)]), whole)),
  "no card": EXTRAS.left.opened,
};

// ---- Kotlin
const str = (s) => JSON.stringify(s).replaceAll("$", "\\$");
const packed = (b) => {                                             // a run of zeros: 0 and how many
  const out = [];
  for (let i = 0; i < b.length; i++) { if (b[i]) { out.push(b[i]); continue; } let n = 1; while (n < 255 && b[i + n] === 0) n++; out.push(0, n); i += n - 1; }
  return Buffer.from(out).toString("base64");
};
const text = (b) => packed(b).match(/.{1,112}/g).map((l) => `            "${l}"`).join(" +\n");
const head = (f) => { const o = objsOf(f); return PB.partsOf(o, P).map((x) => `${x.k + 1}: ${x.said}`).join("; "); };
const kt = `package com.gabrii.spool8.backup

/** Written by tests/host/app_backup.sh --write, from the website's own code and the firmware's. Not edited by hand. */
internal object BackupVectors {
    class Broken(val from: Int, val to: Int, val said: String)
    class Moved(val file: String, val from: Int, val to: Int, val size: Int, val sum: Long)
    class OnCard(val path: String, val size: Int, val sum: Long)
    class Spoken(val fm1Size: Int, val fm1Sum: Long, val ourSize: Int, val ourSum: Long, val result: Int)

    /** Each run of zeros is a 0 and how many they are. */
    val files: Map<String, String> = mapOf(
${Object.entries(files).map(([k, f]) => `        "${k}" to\n${text(f)},`).join("\n")}
    )

    /** What the page lists. */
    val projects = mapOf(
${Object.entries(files).map(([k, f]) => `        "${k}" to ${str(head(f))},`).join("\n")}
    )

    val refused = listOf(
${Object.entries(refused).map(([k, f]) => `        ${str(says(f))} to "${Buffer.from(f).toString("hex")}",`).join("\n")}
    )

    /** Cut to each length in the range. */
    val cut = mapOf(
${Object.entries(broken).map(([k, b]) => `        "${k}" to listOf(\n${b.cut.map(([f, t, s]) => `            Broken(${f}, ${t}, ${str(s)}),`).join("\n")}\n        ),`).join("\n")}
    )

    /** A bit (4) changed at each place in the range. */
    val changed = mapOf(
${Object.entries(broken).map(([k, b]) => `        "${k}" to listOf(\n${b.flip.map(([f, t, s]) => `            Broken(${f}, ${t}, ${str(s)}),`).join("\n")}\n        ),`).join("\n")}
    )

    val moved = listOf(
${moved.map(([k, f, t, n, c]) => `        Moved("${k}", ${f}, ${t}, ${n}, ${c}),`).join("\n")}
    )

    val onCard = listOf(
${onCard.map(([f, n, c]) => `        OnCard("${f}", ${n}, ${c}),`).join("\n")}
    )

    /** Everything that backup.c and the page said to each other, from the request on. */
    val spoken = mapOf(
${Object.entries(spoken).map(([k, v]) => `        "${k}" to Spoken(${v.join(", ")}),`).join("\n")}
    )

    val said = mapOf(
${Object.entries(said).map(([k, v]) => `        "${k}" to ${str(v)},`).join("\n")}
    )

    val problems = mapOf(
${Object.entries(PB.ERRORS).map(([k, v]) => `        ${k} to ${str(v)},`).join("\n")}
    )
}
`;
writeFileSync(OUT, kt);
console.log(`${OUT}: ${kt.length} bytes`);
