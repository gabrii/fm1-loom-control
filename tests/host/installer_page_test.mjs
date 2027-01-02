// SPDX-License-Identifier: MPL-2.0
// The site's installer (tools/installer_page/control.js) on a fake WebMIDI: which FM-1s it takes, a whole install, each
// part of the package read back as an FM-1 reads it, the resource region after it, and what step 2 (backup.js) puts in the
// file from the backup page's own code (tests/host/backup_web.mjs tests that). What the update loader does with it
// is fm1-base's to test (base/tests/installer_fast_test.mjs, against the real one), and LOOM-8's sounds are
// tests/host/install_web.mjs's. And the chords the Features page plays (chords.c), against the firmware's names and the manual;
// and the tab to report an issue (report.html, report.js), and Android's button and how to join Google Play's test (google_play.html).
//   node tests/host/installer_page_test.mjs
import { execFileSync } from "node:child_process";
import { existsSync, readFileSync, mkdirSync, mkdtempSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import path from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "../..");
// the files as the page has them: one script (tools/make_installer_pages.py script())
const strip = (s) => s.replace(/^export\s+/gm, "").replace(/^import .*?;\n/gm, "");
const lib = ["base/web/fm1ports.js", "base/web/fm1pkg.js", "base/web/fm1ota.js", "tools/installer_page/control.js"]
  .map((f) => strip(readFileSync(path.join(ROOT, f), "utf8"))).join("\n");
const file = path.join(mkdtempSync(path.join(tmpdir(), "control-")), "page.mjs");
writeFileSync(file, `${lib}\nexport { loomOf, compare, versionText, look, install, resources, crc32, pack7, unpack7 };\n`);
const { loomOf, compare, versionText, look, install, resources, crc32, pack7, unpack7 } = await import(pathToFileURL(file));

let fails = 0;
const check = (ok, msg) => { console.log(`${msg.padEnd(74)} ${ok ? "ok" : "FAIL"}`); if (!ok) fails++; };
const same = (a, b) => JSON.stringify(a) === JSON.stringify(b);

// ---- identities
check(same(loomOf("FM-1_10004500"), { build: "std", version: [0, 45, 0] }), "FM-1_10004500: LOOM-8 0.45");
check(same(loomOf("FM-1_16004201"), { build: "sd", version: [0, 42, 1] }), "FM-1_16004201: LOOM-8 SD 0.42.1");
check(same(loomOf("FM-1_1000"), { build: "std", version: null }), "FM-1_1000: LOOM-8, a development build");
check(["FM-1_016", "FM-1_099", "FM-1_1100", "FM-1_12000100", "FM-1_8000014", "FM1_OFFICIAL_OPEN"].every((t) => loomOf(t) === null),
  "M-VAVE's and other firmwares: not LOOM-8");
check(compare([0, 46, 0], [0, 45, 0]) > 0 && compare([0, 45, 0], [0, 45, 0]) === 0 && compare([0, 42, 1], [0, 45, 0]) < 0, "versions in order");
check(versionText([0, 45, 0]) === "0.45" && versionText([0, 42, 1]) === "0.42.1" && versionText(null) === "", "versions in words");

