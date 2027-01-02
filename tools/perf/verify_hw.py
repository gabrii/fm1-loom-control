#!/usr/bin/env python3
# SPDX-License-Identifier: MPL-2.0
"""Real-FM-1 hardware-in-the-loop benchmark, A/B profiling, and release QA harness.

Companion to tools/verify_opt.py for validating firmware changes directly on an
attached M-VAVE FM-1 over USB-MIDI and 10-channel USB Audio — using only
in-repo factory demo/stress scripts (zero private break WAVs, zero changes to
the user's sample bank).

Subcommands:
  pack [--out DIR]
      Generate 100%-factory dense project backups (pack_stress.loom8: stress,
      stress_new, stress_lace; pack_songs.loom8: techno, ambient, weave_demo)
      using app/build/host/loom_host.

  backup-user [file] [--repo DIR] [--force]
      Snapshot the attached FM-1's current user projects/presets once at the
      start of a QA campaign (default: build/hw_qa/session_user_backup.loom8).
      Refuses to overwrite an existing backup unless --force is passed.
      Verifies size > 1024 B and `fm1_backup.py info <file>`, and writes
      <file>.meta.json.

  restore-user [file] [--repo DIR] [--restorer PATH] [--no-auto-restorer]
               [--reflash PKG] [--no-clear-crashes]
      Restore user projects/presets once at the end of a QA campaign (default:
      build/hw_qa/session_user_backup.loom8) using the cached zero-SEL
      FM1B_AUTO_RESTORE restorer. Leaves firmware on the restorer unless
      --reflash PKG is passed; clears flash crash history unless
      --no-clear-crashes is passed.

  silence | unmute [--repo DIR]
      Every subcommand sets MASTER to 0 as it connects (and again after each
      flash or restart) and leaves it there, so nothing a test plays is heard:
      not while it runs, nor its last notes' tails, nor if it stops half way.
      The MASTER knob does nothing until `unmute` (stops, lets the tails end,
      then gives it back), `restore-user` (does the same at a campaign's end)
      or a restart. `silence` stops the song and sets MASTER to 0: after a
      test that was stopped by hand.

  save OUT.json [--pkg PKG | --no-flash] [--out DIR] [--packs DIR]
                [--tier {quick,standard,deep}]
                [--only stress,panel,overload,sweep,ui,stacks] [--no-record]
                [--no-mirror] [--no-backup] [--leave-stress] [--resume]
      Run the hardware profiling battery on a DEV build (./build.sh or
      ./build.sh --dev, LOOM_DIAG=1):
        - Tiers (used when --only is omitted):
            quick    : stress, stacks (preset_steps=1)
            standard : stress, sweep, ui, stacks (preset_steps=2, default)
            deep     : stress, panel, overload, sweep, ui, stacks (preset_steps=4)
        - panel: every engine, kit and effect and the sequencer's tricks in nine short songs of three packs (panel_eng,
          panel_fx, panel_songs: --only panel_fx plays one)
        - songs, extra, cover (by their names alone): the older sets, which panel covers. cover's packs: pack --only cover
        - overload: a dense song past the limits, and the same built up a part every two bars: guard,
          min_cap, lite, steals, and the load and the voices over time ("trace")
        - Escalate with `--pkg PKG --resume --tier deep` to keep already-recorded
          stress songs without re-restoring pack_stress.loom8. Not with --no-flash:
          the restorer's firmware would stay on after the next pack and be measured.
        - Safely backs up user projects/presets before touching slots and
          restores them on completion or error (unless --no-backup).
        - Plays those songs while recording 24 MHz
          cycle-accurate perf_read.py stages, worst-block peaks, per-engine
          costs, guard/dropout/steal counts, and optional 10-channel USB audio
          via sox + glitch_scan.py.
        - Runs a rapid polyphonic note-on + chord hold sweep across engines.
        - Exercises all UI modes, GLO > SEL > PROJECTS/SETTINGS/Screen submenus,
          8 Help cards, all 14 engines & presets, 5 factory kits, Large Type,
          Themes, and (when --dev mirror is built in) live 240x240 LCD captures.
        - Reads hardware stack watermarks (perf_read.py --stacks) and asserts
          zero crashes throughout.
      Zero-SEL unattended restore:
      By default, `save`, `compare`, and `restore-user` build/cache a local
      restorer package (`build/hw_qa/spool-restorer.fwsc`, compiled from the
      fork with `-DFM1B_AUTO_RESTORE=1`) and use it only to load factory packs
      and restore user backups without requiring physical `SEL` presses on the
      FM-1. Tested stock/candidate/release firmwares stay 100% unmodified.
      Pass `--no-auto-restorer` to fall back to manual `SEL` confirmation.

  compare BASE.json [CAND.json] [--pkg PKG | --no-flash] [--out DIR]
          [--tier {quick,standard,deep}] [--max-cpu-reg PCT]
          [--max-sweep-reg PCT] [--max-stack-drop BYTES]
          [--max-rms-diff DB] [--min-env-corr R]
      Compare two hardware JSON snapshots offline, or collect a fresh candidate
      snapshot on the attached FM-1 and compare against BASE.json. Also checks
      silicon-to-silicon USB WAV RMS and lag-tolerant envelope correlation when
      both WAV files exist on disk. Exits non-zero on any crash, USB audio
      glitch, audio A/B parity failure, CPU regression, or stack drop.

  release-qa [--pkg RELEASE.fwsc | --no-flash] [--out DIR]
             [--tier {quick,standard,deep}] [--no-songs] [--no-record]
      Validate an unmodified release package (BLE stack active, LOOM_DIAG=0):
      fast-install OTA flash, dense pre-loaded stress song playback with
      glitch_scan.py, tier-scaled UI/submenu/Help-card/preset/kit/Large-Type/
      Theme walkthrough via fm1_remote.py (quick skips UI, standard uses
      preset_steps=2, deep uses preset_steps=4), BLE advertising log check,
      and zero crashes.

Requirements:
  - Python with mido + python-rtmidi (and numpy + Pillow for audio/mirror checks)
  - Optional: sox (macOS CoreAudio / Linux ALSA recording for glitch_scan.py)
"""
import argparse
import hashlib
import json
import os
import re
import shutil
import signal
import subprocess
import sys
import tempfile
import time
from pathlib import Path

HARNESS_DIR = Path(__file__).resolve().parent
FORK_ROOT = HARNESS_DIR.parents[1]
DEFAULT_RESTORER = FORK_ROOT / "build" / "hw_qa" / "spool-restorer.fwsc"
DEFAULT_USER_BACKUP = FORK_ROOT / "build" / "hw_qa" / "session_user_backup.loom8"
TIERS = {
    "quick": {"only": {"stress", "stacks"}, "preset_steps": 1},
    "standard": {"only": {"stress", "sweep", "ui", "stacks"}, "preset_steps": 2},
    "deep": {"only": {"stress", "panel", "overload", "sweep", "ui", "stacks"}, "preset_steps": 4},
}
ROOT = FORK_ROOT
BASE_TOOLS = ROOT / "base" / "tools"
TOOLS = ROOT / "tools"
DEMOS = TOOLS / "demos"
DEFAULT_PACKS = ROOT / "build" / "hw_qa" / "packs"


def set_repo(path: Path) -> None:
    global ROOT, BASE_TOOLS, TOOLS, DEMOS, DEFAULT_PACKS
    ROOT = path.resolve()
    BASE_TOOLS = ROOT / "base" / "tools"
    TOOLS = ROOT / "tools"
    DEMOS = TOOLS / "demos"
    DEFAULT_PACKS = ROOT / "build" / "hw_qa" / "packs"
PY = sys.executable
UNMUTE_WAIT = 12.0                              # seconds: the longest echo and reverb tails
REC_DEVICE = os.environ.get("FM1_AUDIO", "")    # (the FM-1's audio input; else found as it connects: rec_device)

GLO_ALL = [
    "Mix", "Send FX 1", "Send FX 2", "Master EQ", "Master FX",
    "Master Filter", "Master Out", "Shared LFO", "Debug",
]
EG_STD = [
    "knit", "rayon", "jacquard", "bellows", "cane", "voile", "sample",
    "slice", "kit", "midi", "acid", "tulle", "lace", "tartan",
]
SWEEP_ENGINES = [
    "knit", "rayon", "jacquard", "bellows", "cane",
    "voile", "sample", "slice", "kit", "acid", "tulle", "lace", "tartan",
]
WHITE_K = [0, 2, 4, 6, 7, 9, 11, 12, 14, 16, 18, 19, 21, 23, 24, 26]
CHORD6 = [WHITE_K[i] for i in (1, 3, 5, 7, 9, 11)]

STRESS_SLOTS = ((1, "stress", 15), (2, "stress_new", 15), (3, "stress_lace", 15))
SONG_SLOTS = ((1, "techno", 30), (2, "ambient", 38))
EXTRA_SLOTS = ((1, "weave_demo", 15), (2, "weave_live", 15), (3, "dense_v035", 15))
COVER_DIR = HARNESS_DIR / "songs"                # the cover songs, 8 bars each (a pack: three of them, its slots 1..3)
COVER_PACKS = {
    "cover_eng1": ("cover_braids", "cover_tartan", "cover_lace"),
    "cover_eng2": ("cover_fm", "cover_knit", "cover_smp"),
    "cover_drums": ("cover_kitx", "cover_kit909", "cover_kit"),
    "cover_fx": ("cover_psx", "cover_shimmer", "cover_slots"),
    # the same ground in fewer packs, a part of the firmware each (synth engines; kits and effects; sequencer and music)
    "panel_eng": ("panel_cane", "panel_wave", "panel_knit"),
    "panel_fx": ("panel_kits", "panel_hall", "panel_plate"),
    "panel_songs": ("panel_seq", "techno", "ambient"),
    "overload": ("overload", "overload_steps"),  # (by its name alone: does the firmware give way? its "trace")
}
COVER_SECS = {"overload": 25, "overload_steps": 41, "panel_seq": 30, "techno": 30, "ambient": 38}   # (the others: 15)
SONG_ORDER = {"techno": "song 3:4 4:4 5:8", "ambient": "song 1:2 2:2 3:4 4:2"}   # the bars of these that the packs play


def cover_packs(only: set) -> list:
    """the cover packs that `only` names: a group ("cover", "panel"), or one by its name"""
    return [p for p in COVER_PACKS if p in only or ("_" in p and p.split("_")[0] in only)]

_fr = None
_pr = None
_gs = None
_dev = None


def _load_hw_modules():
    global _fr, _pr, _gs
    if _fr is None:
        for p in (str(BASE_TOOLS), str(TOOLS), str(DEMOS)):
            if p not in sys.path:
                sys.path.insert(0, p)
        import fm1_remote as fr  # noqa: E402
        import perf_read as pr  # noqa: E402
        _fr, _pr = fr, pr
        try:
            import glitch_scan as gs  # noqa: E402
            _gs = gs
        except ImportError:
            _gs = None


# ------------------------------------------------------------ Factory packs ---

