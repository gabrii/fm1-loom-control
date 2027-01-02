// SPDX-License-Identifier: MPL-2.0
// What the companion app's tests know of samples (clients/shared, SampleVectors.kt): a bank as the samples page and
// tools/loom_samples.py build it, and projects of old and new formats with what the firmware itself says they play.
//   tests/host/app_samples.sh && node tests/host/app_samples.mjs [PYTHON]
// writes the file again (the same bytes, unless one of them changed), and a folder of larger banks for the app's tests
// against the firmware (SamplesOnFirmwareTest.kt), app/build/host/app_samples_banks, with what the backup page says of many
// projects beside it, app_samples_page.txt.
import { execFileSync } from "node:child_process";
import { createHash } from "node:crypto";
import { closeSync, mkdirSync, openSync, readFileSync, writeFileSync } from "node:fs";
import * as L from "../../app/web/samples/loom_samples.js";

const PY = process.argv[2] || process.env.PYTHON || "python3";
const OUT = "clients/shared/src/commonTest/kotlin/com/gabrii/spool8/samples/SampleVectors.kt";
const BANKS = "app/build/host/app_samples_banks", PAGE = "app/build/host/app_samples_page.txt";
let seed = 4711;
const rnd = (n) => { seed = (Math.imul(seed, 1103515245) + 12345) >>> 0; return (seed >>> 8) % n; };
const wave = (n, k) => Int16Array.from({ length: n }, (_, i) => Math.round(18000 * Math.sin(i * (0.02 + k * 0.007)) + rnd(4000) - 2000));
const wavetable = (name, frames) => ({ name, flags: L.E_WT, adpcm: Uint8Array.from({ length: frames * L.WT_N }, () => rnd(256)) });
const sample = (name, n, k, more = {}) => ({ name, s: wave(n, k), root: 36 + k, loop: null, bars: 0, rate: L.RATES[k % 4], ...more });
const same = (a, b) => a.length === b.length && a.every((v, i) => v === b[i]);

// what cmd answers to text, which it reads from a file: Node waited forever here once, with a pipe to write so much into
function answer(cmd, args, text) {
  const file = "app/build/host/app_samples_in.txt";
  writeFileSync(file, text);
  const fd = openSync(file, "r");
  try {
    return execFileSync(cmd, args, { encoding: "utf8", maxBuffer: 1 << 28, stdio: [fd, "pipe", "inherit"] });
  } finally {
    closeSync(fd);
  }
}

// the command line's own bank, where it builds one from the same (no wavetables: it makes those from files)
function pythons(samples) {
  const code = `import sys, json; sys.path.insert(0, "tools"); import sampleio as sio
sp = json.load(sys.stdin)
sys.stdout.write(sio.user_bank([(p["name"], p["s"], p["root"], tuple(p["loop"]) if p["loop"] else None, p["bars"], p["rate"],
  p.get("flags", 0), p.get("cuts")) for p in sp]).hex())`;
  return Uint8Array.from(Buffer.from(answer(PY, ["-c", code], JSON.stringify(samples.map((p) => ({ ...p, s: Array.from(p.s) })))), "hex"));
}
const few = [sample("dusty snare", 700, 1), sample("kick", 300, 2, { flags: L.E_FACTORY }), sample("one", 1, 3),
  sample("pad F#3", 1500, 4, { loop: [100, 1400], bars: 4 }), sample("sliced", 900, 5, { cuts: [0, 16384, 40000] })];
if (!same(L.userBank(few), pythons(few))) throw new Error("the page's bank isn't the command line's");
const bank = L.userBank([...few.slice(0, 2), wavetable("glass", 2), ...few.slice(2), wavetable("reed", 4)]);

const upload = createHash("sha256");
for (const [cmd, args] of L.frames(bank)) upload.update(Uint8Array.from([0xF0, ...L.HDR, cmd, ...args, 0xF7]));
let place = 0, table = 0;
const entries = L.parseHeader(bank.subarray(0, L.BANK_HDR)).entries.map((e) => {
  const wt = L.isWt(e), sound = bank.subarray(e.adpOff, e.adpOff + (wt ? e.n : (e.n + 1) >> 1));
  return [e.name, wt || L.isFactory(e) ? 0 : ++place, e.rate, e.n, wt ? ++table : 0, wt ? -1 : e.root, L.crc32(sound)].join("|");
});

