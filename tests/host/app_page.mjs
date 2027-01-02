// SPDX-License-Identifier: MPL-2.0
// The website's backup page without its screen, for the companion app's tests: page() is its code as SPOOL-8's site has it.
// Run by itself, it saves or restores as its buttons do, on an FM-1 that whoever runs it has (clients/shared's
// ServicesOnFirmwareTest): "send HEX", "forget" and "next MS" on stdout, the last one answered on stdin with a message
// in hex or "-", and "done" with what the page said at the end.
//   node tests/host/app_page.mjs save ID FILE [SLOT]          ID: the FM-1's identity; SLOT, from 0: that project alone
//   node tests/host/app_page.mjs restore ID FILE [FROM TO]
import { execFileSync } from "node:child_process";
import { readFileSync, writeFileSync } from "node:fs";
import { createInterface } from "node:readline";
import { fileURLToPath } from "node:url";

export function page(py, changed = (js) => js) {
  const js = execFileSync(py, ["-c", `
import re, sys
sys.path.insert(0, "tools")
import make_pages, make_installer_pages
page = make_installer_pages.our_name(make_pages.backup_tools()["backup/index.html"])
sys.stdout.write(re.search(r"// --- backup protocol: begin[^\\n]*\\n(.*?)\\n// one MIDI in/out pair", page, re.S).group(1))`],
    { encoding: "utf8", maxBuffer: 1 << 26 });
  return new Function(`${changed(js)}\nreturn { PB, EXTRAS };`)();
}

async function main([what, id, file, from, to = from]) {
  const { PB, EXTRAS } = page(process.env.PYTHON || "python3"), mine = EXTRAS.pick(id), P = mine.parts;
  const answers = createInterface({ input: process.stdin })[Symbol.asyncIterator]();
  const link = {
    lost: false,
    send(m) { console.log(`send ${Buffer.from(m).toString("hex")}`); return true; },
    drain() { console.log("forget"); },
    async read(ms) {
      console.log(`next ${Math.ceil(ms)}`);
      const m = (await answers.next()).value;
      return m === "-" ? null : [...Buffer.from(m, "hex")];
    },
  };
  const k = from === undefined ? null : Number(from), parts = (image) => PB.partsOf(PB.parse(image).objs, P).find((p) => p.k === k).objs;
  const said = [];
  if (what === "save") {
    let { image } = await PB.backup(link), sections = [];
    if (k !== null) {
      sections = (await P.save(link, k, parts(image))).sections;
      image = PB.only(image, P, k, k);
    } else for (const ex of mine) if (ex.backup) sections.push({ tag: ex.tag, data: await ex.backup(link) });
    writeFileSync(file, PB.join(image, sections));
  } else {
    const { image, sections } = PB.split(Uint8Array.from(readFileSync(file)));
    PB.parse(image);
    const code = await PB.restore(link, k === null ? image : PB.only(image, P, k, Number(to)));
    if (code) throw new Error(`refused: ${PB.ERRORS[code] || code}`);
    if (k !== null) said.push(await P.restored(link, Number(to), parts(image), sections));
    else for (const s of sections) {
      const ex = mine.find((e) => e.tag === s.tag), c = ex?.check(s.data);
      if (typeof c === "string") await ex.restore(link, s.data); else if (c) said.push(c.note);
    }
  }
  console.log(`done ${said.join(" ")}`);
  process.exit(0);
}
if (process.argv[1] === fileURLToPath(import.meta.url)) await main(process.argv.slice(2));