def _setup_lines(song: str) -> list[str]:
    if song == "dense_v035":
        return [
            "bpm 124",
            "track 1",
            "hits 1 1 1 x...x...x...x...",
            "hits 1 1 2 ....x.......x...",
            "hits 1 1 3 x.x.x.x.x.x.x.x.",
            "hits 1 1 4 ..x.......x.....",
            "tap SEQ",
            "key b0 down",
            "turn K2 -5",
            "key b0 up",
            "key b2 down",
            "turn K2 -3",
            "key b2 up",
            "turn SELECT 1",
            "spin K3 2",
            "turn SELECT -1",
            "lock 1 1 5 cut 40",
            "lock 1 1 9 cut 60",
            "track 2",
            "preset 2 tartan tartan",
            "pat 2 1 16",
            "notes 2 1 1 1 100 C3",
            "notes 2 1 5 1 90 Eb3",
            "notes 2 1 9 1 105 G3",
            "notes 2 1 13 1 95 Bb3",
            "trick 2 1 5 multiply 2",
            "trick 2 1 9 random 3",
            "lock 2 1 5 cut 45",
            "lock 2 1 9 res 70",
            "track 3",
            "preset 3 acid acid",
            "pat 3 1 16",
            "notes 3 1 1 1 120 C2",
            "notes 3 1 4 1 100 C3",
            "notes 3 1 7 1 110 Eb2",
            "notes 3 1 10 1 115 F2",
            "trick 3 1 4 porta 2",
            "track 4",
            "preset 4 voile voile",
            "pat 4 1 16",
            "notes 4 1 1 8 90 C3 Eb3 G3 Bb3",
            "notes 4 1 9 8 90 Ab2 C3 Eb3 G3",
            "track 14",
            "modlane 1 2 cut glide",
            "modlane 1 3 res step",
            "mst pump 40",
            "mst pumpby kick",
            "mst dfilt 48",
            "mst fres 80",
            "tap HOME",
            "song 1:4 2:4",
            "songloop 0",
        ]
    src = COVER_DIR / f"{song}.xy"
    if not src.exists():
        src = DEMOS / f"{song}.xy"
    lines = src.read_text().splitlines()
    if song == "weave_live":
        out = []
        for ln in lines:
            if ln.strip().startswith(("turn ALGO", "tap PLAY", "wav ")):
                break
            if ln.strip() and not ln.lstrip().startswith("#") and not ln.startswith(("master ", "samples ")):
                out.append(ln)
        out.extend(["song 1:4", "songloop 0"])
        return out
    for i, ln in enumerate(lines):
        if ln.strip() == "tap HOME":
            return [
                x for x in lines[:i]
                if x.strip() and not x.lstrip().startswith("#")
                and not x.startswith(("master ", "samples "))
            ]
    raise RuntimeError(f"verify_hw: no 'tap HOME' marker in {src}")


def build_factory_packs(out_dir: Path, host_bin: Path | None = None, verify: bool = True, only: set | None = None) -> dict:
    """Build 100%-factory dense project backups via loom_host (zero private WAVs)."""
    host = host_bin or (ROOT / "app" / "build" / "host" / "loom_host")
    if not host.exists():
        raise SystemExit(f"verify_hw: host simulator missing ({host}); run ./build.sh --host first")
    out_dir.mkdir(parents=True, exist_ok=True)

    pack_specs = {
        "stress": (["stress", "stress_new", "stress_lace"], {}),
        "songs": (
            ["techno", "ambient", "weave_demo"],
            SONG_ORDER,
        ),
        "extra": (
            ["weave_demo", "weave_live", "dense_v035"],
            {"weave_demo": "song 1:2 2:2 3:2 4:2"},
        ),
    }
    pack_specs = {k: v for k, v in pack_specs.items() if not only or k in only}
    pack_specs.update({k: (list(COVER_PACKS[k]), SONG_ORDER) for k in cover_packs(only or {"cover"})})
    built = {}
    for name, (songs, overrides) in pack_specs.items():
        script = [f"# verify_hw factory pack: {name}", "master 4096"]
        for slot, song in enumerate(songs, 1):
            if slot > 1:
                script.append("projnew")
            lines = _setup_lines(song)
            if song in overrides:
                lines = [ln for ln in lines if not ln.startswith("song ")] + [overrides[song]]
            script += lines
            script += [f"projsave {slot} {song}", "wait 200"]
        pack_path = out_dir / f"pack_{name}.loom8"
        script.append(f"backup out:pack_{name}.loom8")
        xy_path = out_dir / f"pack_{name}.xy"
        xy_path.write_text("\n".join(script) + "\n")
        r = subprocess.run([str(host), str(xy_path), str(out_dir)], capture_output=True, text=True)
        (out_dir / f"pack_{name}.log").write_text(r.stdout + r.stderr)
        if r.returncode != 0 or not pack_path.exists():
            raise SystemExit(
                f"verify_hw: failed to build pack_{name}.loom8 (rc={r.returncode})\n"
                f"{r.stdout[-1200:]}\n{r.stderr[-1200:]}"
            )
        print(f"  ok   {pack_path} ({pack_path.stat().st_size} B)", flush=True)
        built[name] = str(pack_path)
        if verify:
            with tempfile.TemporaryDirectory(prefix=f"verify_hw_{name}_") as td:
                for slot, song in enumerate(songs, 1):
                    other = 3 if slot == 2 else 2
                    # (another project first: the restore left slot 1 open; a pack of two songs has no slot 3, nor needs it)
                    first = "" if other > len(songs) else (
                        f"row PROJECT {other}\nwait 200\ntap SEL\nwait 500\nsaid LOADED slot {other}\n"
                        f"tap SEL\nwait 300\nrow Projects\nwait 200\ntap SEL\nwait 300\n")
                    play_xy = Path(td) / f"play_{slot}.xy"
                    play_xy.write_text(
                        f"master 4096\nrestore {pack_path}\nexpect restore_rc 0\nwait 300\nlisten\n"
                        f"tap GLO\nwait 300\ntap SEL\nwait 300\nrow Projects\nwait 200\ntap SEL\nwait 300\n"
                        f"{first}row PROJECT {slot}\nwait 200\ntap SEL\nwait 500\nsaid LOADED slot {slot}\n"
                        f"tap HOME\nwait 300\ntap HOME\nwait 300\nstats reset\ntap PLAY\n"
                        f"wait 1000\nsaid Play\nwait 90000\nexpect playing 0\nstats\n"
                    )
                    pr = subprocess.run(
                        [str(host), str(play_xy), td], capture_output=True, text=True,
                        env={**os.environ, "LOOM_LOAD": "0"},
                    )
                    if pr.returncode != 0:
                        raise SystemExit(
                            f"verify_hw: pack_{name} slot {slot} ({song}) failed host playback\n"
                            f"{pr.stdout[-1200:]}\n{pr.stderr[-1200:]}"
                        )
                    st = [ln for ln in (pr.stdout + pr.stderr).splitlines() if ln.startswith("stats:")]
                    print(f"       slot {slot} ({song}): {st[-1] if st else 'ok'}", flush=True)
    return built


def _ensure_packs(packs_dir: Path, only: set) -> Path:
    if not (packs_dir / "pack_stress.loom8").exists() or not (packs_dir / "pack_songs.loom8").exists() or not (packs_dir / "pack_extra.loom8").exists():
        print(f"==> Generating factory stress/song/extra packs in {packs_dir} ...", flush=True)
        build_factory_packs(packs_dir, verify=False, only={"stress", "songs", "extra"})
    lack = {p for p in cover_packs(only) if not (packs_dir / f"pack_{p}.loom8").exists()}
    if lack:
        print(f"==> Generating the cover packs in {packs_dir} ...", flush=True)
        build_factory_packs(packs_dir, verify=False, only=lack)
    return packs_dir


# --------------------------------------------------------- Device control ---

def connect(tries: int = 45):
    global _dev
    _load_hw_modules()
    for _ in range(tries):
        try:
            _dev = _fr.FM1()
            rec_device(_dev.name)
            silence()                       # (a restart gave MASTER back to its knob: before anything can play)
            return _dev
        except SystemExit:
            time.sleep(1.0)
    raise SystemExit("verify_hw: no FM-1 found on USB-MIDI")


def silence():
    """MASTER at 0, whatever its knob says: nothing a test plays is heard (USB audio, and so the recordings, are not
    changed by MASTER). Nothing here gives it back but unmute: not the end of a run, whose last notes may still ring"""
    for _ in range(2):                          # (twice: the FM-1 may drop one of several frames back to back)
        _dev.run(["master", "0"])


def disconnect():
    global _dev
    if _dev is not None:
        try:
            _dev.sysex(_fr.SR + [2])  # BYE screen reader
        except Exception:
            pass
        for p in (_dev.out, _dev.inp):
            try:
                p.close()
            except Exception:
                pass
    _dev = None


def run(*cmds):
    _dev.run([str(c) for c in cmds])


def release_all():
    _dev.btn = 0
    _dev.keys = 0
    _dev.buttons()
    time.sleep(0.06)
    _dev.keys_send()
    time.sleep(0.06)
    silence()
    time.sleep(0.05)


def where(retries: int = 5) -> str:
    s = ""
    for _ in range(retries):
        _dev.sysex(_fr.SR + [1, 1])
        time.sleep(0.12)
        for _ in _dev.inp.iter_pending():
            pass
        _dev.sysex(_fr.SR + [3])
        s = " ".join(
            f[2:].decode("latin1", "replace")
            for f in _dev.frames(_fr.SR, 0.85, until=lambda f: f[:2] == b"\x10\x00")
            if f and f[0] == 16
        )
        if s.strip():                           # (FX I, FX II: before 0.45)
            return re.sub(r"\bFX (II?)\b", lambda m: f"FX {len(m[1])}", s)
        time.sleep(0.15)
    return s


def crash_log() -> list[str]:
    _dev.sysex(_fr.LG)
    return [f.decode("latin1", "replace") for f in _dev.frames(_fr.LG, 2.0, until=lambda f: f == b"end") if f != b"end"]


def crashes_list():
    _dev.sysex(_fr.LH)
    raw = [f.decode("latin1", "replace") for f in _dev.frames(_fr.LH, 2.0, until=lambda f: f.startswith(b"end "))]
    return _fr.parse_crash_frames(raw)


def assert_no_crash(tag: str, base_crashes: int = 0) -> int:
    recs, _ = crashes_list()
    if len(recs) > base_crashes:
        print(f"!! CRASH DETECTED after {tag}: {recs}", flush=True)
        for ln in crash_log():
            print("  log:", ln, flush=True)
        raise RuntimeError(f"crash detected after {tag}")
    return len(recs)


def device_info() -> str:
    disconnect()
    time.sleep(0.25)
    r = subprocess.run([PY, str(BASE_TOOLS / "fm1_install.py"), "--info"], capture_output=True, text=True)
    connect()
    return r.stdout.strip()


def flash_pkg(pkg: str | Path) -> str:
    disconnect()
    time.sleep(0.4)
    print(f"==> Flashing {pkg} ...", flush=True)
    r = subprocess.run([PY, str(BASE_TOOLS / "fm1_install.py"), str(pkg), "--yes"])
    if r.returncode != 0:
        raise SystemExit(f"verify_hw: fm1_install.py failed (rc={r.returncode})")
    time.sleep(4.0)
    connect()
    time.sleep(0.6)
    ident = device_info()
    print(f"  identity: {ident}", flush=True)
    return ident