const ask = (x, lines) => answer(`app/build/host/${x}`, [], lines.join("\n") + "\n").trim().split("\n").slice(1);
const made = [10, 14, 15, 18, 27, 31, 36, 38, 40].map((f, i) => `make ${i + 21} ${f} 4`);
const stored = ask("app_samples_sd", made), plays = ask("app_samples_sd", stored.map((p) => `project ${p}`));

const b64 = (b) => Buffer.from(b).toString("base64");
const lines = (text, indent) => text.match(/.{1,110}/g).map((l) => `${indent}"${l}"`).join(" +\n");
writeFileSync(OUT, `package com.gabrii.spool8.samples

import kotlin.io.encoding.Base64

/** Made by tests/host/app_samples.mjs from the site's own code, the command line's and the firmware's. */
internal object SampleVectors {
    /** A bank as the samples page builds it. */
    val bank: ByteArray get() = Base64.decode(
${lines(b64(bank), "        ")},
    )

    /** Its entries: name, the user's place, rate, frames, the wavetable's place, root, the sound's CRC-32. 0 and -1 for none. */
    val entries = listOf(
${entries.map((e) => `        "${e}",`).join("\n")}
    )

    /** SHA-256 of all the messages that the samples page sends it with. */
    const val UPLOAD = "${upload.digest("hex")}"

    /** Projects by their format: the stored parts, then what the firmware has of them as it plays. */
    val projects = listOf(
${stored.map((p, i) => `        StoredVector(
            ${made[i].split(" ")[2]}, "${plays[i]}",
${p.split(",").map((part) => lines(b64(Buffer.from(part, "hex")), "            ")).join(",\n")},
        ),`).join("\n")}
    )
}

/**
 * [plays] as tests/host/app_samples.c says it: the sample values in use, one a bit, the 909 cymbals, the instruments and the
 * user's wavetables.
 */
internal class StoredVector(val format: Int, val plays: String, vararg parts: String) {
    val parts: List<ByteArray> = parts.map { Base64.decode(it) }
}
`);

// larger ones, some full: a place for each of the user's, sounds over the windows' seam
mkdirSync(BANKS, { recursive: true });
const full = Array.from({ length: 32 }, (_, k) => sample(`place ${k + 1}`, 11700 + rnd(100), k));
const random = (n) => Array.from({ length: n }, (_, k) => sample(`r${k}`, 1 + rnd(30000), rnd(60), { loop: rnd(2) ? [0, 1] : null }));
const tables = Array.from({ length: 16 }, (_, k) => wavetable(`table ${k + 1}`, 2 + rnd(15)));
const all = { full, tables, mixed: [...few, ...tables.slice(0, 3), ...random(5)], one: [sample("one", 1, 1)], long: [sample("long", 380000, 3)],
  random1: random(8), random2: random(11), random3: random(9) };
for (const [name, samples] of Object.entries(all)) {
  const img = L.userBank(samples);
  if (!samples.some(L.isWt) && !same(img, pythons(samples))) throw new Error(`${name}: the page's bank isn't the command line's`);
  writeFileSync(`${BANKS}/${name}.bin`, img);
  console.log(`  ${name}: ${samples.length} samples, ${img.length} B`);
}

// what the page says of one project's samples (parts.js pjSamples): its knobs' and its kits', in this format alone
const pjSamples = new Function(readFileSync("app/web/backup/parts.js", "utf8") + "\nreturn pjSamples;")();
const many = ask("app_samples_sd", Array.from({ length: 200 }, (_, i) => `make ${i + 1} 40 ${i % 2 ? 96 : 3}`));
writeFileSync(PAGE, many.map((p) => `${p} ${pjSamples(Uint8Array.from(Buffer.from(p.split(",")[0], "hex"))).filter((v) => v < 32).join(",")}`).join("\n"));
console.log(`  ${OUT}: ${entries.length} samples, ${stored.length} projects`);
