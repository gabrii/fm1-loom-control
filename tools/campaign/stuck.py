#!/usr/bin/env python3
# SPDX-License-Identifier: MPL-2.0
"""stuck.py CAMPAIGN: a line for each job in a slot, or on the FM-1, that used no CPU at all for too long (watch_all.sh asks every 10 s). Two
programs that wait for each other look like that, and would wait for ever.

A job's sign is its processes with their CPU times. Gradle and Xcode work in processes of their own (daemons, simulators), so their jobs get
longer (STUCK_LONG_S, 600), and the FM-1's too: a song that plays there costs the Mac nothing. The others: STUCK_S, 150."""
import glob
import json
import os
import re
import subprocess
import sys
import time

run = os.path.join(sys.argv[1], "run")
state = os.path.join(run, "cpu.json")
limit, long_limit = float(os.environ.get("STUCK_S", 150)), float(os.environ.get("STUCK_LONG_S", 600))

procs, kids = {}, {}
for line in subprocess.run(["ps", "-Ao", "pid=,ppid=,time=,command="], stdout=subprocess.PIPE).stdout.decode(errors="replace").splitlines():
    pid, ppid, cpu, cmd = (line.split(None, 3) + [""])[:4]
    procs[pid] = (cpu, cmd)
    kids.setdefault(ppid, []).append(pid)


def tree(pid):
    return [pid] + [p for k in kids.get(pid, []) for p in tree(k)]


try:
    with open(state) as f:
        old = json.load(f)
except (OSError, ValueError):
    old = {}
now, new = time.time(), {}
for path in glob.glob(os.path.join(run, "*")):
    try:
        with open(path) as f:
            pid, began, what = f.read().rstrip("\n").split(" ", 2)
    except (OSError, ValueError):
        continue                                     # (a lock, or just over)
    if pid not in procs:
        continue                                     # (killed)
    slot, job = os.path.basename(path), tree(pid)
    sign = began + " " + " ".join(f"{p}:{procs[p][0]}" for p in sorted(job))
    since = old[slot][1] if slot in old and old[slot][0] == sign else now
    new[slot] = [sign, since]
    slow = slot == "fm1" or any(re.search("gradle|xcodebuild|simctl", procs[p][1]) for p in job)
    if now - since >= (long_limit if slow else limit):
        print(f"{'the FM-1' if slot == 'fm1' else 'slot ' + slot}: no CPU used for {int(now - since)} s by {what[:100]} "
              f"(now in: {procs[job[-1]][1][:100]})")
with open(f"{state}.{os.getpid()}", "w") as f:
    json.dump(new, f)
os.replace(f"{state}.{os.getpid()}", state)