def backup_device(path: Path):
    disconnect()
    time.sleep(0.4)
    path.parent.mkdir(parents=True, exist_ok=True)
    print(f"==> Backing up current FM-1 projects/presets -> {path} ...", flush=True)
    r = subprocess.run([PY, str(BASE_TOOLS / "fm1_backup.py"), "backup", str(path), "--magic", "LM8B"])
    connect()
    if r.returncode != 0:
        raise SystemExit(f"verify_hw: fm1_backup.py backup failed (rc={r.returncode})")


def ensure_restorer(restorer_arg: str | Path | None = None) -> Path:
    """Return a local FM1B_AUTO_RESTORE DEV .fwsc package, building & caching it once if missing."""
    path = Path(restorer_arg) if restorer_arg else DEFAULT_RESTORER
    if path.exists():
        return path
    if restorer_arg:
        raise SystemExit(f"verify_hw: restorer package not found: {path}")
    print(f"==> Building cached unattended QA restorer -> {path} ...", flush=True)
    path.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="fm1_restorer_") as td:
        wt = Path(td) / "repo"
        base_wt = wt / "base"
        bsp_wt = base_wt / "bsp"
        subprocess.run(
            ["git", "-C", str(FORK_ROOT), "worktree", "add", "--detach", str(wt), "HEAD"],
            check=True,
        )
        try:
            base_sha = subprocess.check_output(
                ["git", "-C", str(wt), "ls-tree", "HEAD", "base"], text=True
            ).split()[2]
            subprocess.run(
                ["git", "-C", str(FORK_ROOT / "base"), "worktree", "add", "--detach", str(base_wt), base_sha],
                check=True,
            )
            try:
                bsp_sha = subprocess.check_output(
                    ["git", "-C", str(base_wt), "ls-tree", "HEAD", "bsp"], text=True
                ).split()[2]
                if bsp_wt.exists():
                    bsp_wt.rmdir()
                subprocess.run(
                    ["git", "-C", str(FORK_ROOT / "base" / "bsp"), "worktree", "add", "--detach", str(bsp_wt), bsp_sha],
                    check=True,
                )
                try:
                    tc = FORK_ROOT / "base" / ".toolchain"
                    if tc.exists():
                        (base_wt / ".toolchain").symlink_to(tc)
                    env = dict(os.environ)
                    prev_cflags = env.get(
                        "FM1B_OPEN_CFLAGS",
                        "-faddrsig -mllvm -enable-machine-outliner -DFM_COPEX=1",
                    )
                    if "FM1B_AUTO_RESTORE" not in prev_cflags:
                        prev_cflags += " -DFM1B_AUTO_RESTORE=1"
                    env["FM1B_OPEN_CFLAGS"] = prev_cflags
                    subprocess.run(["./build.sh", "--dev"], cwd=str(wt), env=env, check=True)
                    built = wt / "app" / "build" / "loom-usb.fwsc"
                    if not built.exists():
                        raise SystemExit(f"verify_hw: restorer build did not produce {built}")
                    shutil.copy2(built, path)
                finally:
                    tc_link = base_wt / ".toolchain"
                    if tc_link.is_symlink():
                        tc_link.unlink()
                    subprocess.run(
                        ["git", "-C", str(FORK_ROOT / "base" / "bsp"), "worktree", "remove", "--force", str(bsp_wt)],
                        check=False,
                    )
            finally:
                subprocess.run(
                    ["git", "-C", str(FORK_ROOT / "base"), "worktree", "remove", "--force", str(base_wt)],
                    check=False,
                )
        finally:
            subprocess.run(
                ["git", "-C", str(FORK_ROOT), "worktree", "remove", "--force", str(wt)],
                check=False,
            )
    return path


def clear_crashes():
    disconnect()
    time.sleep(0.25)
    r = subprocess.run([PY, str(BASE_TOOLS / "fm1_remote.py"), "crashes", "--clear"], capture_output=True, text=True)
    connect()
    if r.returncode != 0:
        raise SystemExit(f"verify_hw: crashes --clear failed: {r.stderr.strip() or r.stdout.strip()}")


def restore_backup(path: Path, restorer: Path | None = None, reflash_pkg: str | Path | None = None):
    if restorer is not None:
        flash_pkg(restorer)
        disconnect()
        time.sleep(0.4)
        print(f"==> Unattended restore of {path.name} (FM1B_AUTO_RESTORE) ...", flush=True)
    else:
        disconnect()
        time.sleep(0.4)
        print(f"\n{'='*72}\n*** ACTION REQUIRED: Press SEL on the FM-1 now to confirm restore of {path.name} ***\n{'='*72}\n", flush=True)
    r = subprocess.run([PY, str(BASE_TOOLS / "fm1_backup.py"), "restore", str(path), "--yes"])
    time.sleep(2.0)
    connect()
    time.sleep(0.4)
    if r.returncode != 0:
        raise SystemExit(f"verify_hw: fm1_backup.py restore failed (rc={r.returncode})")
    if restorer is not None and reflash_pkg is not None:
        flash_pkg(reflash_pkg)


def unmute():
    """MASTER its knob's again: only with the song stopped, no key held and the last notes' tails over"""
    stop()
    if is_playing(where()):
        raise SystemExit("verify_hw: the FM-1 still plays: MASTER left at 0")
    release_all()
    time.sleep(UNMUTE_WAIT)
    run("master", "pot", "wait", 100)
    print("==> MASTER is the knob's again", flush=True)


# ----------------------------------------------------------- UI navigation ---

def is_playing(s: str) -> bool:
    return re.search(r"\bplaying, tempo", s) is not None


def stop():
    if is_playing(where()):
        run("tap", "PLAY", "wait", 500)


def close_lists() -> str:
    for _ in range(5):
        s = where()
        if " list." not in s and "?" not in s:
            return s
        run("tap", "HOME", "wait", 280)
    return where()


def glo(page: str) -> str:
    s = where()
    for _ in range(4):
        if s.split(",")[0].lower() in [x.lower() for x in GLO_ALL] and " list." not in s and "?" not in s:
            break
        run("tap", "HOME" if (" list." in s or "?" in s) else "GLO", "wait", 350)
        s = where()
    for _ in range(len(GLO_ALL) + 3):
        if s.lower().startswith(page.lower() + ","):
            return s
        m = re.search(r"page (\d+) of (\d+)", s)
        cur = int(m.group(1)) if m else 1
        want = GLO_ALL.index(page) + 1
        run("turn", "SELECT", 1 if cur < want else -1, "wait", 260)
        s = where()
    if s.lower().startswith(page.lower() + ","):
        return s
    raise SystemExit(f"verify_hw: could not reach GLO page {page}: {s!r}")


def open_glo_submenu(name: str) -> str:
    close_lists()
    glo("Mix")
    s = ""
    for _ in range(4):
        run("tap", "SEL", "wait", 380)
        s = where()
        if " list." in s:
            break
    else:
        raise SystemExit(f"verify_hw: GLO list did not open: {s!r}")
    for _ in range(10):
        if re.search(r", 1 of \d+", s):
            break
        run("turn", "SELECT", -5, "wait", 180)
        s = where()
    for _ in range(8):
        if re.search(rf"\b{re.escape(name)}\b", s, re.I):
            break
        run("turn", "SELECT", 1, "wait", 180)
        s = where()
    else:
        raise SystemExit(f"verify_hw: no {name} in GLO list: {s!r}")
    run("tap", "SEL", "wait", 380)
    return where()


def arrange() -> str:
    close_lists()
    for _ in range(5):
        s = where()
        if s.startswith("Arrange,") and " list." not in s and "?" not in s:
            return s
        run("tap", "HOME", "wait", 320)
    raise SystemExit(f"verify_hw: could not reach Arrange: {where()!r}")


def on_edit() -> str:
    close_lists()
    for _ in range(5):
        s = where()
        if s.startswith("Engine,") and " list." not in s and "?" not in s:
            return s
        run("tap", "HOME" if (" list." in s or "?" in s) else "EDIT", "wait", 320)
    raise SystemExit(f"verify_hw: could not reach Engine: {where()!r}")


def tap_page1(btn: str) -> str:
    """Tap a mode button and ensure page 1 is shown (handles v0.42+ per-button page memory)."""
    run("tap", btn, "wait", 260)
    s = where()
    m = re.search(r"page (\d+) of (\d+)", s)
    if m and int(m.group(1)) != 1:
        run("tap", btn, "wait", 260)
        s = where()
    return s


def set_usb_full():
    s = open_glo_submenu("SETTINGS")
    for _ in range(12):
        if "USB AUDIO" in s:
            break
        run("turn", "SELECT", 1, "wait", 180)
        s = where()
    if "USB AUDIO" not in s:
        raise SystemExit(f"verify_hw: no USB AUDIO in SETTINGS list: {s!r}")
    for _ in range(4):
        if "USB AUDIO full" in s:
            break
        run("turn", "ALGO", 1, "wait", 280)
        s = where()
    close_lists()
    time.sleep(3.8)  # let autosave finish before audio playback
    if "USB AUDIO full" not in s:
        raise SystemExit(f"verify_hw: USB AUDIO did not switch to full: {s!r}")


def open_proj(slot: int) -> bool:
    s = open_glo_submenu("PROJECTS")
    for _ in range(10):
        if re.search(r", 1 of \d+", s):
            break
        run("turn", "SELECT", -5, "wait", 200)
        s = where()
    for _ in range(8):
        if re.search(rf"\bPROJ(ECT)? {slot}\b", s, re.I):     # (PROJ: before 0.45)
            break
        run("turn", "SELECT", 1, "wait", 180)
        s = where()
    else:
        raise SystemExit(f"verify_hw: no PROJECT {slot} in PROJECTS list: {s!r}")
    tail = re.split(rf"\bproj(?:ect)? {slot}\b", s.lower())[1][:12]
    if "open" in tail:
        close_lists()
        return False
    run("tap", "SEL", "wait", 550)
    if "?" in where():
        run("tap", "SEL", "wait", 650)
    for _ in range(14):
        s = where()
        if " list." not in s and "?" not in s:
            return True
        time.sleep(0.4)
    raise SystemExit(f"verify_hw: load PROJECT {slot} did not finish: {s!r}")


def load_slot_song(slot: int) -> str:
    if not open_proj(slot):
        open_proj(1 if slot == 2 else 2)     # (not 3: a pack may hold two songs)
        open_proj(slot)
    s = arrange()
    for _ in range(4):
        if s.startswith("Song,"):
            return s
        run("turn", "SELECT", 1 if s.startswith("Arrange,") else -1, "wait", 280)
        s = where()
    raise SystemExit(f"verify_hw: could not reach Song page: {s!r}")


def new_project():
    s = open_glo_submenu("PROJECTS")
    for _ in range(10):
        if "NEW PROJECT" in s:
            break
        run("turn", "SELECT", 1, "wait", 180)
        s = where()
    if "NEW PROJECT" not in s:
        raise SystemExit(f"verify_hw: no NEW PROJECT in PROJECTS list: {s!r}")
    run("tap", "SEL", "wait", 380)
    if "?" in where():
        run("tap", "SEL", "wait", 750)
    close_lists()


