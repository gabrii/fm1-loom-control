// SPDX-License-Identifier: MPL-2.0
// A full backup by M-Flasher's own JavaScript (its web/lib, MIT, Copyright (c) 2026 Julius Vitkauskas, not in this repository)
// on an FM-1 made of pipes, for clients/shared/src/androidHostTest/.../RealFullBackupTest.kt to hold the companion app's
// against: each message it sends on a line of its own, in hex. In the order of its web/app.js: open, startTools, readFlash,
// leave.
//   node tests/install/m_flasher.mjs M_FLASHER HELPER.fwsc COPY FM1...
// COPY: the file for what it read. FM1...: what the FM-1 is after each restart, a command each (its arguments with a comma
// between)
import fs from "fs";
import { spawn } from "child_process";
import { pathToFileURL } from "url";

const [home, pkg, copy, ...lives] = process.argv.slice(2);
const lib = (name) => import(pathToFileURL(`${home}/web/lib/${name}.js`).href);
const { FINISH, Link, Unit } = await lib("protocol");
const { parsePackage } = await lib("formats");

let fm1 = null, came = null;
const input = { state: "disconnected", onmidimessage: null };
const output = {
  state: "disconnected",
  send(bytes) {
    if (output.state === "disconnected") throw new Error("disconnected");
    console.log(Buffer.from(bytes).toString("hex"));
    fm1.stdin.write(Buffer.from(bytes));
  },
};
function start() {
  const life = lives.shift();
  if (!life) return;
  const [cmd, ...args] = life.split(",");
  const now = (fm1 = spawn(cmd, args, { stdio: ["pipe", "pipe", "ignore"] }));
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
    setTimeout(start, 300);
  });
  input.state = output.state = "connected";
  came?.();
}
const next = () => new Promise((resolve) => { came = resolve; });

start();
let unit = new Unit(new Link(input, output));
console.error(await unit.identity());
const back = next();
await unit.serveUpdate(parsePackage(new Uint8Array(fs.readFileSync(pkg))).image, { finish: FINISH.APP, idleMs: 15000 });
await back;
unit = new Unit(new Link(input, output));
await unit.identity();
const info = await unit.info();
const flash = await unit.readAll(info.capacity);
await unit.check(0, info.capacity);
fs.writeFileSync(copy, flash);
const firmware = next();
unit.restart();
await firmware;
await new Unit(new Link(input, output)).identity();
fm1.stdin.end();
