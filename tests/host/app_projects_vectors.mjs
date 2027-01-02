// SPDX-License-Identifier: MPL-2.0
// For the companion app's tests of single projects (clients/shared's projects/): the exchanges of the firmware's PROJ
// vectors, and what the website's own code makes of the projects in them, one by itself in a file, for every slot of both
// editions. Checks clients/shared's ProjVectors.kt, or writes it.
//   node tests/host/app_projects_vectors.mjs VECTORS_DIR [--write]     VECTORS_DIR: tiny.txt, sim.txt, sd.txt
import { execFileSync } from "node:child_process";
import { createHash } from "node:crypto";
import { readFileSync, writeFileSync } from "node:fs";
import { join } from "node:path";

const DIR = process.argv[2], OUT = "clients/shared/src/commonTest/kotlin/com/gabrii/spool8/projects/ProjVectors.kt";
const js = execFileSync(process.env.PYTHON || "python3", ["-c", `
import re, sys
sys.path.insert(0, "tools")
import make_pages, make_installer_pages
page = make_installer_pages.our_name(make_pages.backup_tools()["backup/index.html"])
sys.stdout.write(re.search(r"// --- backup protocol: begin[^\\n]*\\n(.*?)\\n// one MIDI in/out pair", page, re.S).group(1))`],
  { encoding: "utf8", maxBuffer: 1 << 26 }).replaceAll("new CardFiles(link)", "link.card");
const { PB, EXTRAS } = new Function(`${js}\nreturn { PB, EXTRAS };`)();
const STD = EXTRAS.pick("FM-1_10004300").parts, SD = EXTRAS.pick("FM-1_16004300").parts;

// ---- the exchanges: a frame each way in turn
const frames = (name) => readFileSync(join(DIR, name), "utf8").split("\n").filter((l) => /^[<>]/.test(l))
  .map((l, i) => { if ((l[0] === ">") !== (i % 2 === 0)) throw new Error(`${name}: not in turn`); return Buffer.from(l.slice(1).replaceAll(" ", ""), "hex"); });
const all = Object.fromEntries(["tiny", "sim", "sd"].map((n) => [n, frames(`${n}.txt`)]));

// ---- the projects that were sent in them
const rd = (b, at, n) => Array.from({ length: n }, (_, i) => b[at + i] * 2 ** (7 * i)).reduce((a, v) => a + v, 0);
const unpack = (b) => { const o = []; for (let g = 0; g < b.length; g += 8) for (let j = 1; j < 8 && g + j < b.length; j++) o.push(b[g + j] | (b[g] >> (j - 1) & 1) << 7); return Uint8Array.from(o); };
const sent = (list, slot) => {
  const at = list.findIndex((f) => f[5] === 3 && f[7] === slot && rd(f, 13, 2) && list[list.indexOf(f) + 1][7] === 0), f = list[at];
  const sizes = Array.from({ length: 8 }, (_, k) => rd(f, 13 + 7 * k, 2)), image = [];
  for (let i = at + 2; list[i][5] === 4; i += 2) image.push(...unpack(list[i].subarray(11, -2)));
  return sizes.map((n) => Uint8Array.from(image.splice(0, n)));
};
const tiny = sent(all.tiny, 2), simA = sent(all.sim, 1), simB = sent(all.sim, 0), names = sent(all.sd, 4)[7];

// ---- a project that plays the user's second sample: its tracks packed as app/lz.c does
const le = (v, n) => Array.from({ length: n }, (_, i) => (v >>> (8 * i)) & 0xFF);
const own = (() => {
  const head = [...tiny[0].subarray(0, 67)], packed = [7, 6, 17 + 1, 0, 0, 0, 0, 0, 0];
  for (let left = 5172 - 8; left;) { const n = left > 130 ? Math.min(130, left - 3) : left; packed.push(0x80 | (n - 3), 0, 0); left -= n; }
  return [Uint8Array.from([...head, ...le(packed.length, 4), ...packed]), ...tiny.slice(1)];
})();