def select_track(t: int) -> str:
    for _ in range(16):
        s = on_edit()
        m = re.search(r"\bT(\d+) ", s)
        if m and int(m.group(1)) == t:
            return s
        cur = int(m.group(1)) if m else 0
        run("turn", "ALGO", 1 if cur < t else -1, "wait", 240)
    raise SystemExit(f"verify_hw: could not select T{t}: {where()!r}")


def select_engine(name: str, force_reload: bool = False) -> str:
    s = on_edit()
    m = re.search(r"\bengine ([a-z0-9-]+)", s)
    if m and m.group(1) == name and not force_reload:
        return s
    if m and m.group(1) == name and force_reload:
        other = "rayon" if name != "rayon" else "knit"
        select_engine(other, force_reload=False)
    run("tap", "SEL", "wait", 350)
    s = where()
    if not re.search(r"\bENGINE ([a-z0-9-]+)", s):
        for _ in range(10):
            if re.search(r", 1 of \d+", s):
                break
            run("turn", "SELECT", -5, "wait", 160)
            s = where()
        for _ in range(16):
            if re.search(r"\bENGINE ([a-z0-9-]+)", s):
                break
            run("turn", "SELECT", 1, "wait", 160)
            s = where()
    # Scan clamped ALGO list in both directions so engine picker order never matters
    found = False
    for step_dir in (1, -1):
        prev = None
        for _ in range(20):
            s = where()
            m = re.search(r"\bENGINE ([a-z0-9-]+)", s)
            if not m:
                raise SystemExit(f"verify_hw: could not locate ENGINE row in list: {s!r}")
            now = m.group(1)
            if now == name:
                found = True
                break
            if now == prev:
                break
            prev = now
            run("turn", "ALGO", step_dir, "wait", 150)
        if found:
            break
    if not found:
        raise SystemExit(f"verify_hw: could not find engine {name} in list: {s!r}")
    run("tap", "SEL", "wait", 580)
    s = on_edit()
    if f"engine {name}" not in s:
        raise SystemExit(f"verify_hw: engine is not {name}: {s!r}")
    return s


def set_poly():
    on_edit()
    run("turn", "SELECT", 1, "wait", 280)
    for _ in range(6):
        if "mode poly" in where():
            break
        run("turn", "K1", -1, "wait", 200)
    run("turn", "SELECT", -1, "wait", 280)


def chord(ks: list[int], down: int):
    m = 0
    for k in ks:
        m |= 1 << k
    _dev.keys = (_dev.keys | m) if down else (_dev.keys & ~m)
    _dev.keys_send()


# ------------------------------------------------------- Audio & telemetry ---

def _sox_available() -> bool:
    _load_hw_modules()
    return shutil.which("sox") is not None and _gs is not None


def rec_device(port: str):
    """Upstream's LOOM-8 and this fork's SPOOL-8 each give the audio input their USB name. A Mac may keep an older name for the MIDI port, the
    one it first saw that FM-1 with: there the name is the audio input's own"""
    global REC_DEVICE
    if not os.environ.get("FM1_AUDIO"):
        seen = [port]
        if sys.platform == "darwin":
            seen.insert(0, subprocess.run(["system_profiler", "SPAudioDataType"], capture_output=True, text=True).stdout)
        found = [m[0] for m in (re.search(r"(?:SPOOL|LOOM)-8 (?:SD )?FM-1", s) for s in seen) if m]
        REC_DEVICE = found[0] if found else "SPOOL-8 FM-1"


def record_start(wav_path: Path):
    wav_path.parent.mkdir(parents=True, exist_ok=True)
    driver = "coreaudio" if sys.platform == "darwin" else "alsa"
    p = subprocess.Popen(
        # (sox's own buffer holds 5 ms of the 10 channels: under a build's load it loses samples and stops; this one 150 ms,
        # and four of them in its CoreAudio driver)
        # (SPOOL_REC_EXACT=1: no dither, the samples as they came: two builds compared to the last bit)
        ["sox", "-q", *(["-D"] if os.environ.get("SPOOL_REC_EXACT") else []), "--buffer", "262144", "-t", driver, REC_DEVICE, "-b", "16",
         str(wav_path)],
        stdout=subprocess.DEVNULL,
        stderr=subprocess.PIPE,
    )
    time.sleep(1.2)
    return p, wav_path


def record_stop_and_analyze(rec) -> dict:
    import numpy as np
    p, wav_path = rec
    if p.poll() is not None:
        print(f"    the recorder had stopped by itself ({p.returncode}): {p.stderr.read().decode(errors='replace')[-300:]}", flush=True)
    else:
        p.send_signal(signal.SIGINT)
    try:
        p.wait(timeout=10)
    except subprocess.TimeoutExpired:
        p.kill()
        p.wait()
    r = subprocess.run([PY, str(DEMOS / "glitch_scan.py"), str(wav_path)], capture_output=True, text=True)
    scan_line = (r.stdout.strip() or r.stderr.strip())
    x, fs = _gs.read(str(wav_path))
    dur = len(x) / fs
    st = x[:, :2].astype(np.float64) / 32768.0
    rms = float(np.sqrt(np.mean(st ** 2)))
    peak = float(np.max(np.abs(st)))
    rms_db = round(float(20 * np.log10(max(rms, 1e-12))), 2)
    peak_db = round(float(20 * np.log10(max(peak, 1e-12))), 2)
    m_rep = re.search(r"repeat (\d+)", scan_line)
    m_z = re.search(r"zeros (\d+)", scan_line)
    m_h = re.search(r"hold (\d+)", scan_line)
    return {
        "wav": str(wav_path),
        "seconds": round(dur, 2),
        "channels": int(x.shape[1]),
        "fs": int(fs),
        "rms_db": rms_db,
        "peak_db": peak_db,
        "repeat": int(m_rep.group(1)) if m_rep else -1,
        "zeros": int(m_z.group(1)) if m_z else -1,
        "hold": int(m_h.group(1)) if m_h else -1,
        "scan": scan_line,
    }


def song_step(song: str, secs: float) -> int:
    """which entry of the song's line (from 1) plays SECS after PLAY: overload_steps adds a part with each"""
    lines = _setup_lines(song)
    bpm = float(next(ln.split()[1] for ln in lines if ln.startswith("bpm ")))
    bars = [int(x.split(":")[1]) for x in next(ln for ln in lines if ln.startswith("song ")).split()[1:]]
    at = 0.0
    for i, n in enumerate(bars, 1):
        at += n * 240.0 / bpm
        if secs < at:
            return i
    return len(bars)


def gave_way(song: str, trace: list) -> dict | None:
    """the first reading with fewer than 16 voices allowed: {"s": its time, "after": the reading before it (none: 0), "step":
    [the first, the last step it can fall in]}; None: never. (readings are about a second apart, the first some 8 to 12 s in)"""
    before = 0.0
    for r in trace:
        if r[3] is not None and r[3] < 16:
            return {"s": r[0], "after": before, "step": [song_step(song, before), song_step(song, r[0])]}
        before = r[0]
    return None


def gave_way_text(song: str, trace: list) -> str:
    g = gave_way(song, trace)
    if not g:
        return f"16 voices allowed at each of {len(trace)} readings" if trace else "no readings"
    a, b = g["step"]
    return f"under 16 voices from {g['after']:.1f}..{g['s']:.1f} s, step {a if a == b else f'{a}..{b}'}"


def play_slot(slot: int, name: str, expected_secs: int, out_dir: Path,
              has_prof: bool = True, record: bool = True) -> dict:
    print(f"  [song] slot {slot}: {name} (~{expected_secs}s)...", flush=True)
    stop()
    load_slot_song(slot)
    run("master", 0, "wait", 150)  # keep speaker silent while recording USB audio
    rec = record_start(out_dir / f"rec_{name}.wav") if record else None
    p0 = None
    if has_prof:
        try:
            p0 = _pr.snap(_dev, reset_worst=True)
        except TimeoutError:
            p0 = None
    run("tap", "PLAY", "wait", 300)
    t0 = time.time()
    p_prev = p_last = p0
    worst = None
    max_load = max_voices = 0
    # counted from the snap before PLAY: the overload guard may trip in a song's first bar, before the loop's first snap
    counts = ("guard", "lite", "drops", "steals")
    c_0 = {k: (p0 or {}).get(k, 0) for k in counts}
    c_last = dict(c_0)
    min_cap = 99
    trace = []                                  # (when it gave way: s since PLAY, load %, voices, voices allowed)
    if has_prof:
        try:
            glo("Debug")
        except SystemExit:
            pass
    limit = expected_secs * 1.5 + 15
    stopped_n = 0
    while time.time() - t0 < limit:
        time.sleep(0.8)
        s = where()
        playing = is_playing(s)
        if has_prof:
            try:
                pn = _pr.snap(_dev, reset_worst=True)
                if p_prev:
                    dd = _pr.diff(p_prev, pn)
                    if dd:
                        c_last = {k: dd.get(k, 0) for k in counts}
                        if playing:
                            min_cap = min(min_cap, dd.get("cap", 99))
                            trace.append([round(time.time() - t0 + 0.3, 1), dd["load"], dd["voices"], dd.get("cap")])
                        max_load = max(max_load, dd["load"])
                        max_voices = max(max_voices, dd["voices"])
                        if playing and (worst is None or dd["worst"]["all"] > worst["all"]):
                            worst = dict(dd["worst"])
                if playing:
                    p_last = pn
                p_prev = pn
            except TimeoutError:
                pass
        if not playing and re.search(r"\bstopped, tempo", s):
            stopped_n += 1
            if stopped_n >= 2:
                break
        else:
            stopped_n = 0
    elapsed = round(time.time() - t0, 1)
    audio = record_stop_and_analyze(rec) if rec else None
    res = {"song": name, "slot": slot, "elapsed": elapsed, "ended": stopped_n >= 2, "audio": audio}
    if has_prof and p0 and p_last:
        whole = _pr.diff(p0, p_last)
        if whole:
            res["stages"] = {k: round(v, 2) for k, v in whole["stage"].items()}
            res["worst"] = {k: round(v, 1) for k, v in (worst or whole["worst"]).items()}
            eng = {}
            for h in ("eng0", "eng1"):
                for k, v in whole[h].items():
                    eng[k] = round(eng.get(k, 0.0) + v, 2)
            res["engines"] = eng
            res.update({k: c_last[k] - c_0[k] for k in counts})   # (guard: held notes cut to 8 voices; lite: lighter sound)
            res["min_cap"] = min_cap if min_cap < 99 else None    # (fewer voices allowed than the 16: the guard)
            res["max_load_pct"] = max_load
            if name.startswith("overload"):
                res["trace"] = trace
                res["gave_way"] = gave_way(name, trace)
            res["max_voices"] = max_voices
            st, w = res["stages"], res["worst"]
            print(
                f"    all={st['all']:.1f}% (seq={st['seq']:.1f} s0={st['synth0']:.1f} s1={st['synth1']:.1f} "
                f"drm={st['drum']:.1f} mst={st['master']:.1f} note={st['note']:.1f} prep={st['prep']:.1f}) | "
                f"worst={w['all']:.0f}% | guard=+{res['guard']} (cap {res['min_cap']}) lite=+{res['lite']} drops=+{res['drops']} "
                f"steals=+{res['steals']}",
                flush=True,
            )
            if "trace" in res:
                print(f"    gives way: {gave_way_text(name, trace)}", flush=True)
    if audio:
        print(
            f"    audio: {audio['seconds']}s rms={audio['rms_db']}dB peak={audio['peak_db']}dB | {audio['scan']}",
            flush=True,
        )
    if not res["ended"]:
        stop()
    return res