// ---- an FM-1: id its identity, reads what it asks for in each step
const HS = "240,0,50,69,0,0,0,64,127,247", HS_FULL = "240,0,50,69,8,0,0,64,0,126,1,247", UPGRADE = "240,34,36,53,127,247";
const FAST = "240,0,50,69,25,0,0,64,0,0,32,56,7,247";   // (fm1ota.js FAST_HELLO: a loader with the fast install says it back)
class FakeFM1 {
  constructor(id, image, { cut = false, home = id, name = "FM-1", res = null, sectors = 0 } = {}) {
    Object.assign(this, { id, home, image, cut, res, sectors, bad: 0, read: 0 });   // (sectors: how many a loader with the fast install writes)
    this.input = { name, state: "connected", open: async () => {}, onmidimessage: null, addEventListener() {}, removeEventListener() {} };
    this.output = { name, state: "connected", open: async () => {}, send: (b) => this.rx(Array.from(b)) };
    this.midi = { inputs: new Map([["i", this.input]]), outputs: new Map([["o", this.output]]) };
  }
  tx(b) { setTimeout(() => this.input.onmidimessage?.({ data: Uint8Array.from(b) }), 0); }
  say(id) { const t = [...id].map((c) => c.charCodeAt(0)); this.tx([0xF0, ...pack7([0, 0x59, 0x11, 0, 0, 0, ...t, ...Array(28 - t.length).fill(0)]), 0xF7]); }
  ask() {
    const [addr, len] = this.asked = this.queue.shift();
    const u = [0, 0x59, 0x30, 8, 0, 0, 0, addr & 255, addr >>> 8 & 255, addr >>> 16 & 255, addr >>> 24, len & 255, len >> 8, 0];
    this.tx([0xF0, ...pack7([...u, ~u.slice(6).reduce((a, b) => a + b) & 255]), 0xF7]);
  }
  away(id) {
    this.input.state = this.output.state = "disconnected";
    setTimeout(() => { this.id = id; this.input.state = this.output.state = "connected"; }, 1500);
  }
  rx(d) {
    const ota = this.id.startsWith("ota-");
    if (d.join() === HS) return this.say(ota || this.id.length < 8 ? this.id : this.id.slice(0, 8));
    if (d.join() === HS_FULL) return ota ? null : this.say(this.id);
    if (d.join() === FAST) return this.sectors ? this.tx(d) : null;
    if (d.join() === UPGRADE && this.sectors) {
      this.queue = [[0xD0000400, (this.image.length - 0x400 >> 12) * 6], [0x4400, 4096]];
      return this.ask();
    }
    if (d.join() === UPGRADE) {
      this.queue = [];
      const n = ota ? this.image.length : 2048;
      for (let a = 0; a < n; a += 512) this.queue.push([a, Math.min(512, n - a)]);
      this.queue.push([ota ? 0xF0000000 : 0xE0000000, 8]);
      return this.ask();
    }
    if (!this.asked) {
      const u = unpack7(d.slice(1, -1));
      if (u[2] !== 0x44) return null;                     // (the resource region offered: its length and CRC)
      const n = u[6] | u[7] << 8 | u[8] << 16;
      this.queue = [];
      if (!this.res) for (let a = 0; a < n; a += 512) this.queue.push([a, Math.min(512, n - a)]);
      this.queue.push([0xC0000000, 8]);
      this.got = this.res ? null : [];
      return this.ask();
    }
    const [addr, len] = this.asked, got = unpack7(d.slice(1, -1)).slice(14, 14 + len);
    this.asked = null;
    if (addr === 0xC0000000) return null;
    if (this.sectors) {                                   // (the table read: how far it compared; after that it only waits)
      if (addr < 0xD0000000) return null;
      const u = [0, 0x59, 0x32, 4, 0, 0, 1, 0, this.sectors, 0];
      this.tx([0xF0, ...pack7([...u, ~u.slice(6).reduce((a, b) => a + b) & 255]), 0xF7]);
      return this.ask();
    }
    if (this.got) { this.got.push(...got); return this.ask(); }
    if (addr < 0xE0000000) {
      if (got.join() !== Array.from(this.image.subarray(addr, addr + len)).join()) this.bad++;
      this.read += len;
      if (ota && this.cut && this.read > 6000) { this.input.state = this.output.state = "disconnected"; return null; }
      return this.ask();
    }
    return this.away(ota ? this.home : "ota-FM-1_900");
  }
}
const code = async (p) => { try { await p; return null; } catch (e) { return e.code; } };

// ---- who it takes
const image = Uint8Array.from({ length: 9000 }, (_, i) => (i * 31 + (i >> 8)) & 255);
const on = (id) => new FakeFM1(id, image).midi;
const none = { build: null, version: null, ours: false, resume: false };
check(same(await look(on("FM-1_10004500"), null), { build: "std", version: [0, 45, 0], ours: false, resume: false }), "LOOM-8 0.45 on the cable: found");
check(same(await look(on("FM-1_16004500"), null), { build: "sd", version: [0, 45, 0], ours: false, resume: false }), "LOOM-8 SD 0.45: found, its build");
check(same(await look(new FakeFM1("FM-1_10004800", image, { name: "SPOOL-8 FM-1" }).midi, null), { build: "std", version: [0, 48, 0], ours: true, resume: false }), "SPOOL-8 0.48: found, and by its own name");
check(same(await look(on("FM-1_016"), null), none), "M-VAVE's firmware: taken, none of ours on it");
check(same(await look(on("FM-1_12000100"), null), none), "another firmware: taken too");
check(same(await look(on("ota-FM-1_900"), null), { build: null, resume: true }), "update mode, not from here: taken, which build to ask");
check(same(await look(on("ota-FM-1_900"), "sd"), { build: "sd", resume: true }), "update mode after an install from here: carried on");
check(await code(look(on("ota-FM-1_016"), "std")) === "foreign", "M-VAVE's update mode: left alone, always");
check(await code(look(on("FM-1_8000014"), null)) === "open", "M-VAVE's Open firmware: said, as it takes only M-VAVE's");
check(await code(look({ inputs: new Map(), outputs: new Map() }, null)) === "notfound", "no FM-1");
const odd = new FakeFM1("FM-1_016", image, { name: "Keystation 49" }).midi;
const err = await look(odd, null).catch((e) => e);
check(err.code === "notfound" && same(err.detail, ["Keystation 49"]), "an FM-1 under another device's name: not asked, its name given");
check(same(await look(odd, null, undefined, ["Keystation 49"]), none), "that name chosen: asked, found");