// ---- the page's files
const image = (objs) => {
  const b = [...PB.MAGIC, ...le(2, 2), ...le(objs.length, 2), ...le(0, 4)];
  b.push(...le(PB.crc32(Uint8Array.from(b)), 4));
  objs.forEach((d, i) => b.push(...le(i + 1, 2), ...le(d.length, 2), ...le(d.length ? PB.crc32(d) : 0, 4), ...d));
  return Uint8Array.from([...b, ...le(PB.crc32(Uint8Array.from(b)), 4)]);
};
const NONE = new Uint8Array(0);
const whole = (parts, place) => image(Array.from({ length: 24 }, (_, i) => parts.slice(0, 7)[i - 1 - 7 * place] || NONE));
const table = (part) => {
  const tab = new Uint8Array(32 * 256), inst = new Uint8Array(8 * 232);
  for (let at = 0; at < part.length; at += 10 + part[at + 9]) {
    const path = part.subarray(at + 10, at + 10 + part[at + 9]);
    if (part[at] >= 128) { inst.set(path, (part[at] - 128) * 232); continue; }
    tab.set(path, part[at] * 256);
    tab.set(part.subarray(at + 1, at + 9), part[at] * 256 + 244);
  }
  return { tab, inst };
};
const card = (slot, part) => {
  const t = table(part), m = { [`TAB/PROJ${slot + 1}`]: t.tab, [`INST/PROJ${slot + 1}`]: t.inst };
  const of = (f) => part.length ? m[f.split("/").slice(-2).join("/")] : undefined;
  return { stat: async (f) => of(f) ? { size: of(f).length } : null, read: async (f) => of(f) };
};
const objsOf = (b, P, k) => PB.partsOf(PB.parse(b).objs, P).find((x) => x.k === k).objs;
const files = [];
for (const [name, parts, sd] of [["tiny", tiny], ["simA", simA], ["simB", simB], ["tiny", [...tiny.slice(0, 7), names], 1], ["simB", simB, 1]])
  for (let slot = 0; slot < (sd ? 16 : 3); slot++) {
    const P = sd ? SD : STD, place = slot < 3 ? slot : 0, noted = [Uint8Array.from(parts[0]), ...parts.slice(1)];
    if (sd) noted[0][32] = noted[0][32] & 15 | (slot < 3 ? slot << 4 : 0);  // (the SD edition's note of the slot: left out with a place shared)
    const b = PB.only(whole(noted, place), P, place, place);
    const file = PB.join(b, (await P.save({ card: card(slot, parts[7]) }, slot, objsOf(b, P, place))).sections);
    files.push([name, sd ? 1 : 0, slot, file.length, createHash("sha256").update(file).digest("hex")]);
  }
// (with a bank: its second sample is the one played)
import { FakeFM1 } from "./fake_fm1.mjs";
const L = new Function(readFileSync("app/web/samples/loom_samples.js", "utf8").replace(/^export\s+/gm, "").replace(/^import .*?;\n/gm, "") +
  "\nreturn { BANK_HDR, BANK_SIZE, E_FACTORY, E_WT, userBank, parseHeader, pack7, unpack7, crc32, cutBytes };")();
const wave = (n) => Int16Array.from({ length: n }, (_, i) => i * 7);
const bank = L.userBank(["piano", "a kick"].map((name) => ({ name, s: wave(200), root: 60, loop: null, bars: 0, rate: 22050 })));
const ownFile = await (async () => {
  const b = PB.only(whole(own, 1), STD, 1, 1);
  return PB.join(b, (await STD.save(new FakeFM1(L, bank), 1, objsOf(b, STD, 1))).sections);
})();

// ---- the Kotlin
const text = (b) => {
  const s = Buffer.from(b).toString("base64"), lines = s.match(/.{1,120}/g) || [""];
  return `(\n${lines.map((l) => `        "${l}"`).join(" +\n")}\n        )`;
};
const kt = `package com.gabrii.spool8.projects

// Made by tests/host/app_projects_vectors.mjs: don't edit.

/** The frames of whole exchanges, the app's and the FM-1's in turn, as base64. */
internal object ProjVectors {
${Object.entries(all).map(([n, f]) => `    const val ${n.toUpperCase()} = ${text(Buffer.concat(f))}`).join("\n\n")}

    /** One project by itself as the website's page saves it: which, for SD, its slot from 0, the file's length and SHA-256. */
    val PAGE_FILES = """
${files.map((f) => `        ${f.join(" ")}`).join("\n")}
    """.trimIndent().lines()

    /** Another, in slot 1, whose track plays the second of the user's samples. */
    const val PAGE_FILE_WITH_A_SAMPLE = ${text(ownFile)}
}
`;
if (process.argv[3] === "--write") writeFileSync(OUT, kt);
else if (readFileSync(OUT, "utf8") !== kt) { console.error("the app's ProjVectors.kt is another than this makes: --write"); process.exit(1); }
console.log(`app projects vectors: ok (${files.length} files)`);