def note_on_sweep(engines: list[str]) -> dict:
    print("  [sweep] rapid polyphonic note-on + chord hold across engines...", flush=True)
    new_project()
    run("master", 0, "wait", 150)
    select_track(3)
    out = {}
    for eng in engines:
        # Force reload so preset 1 is always tested deterministically (even if T3 already holds that engine)
        select_engine(eng, force_reload=True)
        if eng != "kit":
            set_poly()
        time.sleep(0.2)
        p0 = _pr.snap(_dev, reset_worst=True)
        for _ in range(5):
            for k in CHORD6:
                chord([k], 1)
                time.sleep(0.025)
            time.sleep(0.32)
            chord(CHORD6, 0)
            time.sleep(0.08)
        p1 = _pr.snap(_dev, reset_worst=True)
        dd = _pr.diff(p0, p1)
        st, w = dd["stage"], dd["worst"]
        out[eng] = {
            "all": round(st["all"], 2),
            "synth0": round(st["synth0"], 2),
            "synth1": round(st["synth1"], 2),
            "note": round(st["note"], 2),
            "worst_all": round(w["all"], 1),
            "worst_note": round(w["note"], 1),
            "guard": dd["guard"],
            "drops": dd["drops"],
        }
        print(
            f"    {eng:10s}: all={st['all']:5.1f}% (s0={st['synth0']:4.1f} s1={st['synth1']:4.1f} "
            f"note={st['note']:4.2f}%) worst={w['all']:4.0f}% (note={w['note']:4.1f}%)",
            flush=True,
        )
    chord(CHORD6, 0)
    return out


def mirror_grab(png_path: Path) -> str | None:
    disconnect()
    time.sleep(0.25)
    r = subprocess.run([PY, str(BASE_TOOLS / "fm1_mirror.py"), str(png_path)], capture_output=True, text=True)
    connect()
    if r.returncode != 0:
        return None
    try:
        from PIL import Image
        im = Image.open(png_path).convert("RGB")
        return hashlib.sha256(im.tobytes()).hexdigest()[:16]
    except ImportError:
        return hashlib.sha256(png_path.read_bytes()).hexdigest()[:16]


def read_stacks() -> dict:
    v = [x - (1 << 32) if x >= (1 << 31) else x for x in _pr.ask(_dev, 5)]
    return {
        "left": {"main": v[0], "irq": v[1], "cpu1": v[2]},
        "least_ever": {"main": v[3], "irq": v[4], "cpu1": v[5]},
    }


def ui_and_mirror_checks(out_dir: Path, do_mirror: bool = True, preset_steps: int = 2) -> dict:
    print("  [ui] exercising pages, SEL submenus, 8 Help cards, 14 engines/presets, 5 kits, Large Type & Themes...", flush=True)
    new_project()
    run("master", 0, "wait", 150)
    shots, screens = {}, {}

    screens["arrange"] = arrange()
    if do_mirror:
        h = mirror_grab(out_dir / "lcd_arrange.png")
        if h:
            shots["arrange"] = h

    select_track(3)
    select_engine("knit", force_reload=True)
    screens["engine_knit"] = on_edit()

    run("tap", "SEL", "wait", 350)
    screens["list_engine"] = where()
    if do_mirror:
        h = mirror_grab(out_dir / "lcd_list_engine.png")
        if h:
            shots["list_engine"] = h
    close_lists()

    # 8 Help cards (tests card_unpack / BPE decompression on real silicon)
    help_texts = {}
    for btn in ("EDIT", "ENV", "LFO", "FX", "SEQ", "ARP", "GLO", "SAVE"):
        if btn in ("GLO", "SAVE"):
            run("tap", "EDIT", "wait", 200)
        else:
            run("tap", btn, "wait", 220)
        run("press", btn, "wait", 1050)
        help_texts[btn] = where()
        if do_mirror and "help_card" not in shots:
            h = mirror_grab(out_dir / "lcd_help_card.png")
            if h:
                shots["help_card"] = h
        run("release", btn, "wait", 250)
    screens["help"] = help_texts

    # Walk EDIT subpages, ENV, LFO, FX, SEQ, ARP, and all 8 release GLO pages
    on_edit()
    for p in range(4):
        screens[f"edit_p{p + 1}"] = where()
        run("turn", "SELECT", 1, "wait", 200)
    for btn in ("ENV", "LFO", "FX", "SEQ", "ARP"):
        screens[f"mode_{btn.lower()}"] = tap_page1(btn)
        if do_mirror and btn == "ENV" and "env_curve" not in shots:
            h = mirror_grab(out_dir / "lcd_env_curve.png")
            if h:
                shots["env_curve"] = h
        run("turn", "SELECT", 1, "wait", 200)
        screens[f"mode_{btn.lower()}_p2"] = where()
        if do_mirror and btn == "ENV" and "filter_curve" not in shots:
            h = mirror_grab(out_dir / "lcd_filter_curve.png")
            if h:
                shots["filter_curve"] = h
    for gp in ("Mix", "Send FX 1", "Send FX 2", "Master EQ", "Master FX", "Master Filter", "Master Out", "Shared LFO"):
        screens[f"glo_{gp}"] = glo(gp)

    # All 14 engines + preset stepping (tests PRESET_TPL unpacking)
    select_track(3)
    preset_ok = {}
    for eng in EG_STD:
        select_engine(eng)
        if eng not in ("kit", "midi"):
            steps = []
            for _ in range(preset_steps):
                run("turn", "PRESET", 1, "wait", 240)
                steps.append(where()[:90])
            chord([WHITE_K[3], WHITE_K[5]], 1)
            time.sleep(0.10)
            chord([WHITE_K[3], WHITE_K[5]], 0)
            preset_ok[eng] = steps
        else:
            preset_ok[eng] = [where()[:90]]
    screens["presets"] = preset_ok

    # 5 factory kits on T1 (tests GKIT unpacking)
    select_track(1)
    on_edit()
    def goto_kit_row():
        run("tap", "SEL", "wait", 350)
        s = where()
        for _ in range(10):
            if re.search(r", 1 of \d+", s):
                break
            run("turn", "SELECT", -5, "wait", 160)
            s = where()
        for _ in range(18):
            if re.search(r"list\.\s+KIT\s+", s):
                return s
            run("turn", "SELECT", 1, "wait", 160)
            s = where()
        return None

    kit_loaded = []
    if goto_kit_row():
        for i in range(5):
            run("turn", "ALGO", 1, "wait", 220)
            ks = where()
            run("tap", "SEL", "wait", 380)
            for pad in (0, 2, 4, 6):
                chord([pad], 1)
                time.sleep(0.05)
                chord([pad], 0)
                time.sleep(0.04)
            kit_loaded.append(f"{ks[:60]} -> {where()[:60]}")
            if i < 4 and not goto_kit_row():
                break
    close_lists()
    screens["kits"] = kit_loaded

    # Large Type + Theme toggle & restore (GLO > SEL > SETTINGS > Screen)
    toggled = []
    for item in ("LARGE TYPE", "THEME"):
        def goto_screen_item():
            s = open_glo_submenu("SETTINGS")
            for _ in range(12):
                if re.search(r"\bScreen\b", s, re.I):
                    break
                run("turn", "SELECT", 1, "wait", 160)
                s = where()
            if not re.search(r"\bScreen\b", s, re.I):
                return None
            run("tap", "SEL", "wait", 350)
            s = where()
            for _ in range(10):
                if re.search(rf"\b{re.escape(item)}\b", s, re.I):
                    return s
                run("turn", "SELECT", 1, "wait", 160)
                s = where()
            return None

        before = goto_screen_item()
        if before:
            run("turn", "ALGO", 1, "wait", 280)
            after = where()
            close_lists()
            run("tap", "EDIT", "wait", 260)
            if do_mirror and item == "LARGE TYPE" and "large_type" not in shots:
                h = mirror_grab(out_dir / "lcd_large_type.png")
                if h:
                    shots["large_type"] = h
            toggled.append((item, before[:65], after[:65]))
            if goto_screen_item():
                run("turn", "ALGO", -1, "wait", 280)
            close_lists()
    screens["setup_toggles"] = toggled
    return {"mirror_sha256": shots, "screens": screens}