// ---- a whole install, and one cut off in update mode and carried on
async function whole() {
  const fm1 = new FakeFM1("FM-1_10004500", image), steps = [], modes = [];
  const err = await code(install(fm1.midi, image, "FM-1_10004500", false, (k, p) => steps.push([k, p]), (o) => modes.push(o)));
  check(!err && fm1.bad === 0 && fm1.read === 2048 + image.length && fm1.id === "FM-1_10004500", `an install: all of it read, as it is (${err || "done"})`);
  check(same([...new Set(steps.map((s) => s[0]))], ["check", "restart", "write", "finish"]) && steps.every((s, i) => !i || s[1] >= steps[i - 1][1]),
    "its steps in order, the bar never back");
  check(same(modes, [true, false]), "marked as unfinished while in update mode only");
}
async function fromStock() {
  const fm1 = new FakeFM1("FM-1_016", image, { home: "FM-1_16004500" });
  const err = await code(install(fm1.midi, image, "FM-1_16004500", false, () => {}, () => {}));
  check(!err && fm1.bad === 0 && fm1.id === "FM-1_16004500", `over M-VAVE's firmware, SPOOL-8 SD: installed (${err || "done"})`);
}
async function cutOff() {
  const fm1 = new FakeFM1("FM-1_16004500", image, { cut: true }), modes = [];
  const err = await code(install(fm1.midi, image, "FM-1_16004500", false, () => {}, (o) => modes.push(o)));
  check(err === "lost" && same(modes, [true]), "the cable pulled while it writes: said, and still marked");
  fm1.cut = false;
  fm1.input.state = fm1.output.state = "connected";
  const found = await look(fm1.midi, "sd");
  const again = await code(install(fm1.midi, image, "FM-1_16004500", found.resume, () => {}, (o) => modes.push(o)));
  check(found.resume && !again && fm1.bad === 0 && same(modes, [true, false]), `pressed again: carried on to the end (${again || "done"})`);
}
// the other edition chosen for an install that was cut off (fm1ota.js write; base/tests/installer_fast_test.mjs, the real loader)
async function another() {
  const long = new Uint8Array(0x400 + 0xAD000), modes = [];
  long.set([..."FELUCCA-LOADER-1"].map((c) => c.charCodeAt(0)), 0x200);
  const fm1 = new FakeFM1("ota-FM-1_900", long, { sectors: 0x93 });
  const err = await code(install(fm1.midi, long, "FM-1_16004500", true, () => {}, (o) => modes.push(o)));
  check(err === "unfinished" && fm1.id === "ota-FM-1_900" && !modes.length, `SPOOL-8 SD where the other edition's install waits: stopped, and it still waits (${err})`);
  check(/^  unfinished: \(\) => "/m.test(readFileSync(path.join(ROOT, "tools/installer_page/index.html"), "utf8")), "and the page says what to do");
  // (what the page remembered was wrong then: forgotten, so that the other edition can be chosen)
  const page = readFileSync(path.join(ROOT, "tools/installer_page/index.html"), "utf8"), part = (re) => page.match(re)[0], els = {};
  const { run, now } = new Function("$", "document", "WHY", "console", `let busy = false, left = "sd", fm1 = { build: "sd", resume: true };
    const LEFT = "", keep = () => {}, others = () => {};
    ${part(/^const setLeft = .*$/m)}\n${part(/^function working\(on\) \{[^]*?^\}/m)}\n${part(/^async function run\(step, work\) \{[^]*?^\}/m)}
    return { run, now: () => [left, fm1.build, $("builds").disabled] };`)((id) => (els[id] ??= {}), { documentElement: { classList: { toggle() {} } } }, { unfinished: () => "", stopped: () => "" }, { error() {} });
  const step = { alert() {}, done() {}, status() {}, progress() {} }, after = async (code) => { await run(step, async () => { throw { code }; }); return now(); };
  check(same(await after("stopped"), ["sd", "sd", true]) && same(await after("unfinished"), [null, null, false]),
    "the edition it remembered is forgotten then, and only then: the other one can be chosen");
}
// ---- the resource region after it: a NAME-res.bin (its head: magic, length, CRC, ..., the head's own CRC)
async function region() {
  const payload = image.subarray(0, 5000), file = new Uint8Array(32 + payload.length), head = new DataView(file.buffer);
  head.setUint32(0, 0x31534552, true); head.setUint32(4, payload.length, true); head.setUint32(8, crc32(payload), true);
  head.setUint32(28, crc32(file.subarray(0, 28)), true);
  file.set(payload, 32);
  globalThis.fetch = async (url) => ({ ok: url === "res.bin", status: 404, arrayBuffer: async () => file.buffer });
  const ask = (fm1, res = "res.bin") => code(resources(fm1.midi, { res, product: "FM-1_10004500" }, () => {}));
  const there = new FakeFM1("FM-1_10004500", image, { res: true }), gone = new FakeFM1("FM-1_10004500", image);
  check(!(await ask(there)) && !there.got, "the resource region there: nothing sent");
  check(!(await ask(gone)) && same(gone.got, Array.from(payload)), "the resource region missing: sent, whole");
  check(await ask(gone, "none.bin") === "nofile", "the resource region's file missing: said");
}
// ---- step 2's file: the backup, then each section that is backed up; its link closed, whatever happens
async function backup() {
  const src = readFileSync(path.join(ROOT, "tools/installer_page/backup.js"), "utf8");
  const go = async ({ sd = false, flags = 0, left = 0, fails = false }) => {
    const link = { open: true, close() { this.open = false; } }, said = [], bars = [];
    const bank = { tag: "LSMP", what: "the samples", backup: async (l, on) => { on(0.5); if (fails) throw new Error("gone"); return [7]; }, check: () => "2 samples (9 KB)" };
    const mark = { tag: "LSD1", what: "", backup: async () => [1], check: () => "" }, restored = { tag: "LSD1", what: "", check: () => "" };
    const EXTRAS = { pick: (id) => Object.assign(id.startsWith("FM-1_16") ? [{ ...bank, backup: undefined }, mark] : [bank, restored], { left: { made: "No card." } }) };
    const PB = { find: async (midi, make, picked) => ({ link, id: sd ? "FM-1_16004500" : "FM-1_10004500", picked }), backup: async () => ({ image: [5], flags }),
      parse: () => ({ left }), join: (image, sections) => [...image, ...sections.map((s) => s.tag + s.data)] };
    const save = new Function("PB", "EXTRAS", "Link", "FW", `${src}\nreturn save;`)(PB, EXTRAS, class {}, { ext: "loom8" });
    try { return { ...(await save({}, [], { status: (t) => said.push(t), progress: (p) => bars.push(p) })), said, bars, link }; } catch (e) { return { err: e.message, link }; }
  };
  const std = await go({}), sd = await go({ sd: true, flags: 1, left: 3 }), bad = await go({ fails: true });
  check(same(std.file, [5, "LSMP7"]) && /^spool-8-backup-\d{4}-\d\d-\d\d\.loom8$/.test(std.name) && std.holds === "your projects and presets and 2 samples (9 KB)" && !std.notes.length,
    "a backup: with its samples, named as the backup page's");
  check(same(std.bars, [null, 50]) && std.said.length === 2 && !std.link.open, "its progress said, the FM-1 let go of after");
  check(same(sd.file, [5, "LSD11"]) && sd.notes.length === 3, "of the SD edition: its mark, and what isn't in it said");
  check(bad.err === "gone" && !bad.link.open, "one that fails: said, the FM-1 let go of");
}
// ---- the Features page's chords
{
  const exe = path.join(path.dirname(file), "chords"), at = (f) => path.join(ROOT, f), text = (f) => readFileSync(at(f), "utf8");
  execFileSync(process.env.CC || "cc", ["-I", at("app/seq"), "-o", exe, at("tools/installer_page/chords.c"), at("app/seq/pattern.c")]);
  const sets = JSON.parse(execFileSync(exe, { encoding: "utf8" })), all = sets.flatMap(([, chords]) => chords);
  const words = (src, table) => src.match(new RegExp(`${table}[^"{]*([^;]*);`))[1].match(/"[^"]*"/g).join();
  const app = text("app/pages.c"), page = text("tools/installer_page/chords.c");
  check(words(app, "NAMES\\(CH_SUF,") === words(page, "SUF\\[CQ_N - 1\\] = ") && words(app, "NAMES\\(NOTE_NAME,") === words(page, "NOTE\\[12\\] = "), "chords: the notes' and the chords' names are the FM-1's");
  check(sets.length === 24 && all.length === 192 && all.every(([name, notes, next]) => name && notes.length > 2 && notes[0] > 52 && next.toString(2).replaceAll("0", "").length <= 3),
    "chords: 24 sets of eight, three to go on to at most");
  const NOTE = JSON.parse(`[${words(page, "NOTE\\[12\\] = ")}]`), row = text("docs/MANUAL.md").match(/^chord  (C4 E4 G4 .*)$/m)[1].split("|").map((c) => c.trim());
  check(sets[0][0] === "pop 1" && same(sets[0][1].map(([, notes]) => notes.map((n) => NOTE[n % 12] + (Math.floor(n / 12) - 1)).join(" ")), row), "chords: pop 1 as the manual has it");
}
// ---- the tab to report an issue: what GitHub opens with, the device known beforehand, and its dialog on a page
const python = (code) => execFileSync(process.env.PYTHON || "python3", ["-c", `import sys\nsys.path.insert(0, "tools")\nimport make_installer_pages as m\n${code}`], { cwd: ROOT, encoding: "utf8", maxBuffer: 1 << 26 });
{
  const { newIssue, deviceOf } = new Function(`${readFileSync(path.join(ROOT, "tools/installer_page/report.js"), "utf8")}\nreturn { newIssue, deviceOf };`)();
  const asked = (chosen) => { const url = new URL(newIssue("https://github.com/who/what", chosen)); return [url.origin + url.pathname, [...url.searchParams.keys()].join(), url.searchParams.get("title"), url.searchParams.get("body")]; };
  const [at, keys, title, body] = asked({ synth: "FM-1 with SPOOL-8 SD", place: "The app in a computer's browser", tag: "Browser app", firmware: "0.47-3" });
  check(at === "https://github.com/who/what/issues/new" && keys === "title,body" && title === "[Browser app] ", "an issue: GitHub's page for a new one, its title after the device");
  check(body.startsWith("- **Synth:** FM-1 with SPOOL-8 SD\n- **Where:** The app in a computer's browser\n- **Firmware version:** 0.47-3\n\n### What happened\n") &&
    same(body.match(/^### .*/gm), ["### What happened", "### What I expected", "### How to make it happen again", "### Photo or video"]), "its text: what was chosen, then what to write");
  check(!/Firmware/.test(asked({ synth: "FM-1 with another firmware", place: "iPad", tag: "iPad", firmware: null })[3]), "another firmware: no version of ours in it");
  const CHROME = "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0", MAC = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15";
  check(same([[`Mozilla/5.0 (Linux; Android 10; K) ${CHROME} Mobile Safari/537.36`, 5, 412], [`Mozilla/5.0 (Linux; Android 10; K) ${CHROME} Safari/537.36`, 10, 800],
    ["Mozilla/5.0 (iPhone; CPU iPhone OS 18_7 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Mobile/15E148 Safari/604.1", 5, 393], [MAC, 5, 393], [MAC, 5, 744], [MAC, 0, 900],
    [`Mozilla/5.0 (Windows NT 10.0; Win64; x64) ${CHROME} Safari/537.36`, 10, 800], [`Mozilla/5.0 (X11; CrOS x86_64 14541.0.0) ${CHROME} Safari/537.36`, 10, 800]].map((x) => deviceOf(...x)),
  ["Android phone", "Android tablet", "iPhone", "iPhone", "iPad", "", "", ""]), "the device: known on phones and tablets, asked on computers");

  const page = python(`print(m.reported("<body>\\n<p></body></p>\\n</body></html>", "https://github.com/who/what", ["0.9-2", "0.9"]))`);
  const options = (id) => [...page.match(new RegExp(`<select id="${id}" required>([^]*?)</select>`))[1].matchAll(/<option(?: value="([^"]*)")?>([^<]*)/g)].map(([, value, text]) => value ?? text);
  check(page.startsWith("<body>\n<p></body></p>\n<!--") && page.endsWith("</script>\n</body></html>\n") && !/\{\{|\/\*REPORT/.test(page), "the tab: at the end of a page, filled in");
  check(same(options("report-version"), ["", "0.9-2", "0.9", "I don't know"]), "its versions: the newest first, and none known");
  check(same(options("report-place"), ["", "Android phone", "Android tablet", "iPhone", "iPad", "Browser app", "FM-1", "Website"]), "its devices: the supported ones, the FM-1 alone and the site");
  check(page.includes('open(newIssue("https://github.com/who/what",') && !/<textarea|<input|fetch\(|<form[^>]*action/.test(page), "nothing to type in it, and nothing sent from it");
  const splash = readFileSync(path.join(ROOT, "app/app.c"), "utf8").match(/^void app_splash[^]*?^}/m)[0];
  check(/text_w\(&FONT_S, APP_VERSION\)/.test(splash) && page.includes(">SPOOL-8</text>") && page.includes(">0.9-2</text>") && /on its screen for a moment, under the threads\. In 0\.47-3 and older, it's after the word CONTROL\./.test(page),
    "how to find the version: as the FM-1 shows it when it starts, before SPOOL-8 too");
  // (the last three are from before SPOOL-8: their tags and their files' names)
  const releases = [["spool-0.10", "spool-8-0.10.fwsc", "spool-8-0.10.apk"], ["lc-0.9-2", "loom-0.9.fwsc", "loom-control-0.9-2.apk"], ["lc-0.9", "loom-0.9.fwsc"], ["lc-0.8-rc1", "loom-0.8-rc1.fwsc"], ["v0.9", "loom-0.9.fwsc"]].map(([tag_name, name, apk], i) =>
    ({ tag_name, draft: false, published_at: `2026-12-0${9 - i}T00:00:00Z`, body: "", assets: [name.replace(/^(loom|spool-8)-/, (m) => m + (m === "loom-" ? "card-" : "sd-")), name.replace(".fwsc", "-res.bin"), name, apk].filter(Boolean).map((name) => ({ name })) }));
  writeFileSync(path.join(path.dirname(file), "releases.json"), JSON.stringify(releases));
  const ours = JSON.parse(python(`import json, os\nos.environ["CHANGELOG_JSON"] = ${JSON.stringify(path.join(path.dirname(file), "releases.json"))}\nprint(json.dumps([[r["version"], r["firmware"], r["apk"]] for r in m.our_releases("https://github.com/who/what")]))`));
  const at2 = "https://github.com/who/what/releases/download/";
  check(same(ours.map(([version, firmware]) => [version, firmware]), [["0.10", "0.10"], ["0.9-2", "0.9"], ["0.9", "0.9"], ["0.8-rc1", "0.8-rc1"]]), "the releases, before SPOOL-8 and since; one that brought only apps: its firmware's version");
  check(same(ours.map(([, , apk]) => apk), [`${at2}spool-0.10/spool-8-0.10.apk`, `${at2}lc-0.9-2/loom-control-0.9-2.apk`, null, null]), "their APKs, by the names they have there");
}
// ---- the first page with Google Play's test off and on (GOOGLE_PLAY_TEST)
{
  const APK = "https://github.com/who/what/releases/download/spool-0.9-2/spool-8-0.9-2.apk";
  const [off, on, out, GROUP, TEST, STORE] = JSON.parse(python(`import datetime, json
m.REPO, TEST = "https://github.com/who/what", "https://play.google.com/apps/testing/" + m.PACKAGE
def first(test, store=None):
    m.GOOGLE_PLAY_TEST, m.GOOGLE_PLAY = test, store
    return m.pages("0.9", "0.9-2", "0.9", {}, {"licence": "MPL-2.0"}, datetime.date(2027, 1, 1), "")[0]
print(json.dumps([first(None), first(TEST), first(TEST, m.PLAY_PAGE), m.PLAY_GROUP, TEST, m.PLAY_PAGE]))`));
  const button = (page) => page.match(/<a class="store" href="([^"]*)">(?:(?!<\/a>)[^])*<span>([^<]*)<b>Android<\/b>/).slice(1), DIALOG = /\n\n<!-- joining Google Play's test[^]*?<\/script>(?=\n)/;
  check(same(button(off), [APK, "Download the APK"]) && !/playtest|play\.google|\{\{\w/.test(off), "Google Play's test off: the APK, and nothing of the test in the page");
  check(same(button(on), [TEST, "Test on Google Play"]) && !/\{\{\w/.test(on) && on.replace(DIALOG, "").replace(/<a class="store"[^]*?<\/a>/, "") === off.replace(/<a class="store"[^]*?<\/a>/, ""),
    "on: the button goes to the test, and its dialog is all that's new");
  const dialog = on.match(DIALOG)[0].split("</dialog>")[0], steps = dialog.split("<li>").slice(1), to = (step) => [...new Set([...step.matchAll(/href="([^"]*)"/g)].map((m) => m[1]))];
  check(steps.length === 3 && same(to(steps[0]), [GROUP]) && same(to(steps[1]), [TEST]) &&
    steps.every((s) => /class="button"/.test(s) && /class="here"/.test(s) && /class="there"/.test(s)), "its steps: the group, the test, the app, each on a phone and on a computer");
  check(steps[2].includes(`aria-label="QR code of ${STORE}"`) && same(to(steps[2]), [STORE, APK]), "the code to scan is the app's page; the APK is there too");
  check(same(button(out), [STORE, "On Google Play"]) && !/playtest/.test(out), "once it's in the store: the store, whatever the test says");
}
// ---- what changed with the name: an FM-1 with SPOOL-8 is told from one with LOOM-8 by its USB name, and the site's old addresses go on to the new ones
{
  const midi = (name) => ({ inputs: new Map([["in", { name }]]) }), asked = [];
  const STEPS = new Function(`${lib}\nreturn ${python("print(m.steps())")};`)();
  for (const name of ["SPOOL-8 SD FM-1", "LOOM-8 SD FM-1", "LOOM-8 card FM-1"]) check(await STEPS.std.before(midi(name), { ask: async (title) => { asked.push(title); return "cancel"; } }) === false, `the standard edition over ${name}: asked first`);
  check(same([...new Set(asked)], ["This FM-1 runs the SD edition"]) && asked.length === 3, "what it asks: the same for both firmwares");
  const text = python(`print(m.our_name("""LOOM-8 is installed, with LOOM-8's sounds. /^LOOM-8 (card|SD)/ /samples/LOOM-8 bank; saved by an older LOOM-8. LOOM-8 SD's page"""))`).trim();
  check(text === "SPOOL-8 is installed, with LOOM-8's sounds. /^LOOM-8 (card|SD)/ /samples/LOOM-8 bank; saved by an older LOOM-8. SPOOL-8 SD's page", "LOOM-8's own pages: the firmware's name, and nothing of what is LOOM-8's");
  const site = path.join(path.dirname(file), "site");
  for (const d of ["new", "new/samples/card", "old/gone"]) { mkdirSync(path.join(site, d), { recursive: true }); writeFileSync(path.join(site, d, "index.html"), "x"); }
  execFileSync(process.env.PYTHON || "python3", [path.join(ROOT, "tools/forward_site.py"), site, "new", "old"]);
  const goes = (from) => {
    const url = new URL(from, "https://example.com"), page = readFileSync(path.join(site, url.pathname, "index.html"), "utf8");
    let to;
    new Function("location", page.match(/<script>(.*)<\/script>/)[1])({ pathname: url.pathname, search: url.search, hash: url.hash, replace: (x) => { to = x; } });
    return [to, page.match(/url=([^"]*)"/)[1]];
  };
  check(same(goes("/old/samples/card/?a=1#b"), ["/new/samples/card/?a=1#b", "/new/samples/card/"]) && same(goes("/old/#install"), ["/new/#install", "/new/"]) && !existsSync(path.join(site, "old/gone")),
    "the old addresses: each page's goes on to it, with the rest of the address");
}
await Promise.all([whole(), fromStock(), cutOff(), another(), region(), backup()]);   // (side by side: the update's own pauses take most of the time)
console.log(fails ? "INSTALLER PAGE TEST FAILED" : "installer page test passed");
process.exit(fails ? 1 : 0);
