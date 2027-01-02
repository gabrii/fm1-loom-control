// SPDX-License-Identifier: MPL-2.0
// An install by the site's own JavaScript (tools/installer_page/control.js over base/web/fm1ota.js) on an FM-1 made of pipes
// (updater_pipe.c, base/bsp/tests/ldr_pipe.c), for clients/shared/src/androidHostTest/.../RealUpdateTest.kt to hold the
// companion app's against: each message it sends to the FM-1 on a line of its own, in hex, and after them what it said of how
// far it was ("say STEP PERCENT").
//   node tests/install/site.mjs PACKAGE RES|- fast|classic FM1...
// FM1...: what the FM-1 is after each restart, a command each (its arguments with a comma between)
import fs from "fs";
import { spawn } from "child_process";

const [pkg, res, mode, ...lives] = process.argv.slice(2);
// (the classic install's 10 ms before each answer, a few thousand of them, left out. And the 20 ms that a loader gets to give up
// before it's asked for a fast install, once: a program on a busy computer may need longer, and wouldn't hear it)
const later = globalThis.setTimeout, waits = { 10: 0, 20: 500 };
globalThis.setTimeout = (f, ms, ...args) => later(f, waits[ms] ?? ms, ...args);
if (mode === "classic") Object.defineProperty(globalThis, "navigator", { value: { userAgent: "X11; Linux x86_64" } });

const { Updater } = await import("../../base/web/fm1ota.js");
const { productOf, logicalImage, checkUfw, sha256hex } = await import("../../base/web/fm1pkg.js");
const { install, look } = await import("../../tools/installer_page/control.js");

const input = { name: "FM-1", state: "disconnected", open: async () => {}, onmidimessage: null };
const output = { name: "FM-1", state: "disconnected", open: async () => {}, send };
const midi = { inputs: new Map([["i", input]]), outputs: new Map([["o", output]]) };
let fm1 = null, asked = null;
function send(bytes) {
  if (output.state === "disconnected") throw new Error("disconnected");
  if (asked) asked.push(Buffer.from(bytes).toString("hex"));
  fm1.stdin.write(Buffer.from(bytes));
}
function start() {
  const life = lives.shift();
  if (!life) return;
  const [cmd, ...args] = life.split(",");
  const now = (fm1 = spawn(cmd, args, { stdio: ["pipe", "pipe", "inherit"] }));
  let heard = [];
  now.stdin.on("error", () => {});
  now.stdout.on("data", (part) => {
    for (const b of part) {
      if (b === 0xF0) heard = [];
      heard.push(b);
      if (b === 0xF7) input.onmidimessage?.({ data: Uint8Array.from(heard) });
    }
  });
  now.on("close", () => {
    input.state = output.state = "disconnected";
    later(start, 300);
  });
  input.state = output.state = "connected";
}
start();

const raw = new Uint8Array(fs.readFileSync(pkg)), product = productOf(raw), image = logicalImage(raw), said = [];
checkUfw(image);
if (/^FM-1_0/.test(product)) {                    // M-VAVE's own: fm1-base's page puts it back, SPOOL-8's doesn't
  asked = [];
  await new Updater(midi).install(image, product, null, await sha256hex(raw));
} else {
  const { resume } = await look(midi, null, () => {});
  asked = [];
  await install(midi, image, product, resume, (step, pct) => said.push(`say ${step} ${pct}`), () => {}, () => {});
}
if (res !== "-") {
  const why = await new Updater(midi).installRes(new Uint8Array(fs.readFileSync(res)), product);
  if (why) throw new Error(`resources: ${why}`);
}
process.stdout.write([...asked, ...said].join("\n") + "\n", () => process.exit(0));