def audio_env_compare(base_wav: Path, cand_wav: Path) -> dict | None:
    """Compare two stereo USB-audio WAV captures via RMS delta and lag-tolerant envelope correlation."""
    base_wav = Path(base_wav)
    cand_wav = Path(cand_wav)
    if not base_wav.exists() or not cand_wav.exists():
        return None
    gs = _gs
    if gs is None:
        if str(DEMOS) not in sys.path:
            sys.path.insert(0, str(DEMOS))
        try:
            import glitch_scan as gs  # noqa: E402
        except ImportError:
            return None
    import numpy as np

    xb, fsb = gs.read(str(base_wav))
    xc, fsc = gs.read(str(cand_wav))
    if fsb != fsc or len(xb) == 0 or len(xc) == 0:
        return None
    fs = int(fsb)
    sb = xb[:, :2].astype(np.float64) / 32768.0
    sc = xc[:, :2].astype(np.float64) / 32768.0
    rms_b = float(np.sqrt(np.mean(sb ** 2)))
    rms_c = float(np.sqrt(np.mean(sc ** 2)))
    rms_diff_db = float(abs(20.0 * np.log10(max(rms_c, 1e-12) / max(rms_b, 1e-12))))

    frame = max(1, fs // 100)
    nb = len(sb) // frame
    nc = len(sc) // frame
    if nb < 4 or nc < 4:
        return {
            "rms_b_db": round(float(20.0 * np.log10(max(rms_b, 1e-12))), 2),
            "rms_c_db": round(float(20.0 * np.log10(max(rms_c, 1e-12))), 2),
            "rms_diff_db": round(rms_diff_db, 2),
            "env_corr": 0.0 if (rms_b < 1e-12 or rms_c < 1e-12) else 1.0,
            "lag_ms": 0,
        }
    eb = np.sqrt(np.mean(sb[:nb * frame].reshape(nb, frame, -1) ** 2, axis=(1, 2)))
    ec = np.sqrt(np.mean(sc[:nc * frame].reshape(nc, frame, -1) ** 2, axis=(1, 2)))

    min_ov = max(4, min(nb, nc) // 2)
    max_lag = min(int(round(2.0 * fs / frame)), max(0, min(nb, nc) - min_ov))
    best_corr = -1.0
    best_lag_ms = 0
    for lag in range(-max_lag, max_lag + 1):
        if lag >= 0:
            n_ov = min(nb, nc - lag)
            if n_ov < min_ov:
                continue
            a = eb[:n_ov]
            b = ec[lag:lag + n_ov]
        else:
            s = -lag
            n_ov = min(nb - s, nc)
            if n_ov < min_ov:
                continue
            a = eb[s:s + n_ov]
            b = ec[:n_ov]
        if max(float(np.std(a)), float(np.std(b))) < 1e-6:
            na = float(np.linalg.norm(a))
            nb_ = float(np.linalg.norm(b))
            corr = 0.0 if (na < 1e-12 or nb_ < 1e-12) else float(np.dot(a, b) / (na * nb_))
        else:
            ac = a - np.mean(a)
            bc = b - np.mean(b)
            na = float(np.linalg.norm(ac))
            nb_ = float(np.linalg.norm(bc))
            corr = 0.0 if (na < 1e-12 or nb_ < 1e-12) else float(np.dot(ac, bc) / (na * nb_))
        if corr > best_corr:
            best_corr = corr
            best_lag_ms = int(lag * 10)

    return {
        "rms_b_db": round(float(20.0 * np.log10(max(rms_b, 1e-12))), 2),
        "rms_c_db": round(float(20.0 * np.log10(max(rms_c, 1e-12))), 2),
        "rms_diff_db": round(rms_diff_db, 2),
        "env_corr": round(max(0.0, best_corr) if best_corr > 0 else float(best_corr), 4),
        "lag_ms": best_lag_ms,
    }


# --------------------------------------------------------------- Commands ---

def _verify_backup_file(path: Path) -> str:
    if not path.exists():
        raise SystemExit(f"verify_hw: backup file not found: {path}")
    size = path.stat().st_size
    if size <= 1024:
        raise SystemExit(f"verify_hw: backup file too small ({size} B <= 1024 B): {path}")
    r = subprocess.run([PY, str(BASE_TOOLS / "fm1_backup.py"), "info", str(path)], capture_output=True, text=True)
    if r.returncode != 0:
        raise SystemExit(
            f"verify_hw: fm1_backup.py info failed for {path} (rc={r.returncode}):\n"
            f"{r.stdout.strip()}\n{r.stderr.strip()}"
        )
    return r.stdout.strip()


def cmd_backup_user(args) -> int:
    path = Path(args.file)
    if path.exists() and not args.force:
        print(
            f"verify_hw: refusing to overwrite existing user backup: {path}\n"
            "  (Pass --force only if you are sure this is NOT an earlier real user backup.)",
            file=sys.stderr,
        )
        return 1
    path.parent.mkdir(parents=True, exist_ok=True)
    connect()
    try:
        stop()
        ident = device_info()
        backup_device(path)
    finally:
        disconnect()
    info = _verify_backup_file(path)
    meta = {
        "created_at": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
        "identity": ident,
        "bytes": path.stat().st_size,
        "info": info,
    }
    meta_path = Path(str(path) + ".meta.json")
    meta_path.write_text(json.dumps(meta, indent=2) + "\n")
    print(f"==> Verified user backup: {path} ({meta['bytes']} B) | meta: {meta_path}", flush=True)
    return 0


def cmd_restore_user(args) -> int:
    path = Path(args.file)
    _verify_backup_file(path)
    restorer = None if args.no_auto_restorer else ensure_restorer(args.restorer)
    connect()
    try:
        stop()
        restore_backup(path, restorer=restorer, reflash_pkg=args.reflash)
        if not args.no_clear_crashes:
            clear_crashes()
        unmute()                                # (the campaign's end)
    finally:
        disconnect()
    print(f"==> Restored user memory from {path}", flush=True)
    return 0


def cmd_silence(args) -> int:
    connect()                                   # (MASTER to 0 first of all)
    try:
        if args.cmd == "unmute":
            unmute()
        else:
            stop()
            release_all()
            print("==> stopped, MASTER at 0 (unmute or a restart gives the knob back)", flush=True)
    finally:
        disconnect()
    return 0


def collect_profile(out_json: Path, label: str, pkg: str | None, out_dir: Path,
                    packs_dir: Path, only_str: str | None, record: bool,
                    do_mirror: bool, do_backup: bool, leave_stress: bool,
                    resume: bool, no_restore: bool = False,
                    restorer_arg: str | None = None, no_auto_restorer: bool = False,
                    do_clear_crashes: bool = False, tier: str = "standard") -> dict:
    tier_cfg = TIERS[tier]
    only = set(only_str.split(",")) if only_str else set(tier_cfg["only"])
    packs = _ensure_packs(packs_dir, only)
    out_dir.mkdir(parents=True, exist_ok=True)
    if record and not _sox_available():
        print("  note: sox or numpy not found; skipping USB audio recording (pass --no-record to silence)", flush=True)
        record = False

    preset_steps = tier_cfg["preset_steps"]

    restorer = None
    if no_restore and len(only & {"stress", "songs", "extra"}) + len(cover_packs(only)) > 1:
        sys.exit("--no-restore plays the songs that are on the FM-1 now, and only one pack's can be: with more than one pack "
                 "every song but the last pack's would be another one under its name")
    needs_restore = (not no_restore) or leave_stress or do_backup
    if needs_restore and not no_auto_restorer:
        restorer = ensure_restorer(restorer_arg)

    ident = flash_pkg(pkg) if pkg else device_info()
    release_all()
    stop()
    if do_clear_crashes:
        clear_crashes()
    base_crashes = assert_no_crash("initial")

    user_bak = out_dir / "user_before.loom8"
    if do_backup and not user_bak.exists():
        backup_device(user_bak)

    if resume and out_json.exists():
        results = json.loads(out_json.read_text())
        results.setdefault("songs", {})
        results.setdefault("sweep", {})
        results.setdefault("ui", {})
        results.setdefault("stacks", {})
        if ident:
            results["identity"] = ident
        results["tier"] = tier
    else:
        results = {
            "label": label, "pkg": str(pkg or ""), "identity": ident,
            "tier": tier,
            "songs": {}, "sweep": {}, "ui": {}, "stacks": {},
        }

    def save_now():
        out_json.parent.mkdir(parents=True, exist_ok=True)
        out_json.write_text(json.dumps(results, indent=2) + "\n")

    try:
        if "stress" in only and any(n not in results["songs"] for _, n, _ in STRESS_SLOTS):
            if not no_restore:
                restore_backup(packs / "pack_stress.loom8", restorer=restorer, reflash_pkg=pkg)
            if record:
                set_usb_full()
            for slot, name, secs in STRESS_SLOTS:
                if name in results["songs"]:
                    continue
                results["songs"][name] = play_slot(slot, name, secs, out_dir, has_prof=True, record=record)
                assert_no_crash(f"song:{name}", base_crashes)
                save_now()

        if "songs" in only and any(n not in results["songs"] for _, n, _ in SONG_SLOTS):
            if not no_restore:
                restore_backup(packs / "pack_songs.loom8", restorer=restorer, reflash_pkg=pkg)
            if record:
                set_usb_full()
            for slot, name, secs in SONG_SLOTS:
                if name in results["songs"]:
                    continue
                results["songs"][name] = play_slot(slot, name, secs, out_dir, has_prof=True, record=record)
                assert_no_crash(f"song:{name}", base_crashes)
                save_now()

        if "extra" in only and any(n not in results["songs"] for _, n, _ in EXTRA_SLOTS):
            if not no_restore:
                restore_backup(packs / "pack_extra.loom8", restorer=restorer, reflash_pkg=pkg)
            if record:
                set_usb_full()
            for slot, name, secs in EXTRA_SLOTS:
                if name in results["songs"]:
                    continue
                results["songs"][name] = play_slot(slot, name, secs, out_dir, has_prof=True, record=record)
                assert_no_crash(f"song:{name}", base_crashes)
                save_now()

        for p in cover_packs(only):
            if all(n in results["songs"] for n in COVER_PACKS[p]):
                continue
            if not no_restore:
                restore_backup(packs / f"pack_{p}.loom8", restorer=restorer, reflash_pkg=pkg)
            if record:
                set_usb_full()
            for slot, name in enumerate(COVER_PACKS[p], 1):
                if name in results["songs"]:
                    continue
                results["songs"][name] = play_slot(slot, name, COVER_SECS.get(name, 15), out_dir, has_prof=True, record=record)
                assert_no_crash(f"song:{name}", base_crashes)
                save_now()

        if "sweep" in only and not results["sweep"]:
            results["sweep"] = note_on_sweep(SWEEP_ENGINES)
            assert_no_crash("note_on_sweep", base_crashes)
            save_now()

        if "ui" in only and not results["ui"]:
            results["ui"] = ui_and_mirror_checks(out_dir, do_mirror=do_mirror, preset_steps=preset_steps)
            assert_no_crash("ui_and_mirror", base_crashes)
            save_now()

        if "stacks" in only:
            results["stacks"] = read_stacks()
            print("  [stacks]", json.dumps(results["stacks"]), flush=True)

        if leave_stress:
            restore_backup(packs / "pack_stress.loom8", restorer=restorer, reflash_pkg=pkg)
            if record:
                set_usb_full()
        elif do_backup and user_bak.exists():
            restore_backup(user_bak, restorer=restorer, reflash_pkg=pkg)

        release_all()
        results["crashes_total"] = assert_no_crash("final", base_crashes)
        save_now()
        print(f"==> Saved hardware snapshot: {out_json}", flush=True)
        return results
    except Exception:
        if do_backup and user_bak.exists() and not leave_stress:
            try:
                restore_backup(user_bak, restorer=restorer, reflash_pkg=pkg)
            except Exception:
                pass
        release_all()
        raise
    finally:
        disconnect()


def compare_snapshots(base_path: Path, cand_path: Path,
                      max_cpu_reg: float = 1.0, max_sweep_reg: float = 2.5,
                      max_worst_reg: float = 3.0, max_stack_drop: int = 512,
                      allow_ui_diff: bool = False,
                      max_rms_diff: float = 3.0, min_env_corr: float = 0.80) -> int:
    b = json.loads(base_path.read_text())
    o = json.loads(cand_path.read_text())
    fails = []

    print("\n================ REAL FM-1 SILICON A/B COMPARISON ================")
    print(f"Baseline : {b.get('label', base_path.name)} ({b.get('identity', '')})")
    print(f"Candidate: {o.get('label', cand_path.name)} ({o.get('identity', '')})\n")

    song_deltas, song_worst_deltas = [], []
    both = [n for n in b.get("songs", {}) if n in o.get("songs", {})]
    common_songs = [n for n in both if not n.startswith("overload")]   # (those: how far each gets, below; no load to compare)
    if common_songs:
        print("--- 1. Dense Songs (24 MHz Cycle Profiler + USB Audio Glitch Scan) ---")
        print(f"{'Song':<12} {'Base all%':>9} {'Cand all%':>9} {'Delta':>7} | {'Base Wst':>8} {'Cand Wst':>8} | "
              f"{'Base Note':>9} {'Cand Note':>9} | {'Glitches (B/C)':>14} | {'RMS dB (B/C)':>14}")
        for name in common_songs:
            bs, os_ = b["songs"][name], o["songs"][name]
            ba, oa = bs["stages"]["all"], os_["stages"]["all"]
            bw, ow = bs["worst"]["all"], os_["worst"]["all"]
            bn, on = bs["stages"]["note"], os_["stages"]["note"]
            delta = oa - ba
            wdelta = ow - bw
            song_deltas.append(delta)
            song_worst_deltas.append(wdelta)
            ba_aud, oa_aud = bs.get("audio"), os_.get("audio")
            bg = f"{ba_aud['repeat']}/{ba_aud['zeros']}/{ba_aud['hold']}" if ba_aud else "-"
            og = f"{oa_aud['repeat']}/{oa_aud['zeros']}/{oa_aud['hold']}" if oa_aud else "-"
            rms_s = f"{ba_aud['rms_db']:6.2f}/{oa_aud['rms_db']:6.2f}" if (ba_aud and oa_aud) else "-"
            flag = "  FAIL" if (delta > max_cpu_reg or wdelta > max_worst_reg) else ""
            print(f"{name:<12} {ba:8.2f}% {oa:8.2f}% {delta:+6.2f}% | {bw:7.1f}% {ow:7.1f}% | "
                  f"{bn:8.2f}% {on:8.2f}% | {bg:>6} / {og:<5} | {rms_s:>14}{flag}")
            if delta > max_cpu_reg:
                fails.append(f"song {name}: CPU load regressed {delta:+.2f}% (limit +{max_cpu_reg:.2f}%)")
            if wdelta > max_worst_reg:
                fails.append(f"song {name}: worst block regressed {wdelta:+.1f}% (limit +{max_worst_reg:.1f}%)")
            if oa_aud and any(oa_aud[k] > 0 for k in ("repeat", "zeros", "hold")):
                fails.append(f"song {name}: USB audio glitch detected ({og})")
            if os_.get("drops", 0) > bs.get("drops", 0):
                fails.append(f"song {name}: audio dropouts increased ({bs.get('drops')} -> {os_.get('drops')})")

        wav_rows = []
        for name in common_songs:
            ba_aud, oa_aud = b["songs"][name].get("audio"), o["songs"][name].get("audio")
            if ba_aud and oa_aud and ba_aud.get("wav") and oa_aud.get("wav"):
                cmp_res = audio_env_compare(Path(ba_aud["wav"]), Path(oa_aud["wav"]))
                if cmp_res is not None:
                    wav_rows.append((name, cmp_res))
        if wav_rows:
            print("\n--- 1b. Silicon Audio A/B Parity (USB WAV RMS & Envelope Correlation) ---")
            print(f"{'Song':<12} {'Base dB':>8} {'Cand dB':>8} {'|Diff| dB':>9} | {'Env Corr':>8} {'Lag ms':>7}")
            for name, cr in wav_rows:
                bad = (cr["rms_diff_db"] > max_rms_diff) or (cr["env_corr"] < min_env_corr)
                flag = "  FAIL" if bad else ""
                print(
                    f"{name:<12} {cr['rms_b_db']:7.2f}  {cr['rms_c_db']:7.2f}  "
                    f"{cr['rms_diff_db']:8.2f}  | {cr['env_corr']:8.4f} {cr['lag_ms']:+6d}ms{flag}"
                )
                if cr["rms_diff_db"] > max_rms_diff:
                    fails.append(
                        f"song {name}: audio RMS diff {cr['rms_diff_db']:.2f} dB exceeds limit {max_rms_diff:.2f} dB"
                    )
                if cr["env_corr"] < min_env_corr:
                    fails.append(
                        f"song {name}: audio envelope corr {cr['env_corr']:.4f} below limit {min_env_corr:.4f}"
                    )

        print("\n--- 2. Stage Breakdown on Worst Stress ---")
        for name in ("stress", "stress_new", "panel_wave", "panel_plate"):
            if name not in common_songs:
                continue
            bs, os_ = b["songs"][name]["stages"], o["songs"][name]["stages"]
            parts = [f"{k}:{bs[k]:.1f}->{os_[k]:.1f}({os_[k] - bs[k]:+.1f})"
                     for k in ("all", "seq", "synth0", "synth1", "drum", "fx1", "fx2", "master", "note", "wait", "prep", "out")
                     if k in bs and k in os_]
            print(f"  {name}: " + "  ".join(parts))
            be, oe = b["songs"][name].get("engines", {}), o["songs"][name].get("engines", {})
            if "chunk" in be and "chunk" in oe:
                print(f"    chunk: {be['chunk']:.2f}% -> {oe['chunk']:.2f}% ({oe['chunk'] - be['chunk']:+.2f}%)")

    over = [n for n in both if n.startswith("overload")]
    if over:
        print("\n--- 2b. Past the Limit: does it give way, and where? ---")
        for name in over:
            for who, r in (("base", b["songs"][name]), ("cand", o["songs"][name])):
                print(f"  {name:<15} {who}: guard=+{r.get('guard')} (cap {r.get('min_cap')}) steals=+{r.get('steals')} "
                      f"drops=+{r.get('drops')} | {gave_way_text(name, r.get('trace', []))}")

    sweep_deltas = []
    common_eng = [e for e in b.get("sweep", {}) if e in o.get("sweep", {})]
    if common_eng:
        print("\n--- 3. Rapid Polyphonic Note-On + Chord Sweep ---")
        print(f"{'Engine':<10} {'Base all%':>9} {'Cand all%':>9} {'Delta':>7} | "
              f"{'Base note%':>10} {'Cand note%':>10} | {'Base Wst':>8} {'Cand Wst':>8}")
        for eng in common_eng:
            be, oe = b["sweep"][eng], o["sweep"][eng]
            delta = oe["all"] - be["all"]
            sweep_deltas.append(delta)
            flag = "  FAIL" if delta > max_sweep_reg else ""
            print(f"{eng:<10} {be['all']:8.2f}% {oe['all']:8.2f}% {delta:+6.2f}% | "
                  f"{be['note']:9.2f}% {oe['note']:9.2f}% | {be['worst_all']:7.1f}% {oe['worst_all']:7.1f}%{flag}")
            if delta > max_sweep_reg:
                fails.append(f"sweep {eng}: CPU load regressed {delta:+.2f}% (limit +{max_sweep_reg:.2f}%)")

    bm = b.get("ui", {}).get("mirror_sha256", {})
    om = o.get("ui", {}).get("mirror_sha256", {})
    common_m = [k for k in bm if k in om]
    if common_m:
        print("\n--- 4. Live Hardware LCD Mirror Pixel Parity (240x240 RGB SHA-256) ---")
        for k in common_m:
            match = bm[k] == om[k]
            st = "MATCH" if match else "DIFF"
            print(f"  {k:<15}: base={bm[k]} cand={om[k]} -> {st}")
            if not match and not allow_ui_diff:
                fails.append(f"mirror {k}: live LCD SHA-256 mismatch ({bm[k]} -> {om[k]})")

    bst = b.get("stacks", {}).get("left", {})
    ost = o.get("stacks", {}).get("left", {})
    if bst and ost:
        print("\n--- 5. Hardware Stack Watermarks (bytes never used; higher = more headroom) ---")
        for k in ("main", "irq", "cpu1"):
            if k in bst and k in ost:
                diff = ost[k] - bst[k]
                flag = "  FAIL" if diff < -max_stack_drop else ""
                print(f"  {k:<6}: base={bst[k]:5d} B -> cand={ost[k]:5d} B ({diff:+d} B){flag}")
                if diff < -max_stack_drop:
                    fails.append(f"stack {k}: headroom dropped by {-diff} B (limit {max_stack_drop} B)")

    if song_deltas or sweep_deltas:
        print("\n--- Summary Deltas (Cand - Base) ---")
        if song_deltas:
            print(f"  Songs mean all%: {sum(song_deltas)/len(song_deltas):+.2f}%  "
                  f"max worst-block: {max(song_worst_deltas):+.1f}%")
        if sweep_deltas:
            print(f"  Sweep mean all%: {sum(sweep_deltas)/len(sweep_deltas):+.2f}%  "
                  f"max engine: {max(sweep_deltas):+.2f}%")

    bc, oc = b.get("crashes_total", 0), o.get("crashes_total", 0)
    print(f"\nCrashes: base={bc}, cand={oc}")
    if oc > bc:
        fails.append(f"crashes increased ({bc} -> {oc})")

    if fails:
        print("\nRESULT: FAILED")
        for f in fails:
            print("  -", f)
        return 1
    print("\nRESULT: ALL REAL-HARDWARE CHECKS PASSED")
    return 0


def cmd_release_qa(args) -> int:
    out_dir = Path(args.out)
    out_dir.mkdir(parents=True, exist_ok=True)
    record = not args.no_record
    if record and not _sox_available():
        print("  note: sox or numpy not found; skipping USB audio recording", flush=True)
        record = False
    tier = args.tier
    preset_steps = TIERS[tier]["preset_steps"]
    run_ui = tier != "quick"

    ident = flash_pkg(args.pkg) if args.pkg else device_info()
    release_all()
    stop()
    base_crashes = assert_no_crash("release_initial")
    if record:
        set_usb_full()

    results = {"pkg": str(args.pkg or ""), "identity": ident, "tier": tier, "songs": {}, "ui": {}, "log_tail": []}
    fails = []
    try:
        if not args.no_songs:
            for slot, name, secs in STRESS_SLOTS:
                sres = play_slot(slot, name, secs, out_dir, has_prof=False, record=record)
                results["songs"][name] = sres
                assert_no_crash(f"release_song:{name}", base_crashes)
                aud = sres.get("audio")
                if aud and any(aud[k] > 0 for k in ("repeat", "zeros", "hold")):
                    fails.append(f"release song {name}: USB audio glitch ({aud['scan']})")

        if run_ui:
            results["ui"] = ui_and_mirror_checks(out_dir, do_mirror=False, preset_steps=preset_steps)
            assert_no_crash("release_ui", base_crashes)

            ui_s = results["ui"]["screens"]
            for btn in ("EDIT", "ENV", "LFO", "FX", "SEQ", "ARP", "GLO", "SAVE"):
                if f"{btn} button." not in ui_s["help"].get(btn, ""):
                    fails.append(f"help card {btn} did not read back cleanly: {ui_s['help'].get(btn, '')!r}")
            if len(ui_s.get("presets", {})) != len(EG_STD):
                fails.append(f"expected {len(EG_STD)} engines tested, got {len(ui_s.get('presets', {}))}")
            if len(ui_s.get("kits", [])) < 4:
                fails.append(f"expected >=4 factory kits loaded, got {len(ui_s.get('kits', []))}")
            if len(ui_s.get("setup_toggles", [])) != 2:
                fails.append(f"expected LARGE TYPE + THEME toggles, got {ui_s.get('setup_toggles')}")
        else:
            print("  [ui] skipped (--tier quick)", flush=True)

        log = crash_log()
        results["log_tail"] = log
        results["ble_started"] = any("BT: starting (own stack)" in ln for ln in log)
        results["ble_advertising"] = any("advertise:" in ln for ln in log)
        results["ble_cal_lines"] = [ln for ln in log if ln.startswith(("cal ", "cal us ", "rf "))]
        results["sound_ready"] = any("sound back: ready" in ln for ln in log)
        results["crashes_total"] = assert_no_crash("release_final", base_crashes)
        if not results["ble_advertising"]:
            fails.append("BLE radio did not reach 'advertise:' state (check ble_rf_prog / rfs_rf_up init)")
        if not results["sound_ready"]:
            fails.append("audio subsystem did not log 'sound back: ready'")
        if any(re.search(r"\b(bad_op|timeout|failed)\b", ln, re.I) for ln in results["ble_cal_lines"]):
            fails.append(f"BLE radio calibration error in log: {results['ble_cal_lines']}")
    finally:
        release_all()
        disconnect()

    out_path = out_dir / "release_qa.json"
    out_path.write_text(json.dumps(results, indent=2) + "\n")
    print(f"==> Saved {out_path} (BLE_start={results['ble_started']} BLE_adv={results['ble_advertising']} "
          f"cal={len(results['ble_cal_lines'])} sound_ready={results['sound_ready']} "
          f"crashes={results['crashes_total']})", flush=True)
    if fails:
        print("RELEASE QA FAILED:")
        for f in fails:
            print("  -", f)
        return 1
    print("RESULT: RELEASE QA PASSED")
    return 0


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = ap.add_subparsers(dest="cmd", required=True)

    p_pack = sub.add_parser("pack", help="Generate factory-only dense project backups via loom_host")
    p_pack.add_argument("--repo", default=os.environ.get("SPOOL_REPO"), help="target fm1-loom checkout/worktree")
    p_pack.add_argument("--out", type=Path, default=None)
    p_pack.add_argument("--host", type=Path, default=None)
    p_pack.add_argument("--no-verify", action="store_true")
    p_pack.add_argument("--only", help="Comma subset: stress,songs,extra,cover, panel (or one of their packs: cover_eng1 ..),overload")

    p_bu = sub.add_parser("backup-user", help="Snapshot user projects/presets once per QA session")
    p_bu.add_argument("file", nargs="?", type=Path, default=DEFAULT_USER_BACKUP,
                      help=f"Output backup path (default: {DEFAULT_USER_BACKUP})")
    p_bu.add_argument("--repo", default=os.environ.get("SPOOL_REPO"), help="target fm1-loom checkout/worktree")
    p_bu.add_argument("--force", action="store_true", help="Allow overwriting an existing backup file")

    p_ru = sub.add_parser("restore-user", help="Restore user projects/presets once at end of QA session")
    p_ru.add_argument("file", nargs="?", type=Path, default=DEFAULT_USER_BACKUP,
                      help=f"Backup path to restore (default: {DEFAULT_USER_BACKUP})")
    p_ru.add_argument("--repo", default=os.environ.get("SPOOL_REPO"), help="target fm1-loom checkout/worktree")
    p_ru.add_argument("--restorer", default=None, help="Path to FM1B_AUTO_RESTORE .fwsc")
    p_ru.add_argument("--no-auto-restorer", action="store_true", help="Use manual SEL confirmation instead of auto-restorer")
    p_ru.add_argument("--reflash", default=None, help="Optional .fwsc package to flash after restoring user memory")
    p_ru.add_argument("--no-clear-crashes", action="store_true", help="Do not clear saved crash history after restore")

    for name, text in (("silence", "Stop the song and keep MASTER at 0"), ("unmute", "Give MASTER back to its knob, once nothing sounds")):
        p_sil = sub.add_parser(name, help=text)
        p_sil.add_argument("--repo", default=os.environ.get("SPOOL_REPO"), help="target fm1-loom checkout/worktree")

    p_save = sub.add_parser("save", help="Profile a DEV firmware on the real FM-1 and save a JSON snapshot")
    p_save.add_argument("out_json", type=Path)
    p_save.add_argument("--repo", default=os.environ.get("SPOOL_REPO"), help="target fm1-loom checkout/worktree")
    p_save.add_argument("--label", default=None)
    p_save.add_argument("--pkg", default=None, help=".fwsc package to flash first (omit with --no-flash)")
    p_save.add_argument("--no-flash", action="store_true")
    p_save.add_argument("--out", type=Path, default=None, help="Directory for WAV/LCD artifacts")
    p_save.add_argument("--packs", type=Path, default=None)
    p_save.add_argument("--tier", choices=sorted(TIERS), default="standard",
                        help="QA tier when --only is omitted (default: standard)")
    p_save.add_argument("--only", help="Comma subset: stress,songs,extra,cover, panel (or one of their packs: cover_eng1 ..),overload,sweep,ui,stacks")
    p_save.add_argument("--no-record", action="store_true")
    p_save.add_argument("--no-mirror", action="store_true")
    p_save.add_argument("--no-backup", action="store_true")
    p_save.add_argument("--leave-stress", action="store_true")
    p_save.add_argument("--resume", action="store_true")
    p_save.add_argument("--no-restore", action="store_true", help="Skip restoring backups (use existing projects in slots)")
    p_save.add_argument("--restorer", default=None, help="Path to FM1B_AUTO_RESTORE .fwsc (default: auto-build/cache build/hw_qa/spool-restorer.fwsc)")
    p_save.add_argument("--no-auto-restorer", action="store_true", help="Use manual SEL confirmation instead of auto-restorer")
    p_save.add_argument("--clear-crashes", action="store_true", help="Clear saved crash history before starting")

    p_cmp = sub.add_parser("compare", help="Compare two hardware snapshots or profile live against a baseline JSON")
    p_cmp.add_argument("base_json", type=Path)
    p_cmp.add_argument("cand_json", type=Path, nargs="?", default=None)
    p_cmp.add_argument("--repo", default=os.environ.get("SPOOL_REPO"), help="target fm1-loom checkout/worktree")
    p_cmp.add_argument("--label", default="candidate")
    p_cmp.add_argument("--pkg", default=None)
    p_cmp.add_argument("--no-flash", action="store_true")
    p_cmp.add_argument("--out", type=Path, default=None)
    p_cmp.add_argument("--packs", type=Path, default=None)
    p_cmp.add_argument("--tier", choices=sorted(TIERS), default="standard",
                       help="QA tier when --only is omitted (default: standard)")
    p_cmp.add_argument("--only", help="Comma subset: stress,songs,extra,cover, panel (or one of their packs: cover_eng1 ..),overload,sweep,ui,stacks")
    p_cmp.add_argument("--no-record", action="store_true")
    p_cmp.add_argument("--no-mirror", action="store_true")
    p_cmp.add_argument("--no-backup", action="store_true")
    p_cmp.add_argument("--max-cpu-reg", type=float, default=1.0)
    p_cmp.add_argument("--max-sweep-reg", type=float, default=2.5)
    p_cmp.add_argument("--max-worst-reg", type=float, default=3.0)
    p_cmp.add_argument("--max-stack-drop", type=int, default=512)
    p_cmp.add_argument("--max-rms-diff", type=float, default=3.0,
                       help="Max allowed USB WAV RMS delta in dB (default: 3.0)")
    p_cmp.add_argument("--min-env-corr", type=float, default=0.80,
                       help="Min allowed USB WAV envelope correlation (default: 0.80)")
    p_cmp.add_argument("--allow-ui-diff", action="store_true")
    p_cmp.add_argument("--no-restore", action="store_true")
    p_cmp.add_argument("--restorer", default=None, help="Path to FM1B_AUTO_RESTORE .fwsc (default: auto-build/cache build/hw_qa/spool-restorer.fwsc)")
    p_cmp.add_argument("--no-auto-restorer", action="store_true", help="Use manual SEL confirmation instead of auto-restorer")
    p_cmp.add_argument("--clear-crashes", action="store_true", help="Clear saved crash history before starting")

    p_rel = sub.add_parser("release-qa", help="Run full automated QA on an unmodified release .fwsc")
    p_rel.add_argument("--repo", default=os.environ.get("SPOOL_REPO"), help="target fm1-loom checkout/worktree")
    p_rel.add_argument("--pkg", default=None)
    p_rel.add_argument("--no-flash", action="store_true")
    p_rel.add_argument("--out", type=Path, default=None)
    p_rel.add_argument("--tier", choices=sorted(TIERS), default="standard",
                       help="QA tier (quick skips UI, standard uses 2 preset steps, deep uses 4)")
    p_rel.add_argument("--no-songs", action="store_true")
    p_rel.add_argument("--no-record", action="store_true")

    args = ap.parse_args()
    if args.repo:
        set_repo(Path(args.repo))
        if not (ROOT / "app" / "fm1.toml").exists():
            ap.error(f"--repo {ROOT} does not contain app/fm1.toml")
    if args.cmd == "pack":
        build_factory_packs(args.out or DEFAULT_PACKS, host_bin=args.host, verify=not args.no_verify,
                            only=set(args.only.split(",")) if args.only else None)
        return 0
    if args.cmd == "backup-user":
        return cmd_backup_user(args)
    if args.cmd == "restore-user":
        return cmd_restore_user(args)
    if args.cmd in ("silence", "unmute"):
        return cmd_silence(args)
    if args.cmd == "save":
        if not args.pkg and not args.no_flash:
            ap.error("save requires --pkg PKG or --no-flash")
        out_dir = args.out or (args.out_json.parent / (args.out_json.stem + "_artifacts"))
        collect_profile(
            args.out_json, args.label or args.out_json.stem,
            None if args.no_flash else args.pkg, out_dir, args.packs or DEFAULT_PACKS,
            args.only, not args.no_record, not args.no_mirror,
            not args.no_backup, args.leave_stress, args.resume,
            no_restore=args.no_restore,
            restorer_arg=args.restorer,
            no_auto_restorer=args.no_auto_restorer,
            do_clear_crashes=args.clear_crashes,
            tier=args.tier,
        )
        return 0
    if args.cmd == "compare":
        cand_path = Path(args.cand_json) if args.cand_json else None
        if cand_path is None or not cand_path.exists():
            if not args.pkg and not args.no_flash:
                ap.error("compare requires existing CAND.json, or --pkg PKG / --no-flash to collect live")
            cand_json = cand_path or (args.out or (ROOT / "build" / "hw_qa" / "compare")) / "candidate.json"
            out_dir = args.out or (cand_json.parent / (cand_json.stem + "_artifacts"))
            collect_profile(
                cand_json, args.label, None if args.no_flash else args.pkg,
                out_dir, args.packs or DEFAULT_PACKS, args.only, not args.no_record, not args.no_mirror,
                not args.no_backup, False, False,
                no_restore=args.no_restore,
                restorer_arg=args.restorer,
                no_auto_restorer=args.no_auto_restorer,
                do_clear_crashes=args.clear_crashes,
                tier=args.tier,
            )
        else:
            cand_json = cand_path
        return compare_snapshots(
            args.base_json, cand_json,
            max_cpu_reg=args.max_cpu_reg,
            max_sweep_reg=args.max_sweep_reg,
            max_worst_reg=args.max_worst_reg,
            max_stack_drop=args.max_stack_drop,
            allow_ui_diff=args.allow_ui_diff,
            max_rms_diff=args.max_rms_diff,
            min_env_corr=args.min_env_corr,
        )
    if args.cmd == "release-qa":
        if not args.pkg and not args.no_flash:
            ap.error("release-qa requires --pkg RELEASE.fwsc or --no-flash")
        if args.out is None:
            args.out = ROOT / "build" / "hw_qa" / "release_qa"
        return cmd_release_qa(args)
    return 1


if __name__ == "__main__":
    sys.exit(main())
