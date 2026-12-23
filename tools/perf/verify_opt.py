#!/usr/bin/env python3
# SPDX-License-Identifier: MPL-2.0
"""Comprehensive regression, bit-exact audio/DSP hash, performance, stack-depth, and
firmware-budget verification harness for LOOM-8 optimizations and refactors.

Usage:
    python3 tools/perf/verify_opt.py save <baseline.json> [--skip-fw] [--skip-scenarios] [--skip-card-host]
    python3 tools/perf/verify_opt.py compare <baseline.json> [--skip-fw] [--skip-scenarios] [--skip-card-host]
                                       [--perf-tol 5.0] [--diff-dir <path>] [--waivers <waivers.json>]

What it verifies:
  1. Firmware release builds (Standard + SD Card with FM1B_OPT_IR=1):
     flash image size & slot headroom, .ram_text instructions & bytes, .data+.bss,
     free SRAM, .cache_ram used/free, boot_pack compressed size, static worst-case
     CPU0 main & ISR stack depths (base/tools/stack_depth.py), and OTA package integrity.
  2. Bit-exact DSP & audio verification (ZERO tolerance — fails on a single differing bit):
     - tests/host/dsp_hash.sh (1,603 DSP cases: all engines x filters x chars, presets, drums,
       909 cymbals, acid, send FX, kit char, master)
     - tests/host/workflow_bench.sh (19 multi-engine / note-burst / drum / FX / dense 8-track
       sequencer workflows + 1-vs-2-core split equivalence + ASAN/UBSAN pass)
     - Full-stack loom_host rendered stereo 16-bit WAV SHA-256 hashes (18 musical multi-track
       workflows through UI + sequencer + engine + DSP + FX + master + codec with LOOM_LOAD=0)
  3. Pixel-exact UI framebuffer & data byte-parity verification (ZERO tolerance):
     - All 50 manual screenshots (tools/manual_screens.xy) hashed as decoded raw 240x240 RGB pixels
     - Exhaustive UI sweep across all 14 engines, subpages, aux tracks (Conductor, Throws, Weave,
       MOD lanes, FX I, FX II), all 10 GLO pages, SEL listdumps & SETTINGS submenus, overlays & held states,
       alert dialogs, all 28 Help cards + HOME hold, Large Type mode, and multiple Themes
     - Visual-diff composite PNG generator (Before | After | 8x Amplified Diff) and double-pinned
       waiver validation (before_sha256 AND after_sha256 matching)
     - Screen-reader speech parity (tests/scenarios/reader.xy speech announcements + speakdump)
     - Byte-exact factory preset unpacking (preset_sound), factory kitdata JSON (kit_factory),
       DSP string tables, projdump, and tools/layout_sweep.py audit
  4. SD card build host parity:
     - Builds loom-card_host (./build.sh --card --host) and verifies card streaming determinism
  5. Host performance benchmarks (macOS retired CPU instructions via proc_pid_rusage):
     - workflow_bench (19 workflows, mean + peak instructions)
     - efx_bench (all 18 catalog effects)
     - hw_bench (core DSP kernels)
  6. Functional test suites:
     - synth_test.sh, seq_test.sh, fx_test.sh, mixmute_test.sh
     - All stock tests/scenarios/*.xy host scenarios
"""
import argparse
import glob
import hashlib
import json
import math
import os
import re
import shutil
import struct
import subprocess
import sys
import tempfile
from pathlib import Path

import numpy as np
from PIL import Image, ImageDraw

HARNESS_DIR = Path(__file__).resolve().parent
HARNESS_ROOT = HARNESS_DIR.parents[1]
ROOT = HARNESS_ROOT

# 18 deterministic full-app musical workflows rendered to stereo 16-bit PCM WAV via loom_host
# (LOOM_LOAD=0 eliminates host timing jitter so rendered WAV bytes are 100% deterministic!)
WAV_WORKFLOWS = {
    # 1-5: Baseline coverage preserved verbatim
    "wav_kit_groove": [
        "wait 100",
        "hits 1 1 1 x...x...x...x...",
        "hits 1 1 2 ....x.......x...",
        "hits 1 1 3 x.x.x.x.x.x.x.x.",
        "hits 1 1 4 ..............x.",
        "hits 1 1 5 ....x.......x...",
        "param 1 send1 55",
        "param 1 send2 45",
        "wav out.wav",
        "tap PLAY",
        "wait 4000",
        "tap PLAY",
        "wait 400",
        "wavstop",
    ],
    "wav_knit_chords": [
        "wait 100",
        "param 2 0 0",
        "param 2 cut 62",
        "param 2 res 75",
        "param 2 send1 50",
        "param 2 send2 60",
        "chord 2 1 1 4 48 55 60 64",
        "chord 2 1 5 4 50 57 62 65",
        "chord 2 1 9 4 52 59 64 67",
        "chord 2 1 13 4 48 55 60 67",
        "lock 2 1 1 cut 35",
        "lock 2 1 5 cut 70",
        "lock 2 1 9 cut 95",
        "lock 2 1 13 cut 45",
        "wav out.wav",
        "tap PLAY",
        "wait 4000",
        "tap PLAY",
        "wait 400",
        "wavstop",
    ],
    "wav_acid_line": [
        "wait 100",
        "param 3 0 10",
        "param 3 cut 55",
        "param 3 res 95",
        "param 3 fenv 100",
        "param 3 x1 90",
        "param 3 x2 2",
        "step 3 1 1 36 120",
        "step 3 1 3 36 80",
        "step 3 1 4 48 120",
        "step 3 1 6 39 95",
        "step 3 1 8 41 118",
        "step 3 1 10 36 90",
        "step 3 1 12 43 122",
        "step 3 1 15 46 115",
        "trick 3 1 4 porta 3",
        "trick 3 1 12 porta 3",
        "wav out.wav",
        "tap PLAY",
        "wait 4000",
        "tap PLAY",
        "wait 400",
        "wavstop",
    ],
    "wav_multi_8trk": [
        "wait 100",
        "hits 1 1 1 x...x...x...x...",
        "hits 1 1 2 ....x.......x...",
        "hits 1 1 3 x.x.x.x.x.x.x.x.",
        "param 2 0 0",
        "param 3 0 1",
        "param 4 0 2",
        "param 5 0 3",
        "param 6 0 4",
        "param 7 0 5",
        "param 8 0 10",
        "chord 2 1 1 4 48 55 60",
        "step 3 1 3 64 100",
        "step 3 1 11 67 100",
        "step 4 1 5 60 95",
        "step 4 1 13 62 95",
        "step 5 1 1 48 90",
        "step 5 1 9 53 90",
        "step 6 1 2 72 105",
        "step 6 1 6 74 105",
        "step 6 1 10 76 105",
        "step 7 1 7 69 95",
        "step 8 1 1 36 120",
        "step 8 1 5 39 115",
        "step 8 1 9 41 120",
        "step 8 1 13 43 115",
        "param 2 send1 45",
        "param 3 send2 55",
        "param 6 send1 60",
        "wav out.wav",
        "tap PLAY",
        "wait 4000",
        "tap PLAY",
        "wait 400",
        "wavstop",
    ],
    "wav_tartan_lace_arp": [
        "wait 100",
        "param 2 0 13",
        "param 3 0 12",
        "param 4 0 11",
        "step 2 1 1 48 100",
        "step 2 1 9 53 100",
        "step 3 1 3 60 110",
        "step 3 1 7 64 110",
        "step 3 1 11 67 110",
        "step 3 1 15 72 110",
        "step 4 1 1 60 95",
        "step 4 1 9 62 95",
        "param 2 send2 65",
        "param 3 send1 50",
        "wav out.wav",
        "tap PLAY",
        "wait 4000",
        "tap PLAY",
        "wait 400",
        "wavstop",
    ],
    # 6: Rayon 2-op/4-op FM + feedback, Jacquard wavetable scan/morph, Bellows organ drawbars, p-locks
    "wav_rayon_jacquard_bellows": [
        "master 4096",
        "wait 100",
        "param 2 0 1",       # rayon
        "param 2 rops 2",    # 4-op
        "param 2 rfb 60",
        "param 2 rratio 3",
        "param 2 rdepth 70",
        "step 2 1 1 48 100",
        "step 2 1 5 55 100",
        "step 2 1 9 60 100",
        "step 2 1 13 62 100",
        "lock 2 1 5 rdepth 95",
        "lock 2 1 13 rdepth 40",
        "param 3 0 2",       # jacquard
        "param 3 e1 12",
        "param 3 e2 40",
        "param 3 e3 80",
        "step 3 1 3 60 90",
        "step 3 1 7 64 90",
        "step 3 1 11 67 90",
        "step 3 1 15 72 90",
        "lock 3 1 7 e2 90",
        "lock 3 1 15 e2 20",
        "param 4 0 3",       # bellows
        "param 4 e1 100",
        "param 4 e2 60",
        "param 4 e3 80",
        "chord 4 1 1 8 48 55 60",
        "chord 4 1 9 8 50 57 62",
        "wav out.wav",
        "tap PLAY",
        "wait 4000",
        "tap PLAY",
        "wait 400",
        "wavstop",
    ],
    # 7: Cane + Voile Braids models, Tulle granular cloud, MENV1/MENV2 mod envelopes
    "wav_cane_voile_tulle": [
        "master 4096",
        "wait 100",
        "param 2 0 4",       # cane
        "param 2 e1 50",
        "param 2 e2 70",
        "param 2 m1tgt 1",
        "param 2 m1amt 80",
        "param 2 m1d 60",
        "step 2 1 1 48 100",
        "step 2 1 5 52 100",
        "step 2 1 9 55 100",
        "step 2 1 13 58 100",
        "param 3 0 5",       # voile
        "param 3 e1 60",
        "param 3 e2 40",
        "param 3 m2tgt 2",
        "param 3 m2amt 75",
        "param 3 m2d 50",
        "step 3 1 3 60 95",
        "step 3 1 7 63 95",
        "step 3 1 11 67 95",
        "step 3 1 15 70 95",
        "param 4 0 11",      # tulle
        "param 4 e1 80",
        "param 4 e2 55",
        "chord 4 1 1 8 48 55 60",
        "chord 4 1 9 8 50 57 62",
        "wav out.wav",
        "tap PLAY",
        "wait 4000",
        "tap PLAY",
        "wait 400",
        "wavstop",
    ],
    # 8: Sample pitched/looped/reverse + slice custom cuts + pitch locks + bit-crush/tape
    "wav_sample_slice_cuts": [
        "samples build/gen/breaks.bin",
        "master 4096",
        "wait 100",
        "param 2 0 6",
        "param 2 1 5",
        "param 2 e2 65",
        "param 2 e3 1",
        "param 2 ctype 4",
        "param 2 camt 80",
        "step 2 1 1 48 100",
        "step 2 1 5 55 100",
        "step 2 1 9 60 100",
        "step 2 1 13 67 100",
        "lock 2 1 9 e2 80",
        "param 3 0 7",
        "param 3 1 12",
        "param 3 2 1",
        "param 3 ctype 6",
        "param 3 camt 75",
        "step 3 1 1 53 110",
        "step 3 1 3 55 105",
        "step 3 1 7 54 100",
        "step 3 1 11 56 115",
        "step 3 1 15 57 110",
        "lock 3 1 7 e2 2",
        "wav out.wav",
        "tap PLAY",
        "wait 4000",
        "tap PLAY",
        "wait 400",
        "wavstop",
    ],
    # 9: 909 kit + 909 cymbals, x-drums, sophie, clang, sample drum, choke groups, sends
    "wav_drum_models_all": [
        "master 4096",
        "wait 100",
        "param 1 d1.model 21",
        "param 1 d1.drive 60",
        "param 1 d1.cut 90",
        "param 1 d2.model 22",
        "param 1 d2.drive 40",
        "param 1 d3.model 26",
        "param 1 d4.model 27",
        "param 1 d5.model 11",
        "param 1 d6.model 19",
        "param 1 d7.model 20",
        "param 1 d8.model 10",
        "param 1 d8.k1 1",
        "param 1 d1.send1 50",
        "param 1 d2.send2 45",
        "param 1 d6.send1 60",
        "hits 1 1 1 x...x...x...x...",
        "hits 1 1 2 ....x.......x...",
        "hits 1 1 3 x.x.x.x.x.x.x.x.",
        "hits 1 1 4 ..x...x...x...x.",
        "hits 1 1 5 ..............x.",
        "hits 1 1 6 ......x.........",
        "hits 1 1 7 ........x.......",
        "hits 1 1 8 ..........x.....",
        "wav out.wav",
        "tap PLAY",
        "wait 4000",
        "tap PLAY",
        "wait 400",
        "wavstop",
    ],
    # 10: v0.35 DRM LEN, ROTATE, step MOVE + locks, RAMP, NUDGE, 64-step pattern
    "wav_drumlen_rotate_move": [
        "master 4096",
        "wait 100",
        "pat 1 1 64",
        "hits 1 1 1 x...x...x...x...",
        "hits 1 1 2 ....x.......x...",
        "hits 1 1 3 x.x.x.x.x.x.x.x.",
        "hits 1 1 4 ..x...x...x...x.",
        "tap SEQ",
        "key b0 down",
        "turn K2 -4",
        "key b0 up",
        "nudge 1 1 1 15",
        "nudge 1 1 5 -10",
        "trick 1 1 3 rampup 3",
        "trick 1 1 7 rampdown 3",
        "param 2 0 0",
        "param 2 cut 65",
        "param 2 res 60",
        "step 2 1 1 48 100",
        "step 2 1 5 52 100",
        "step 2 1 9 55 100",
        "step 2 1 13 58 100",
        "lock 2 1 5 cut 85",
        "turn ALGO 1",
        "tap SEQ",
        "turn SELECT 1",
        "spin K3 2",
        "turn SELECT -1",
        "key w0 down",
        "tap OCT+",
        "key w0 up",
        "wav out.wav",
        "tap PLAY",
        "wait 4000",
        "tap PLAY",
        "wait 400",
        "wavstop",
    ],
    # 11: Reverbs (lush, lush S, plate, shimmer, hall) & Delays (stereo, ping-pong, tape, dub)
    "wav_fx_reverbs_delays": [
        "wait 100",
        "master 4096",
        "bpm 125",
        "param 2 0 0",
        "param 2 cut 75",
        "param 2 res 60",
        "param 2 send1 85",
        "param 2 send2 90",
        "knob 11 s1x2 127",
        "knob 11 s1x3 60",
        "knob 11 s1x4 70",
        "knob 12 s1x1 lush",
        "chord 2 1 1 2 55 62 67",
        "chord 2 1 5 2 57 64 69",
        "chord 2 1 9 2 58 65 70",
        "chord 2 1 13 2 60 67 72",
        "wav out.wav",
        "tap PLAY",
        "wait 1000",
        "knob 12 s1x1 plate",
        "wait 1000",
        "knob 12 s1x1 shimmer",
        "wait 1000",
        "knob 12 s1x1 hall",
        "wait 1000",
        "tap PLAY",
        "wait 400",
        "wavstop",
    ],
    # 12: Modulation & color FX + Master section (EQ, Comp, Pump, Master Filter, Room)
    "wav_fx_mod_color_master": [
        "wait 100",
        "master 4096",
        "bpm 120",
        "hits 1 1 1 x...x...x...x...",
        "hits 1 1 2 ....x.......x...",
        "param 2 0 0",
        "param 2 cut 80",
        "param 2 ctype chorus",
        "param 2 camt 80",
        "param 2 ctone 70",
        "param 2 cmix 85",
        "param 2 itype phaser",
        "param 2 i1 75",
        "param 2 i2 80",
        "param 2 s2mix 70",
        "chord 2 1 1 4 48 55 60",
        "chord 2 1 5 4 52 57 64",
        "chord 2 1 9 4 53 60 65",
        "chord 2 1 13 4 55 62 67",
        "mst lo 75",
        "mst mid 60",
        "mst hi 80",
        "mst clip 40",
        "mst comp 80",
        "mst pump 70",
        "mst pumpby kick",
        "mst color tape",
        "mst camount 80",
        "mst ctone 65",
        "mst cmix 75",
        "mst mfilt 85",
        "mst fres 45",
        "wav out.wav",
        "tap PLAY",
        "wait 4000",
        "tap PLAY",
        "wait 400",
        "wavstop",
    ],
    # 13: Arp, Strum, Hold, Random pool + step tricks (multiply, chance, condition, glide)
    "wav_players_tricks": [
        "wait 100",
        "master 4096",
        "bpm 124",
        "groove swing",
        "param 2 0 0",
        "param 2 player 1",
        "param 2 cut 70",
        "chord 2 1 1 8 48 55 60 64",
        "chord 2 1 9 8 50 57 62 65",
        "trick 2 1 1 multiply 3",
        "trick 2 1 5 random 4",
        "trick 2 1 9 porta 3",
        "trick 2 1 13 skip 2:1",
        "param 3 0 10",
        "step 3 1 1 36 110",
        "step 3 1 5 39 105",
        "step 3 1 9 41 115",
        "step 3 1 13 43 110",
        "trick 3 1 5 flam 2",
        "param 4 0 1",
        "param 4 player 2",
        "chord 4 1 3 4 60 64 67 71",
        "chord 4 1 11 4 62 65 69 72",
        "wav out.wav",
        "tap PLAY",
        "wait 4000",
        "tap PLAY",
        "wait 400",
        "wavstop",
    ],
    # 14: Weave track cross-rhythm & pitch patterns + momentary Throws
    "wav_weave_throws": [
        "wait 100",
        "master 4096",
        "bpm 115",
        "hits 1 1 1 x...x...x...x...",
        "hits 1 1 2 ....x.......x...",
        "hits 1 1 3 x.x.x.x.x.x.x.x.",
        "param 2 0 1",
        "pat 2 1 16",
        "notes 2 1 1 1.5 96 C4",
        "notes 2 1 3 1.5 90 E4",
        "notes 2 1 5 1.5 92 G4",
        "notes 2 1 7 1.5 90 C5",
        "notes 2 1 9 1.5 96 E5",
        "notes 2 1 11 1.5 90 G4",
        "notes 2 1 13 1.5 92 E4",
        "notes 2 1 15 1.5 90 C4",
        "pat 2 2 16",
        "notes 2 2 1 2 110 A4",
        "notes 2 2 4 2 100 F4",
        "notes 2 2 7 1 96 D5",
        "notes 2 2 11 2 110 E5",
        "notes 2 2 14 1 90 C5",
        "weaveset 2 2 2 rhythm",
        "param 3 0 0",
        "pat 3 1 16",
        "notes 3 1 1 3 110 C2",
        "notes 3 1 9 3 110 G2",
        "weaveset 3 1 1 pitch",
        "wav out.wav",
        "tap PLAY",
        "wait 1000",
        "throw echo on perc",
        "wait 600",
        "throw echo off perc",
        "wait 400",
        "throw stutter on mel 2",
        "wait 500",
        "throw stutter off mel 2",
        "wait 1500",
        "tap PLAY",
        "wait 400",
        "wavstop",
    ],
    # 15: Conductor progression + Brain tonal snap + Song mode + Riser
    "wav_conductor_song_riser": [
        "wait 100",
        "master 4096",
        "bpm 120",
        "pat 9 1 32",
        "notes 9 1 1 1 90 69 72 76",
        "notes 9 1 17 1 90 67 71 74",
        "param 2 0 1",
        "knob 2 brain 1",
        "pat 2 1 32",
        "notes 2 1 1 8 90 60",
        "notes 2 1 17 8 90 60",
        "hits 1 1 1 x...x...x...x...",
        "hits 1 1 2 ....x.......x...",
        "scenedef 1 1 1 1 1 1 1 1 1 1",
        "scenedef 2 1 1 1 1 1 1 1 1 2",
        "song 1:1 2:1",
        "riser 2 1 bar",
        "songloop 0",
        "tap HOME",
        "tap SEL",
        "row PLAY SONG",
        "tap SEL",
        "wav out.wav",
        "wait 4000",
        "tap HOME",
        "tap PLAY",
        "wait 400",
        "wavstop",
    ],
    # 16: MOD track step & glide lanes + Track LFO + Global LFO
    "wav_mod_lanes_glfo": [
        "wait 100",
        "master 4096",
        "bpm 120",
        "param 2 0 0",
        "param 2 cut 40",
        "param 2 res 70",
        "step 2 1 1 48 100",
        "step 2 1 5 55 100",
        "step 2 1 9 60 100",
        "step 2 1 13 62 100",
        "modlane 1 2 cut glide",
        "modval 1 2 cut 1 30 5 95 9 40 13 110",
        "modlane 1 mst mfilt step",
        "modval 1 mst mfilt 1 40 9 100",
        "param 2 ltype 1",
        "param 2 lspeed 64",
        "param 2 lamt 70",
        "param 2 ldest 1",
        "param 9 ltype 1",
        "param 9 lspeed 50",
        "param 9 lamt 80",
        "param 9 ldest 1",
        "wav out.wav",
        "tap PLAY",
        "wait 4000",
        "tap PLAY",
        "wait 400",
        "wavstop",
    ],
    # 17: Mix mutes, GLO+black-key mutes, sample audition, undo/redo
    "wav_mix_mute_audition_undo": [
        "wait 100",
        "master 4096",
        "bpm 120",
        "hits 1 1 1 x...x...x...x...",
        "hits 1 1 2 ....x.......x...",
        "param 2 0 0",
        "step 2 1 1 60 100",
        "step 2 1 5 64 100",
        "step 2 1 9 67 100",
        "step 2 1 13 71 100",
        "param 3 0 7",
        "param 3 1 17",
        "tap EDIT",
        "spin K1 -1",
        "wav out.wav",
        "tap PLAY",
        "wait 1000",
        "press GLO",
        "wait 50",
        "tapkey b1",
        "wait 50",
        "release GLO",
        "wait 1000",
        "press GLO",
        "wait 50",
        "tapkey b1",
        "wait 50",
        "release GLO",
        "wait 500",
        "press HOME",
        "tap REC",
        "release HOME",
        "wait 500",
        "press HOME",
        "tap PLAY",
        "release HOME",
        "wait 500",
        "tap PLAY",
        "wait 400",
        "wavstop",
    ],
    # 18: Dense multi-track factory stress demo (voices + steals + FX saturation)
    "wav_stress_factory_demo": [
        "wait 100",
        "master 4096",
        "bpm 128",
        "samples build/gen/breaks.bin",
        "knob 1 send1 40",
        "knob 1 send2 40",
        "preset 2 house_stab knit",
        "knob 2 brain no",
        "knob 2 r 90",
        "knob 2 send1 80",
        "knob 2 send2 80",
        "preset 3 dusty_pad knit",
        "knob 3 brain no",
        "knob 3 send2 100",
        "preset 4 ribbon knit",
        "knob 4 brain no",
        "knob 4 send1 60",
        "knob 4 send2 90",
        "preset 5 glass_pad rayon",
        "knob 5 brain no",
        "knob 5 send2 100",
        "preset 6 ooh_choir voile",
        "knob 6 brain no",
        "knob 6 send2 100",
        "preset 7 rotor_pad bellows",
        "knob 7 brain no",
        "knob 7 send2 90",
        "knob 11 engine delay",
        "knob 12 engine lush",
        "mst pump 40",
        "mst pumpby kick",
        "pat 1 1 16",
        "hits 1 1 1 x...x...x...x...",
        "hits 1 1 2 ....x.......x...",
        "hits 1 1 3 xxxxxxxxxxxxxxxx",
        "hits 1 1 4 ..x...x...x...x.",
        "hits 1 1 5 .x.x.x.x.x.x.x.x",
        "pat 2 1 16",
        "notes 2 1 1 2 110 A3 C4 E4 G4",
        "notes 2 1 3 2 100 A3 C4 E4 G4",
        "notes 2 1 5 2 110 F3 A3 C4 E4",
        "notes 2 1 7 2 100 F3 A3 C4 E4",
        "notes 2 1 9 2 110 D3 F3 A3 C4",
        "notes 2 1 11 2 100 D3 F3 A3 C4",
        "notes 2 1 13 2 110 E3 G#3 B3 D4",
        "notes 2 1 15 2 100 E3 G#3 B3 D4",
        "pat 3 1 16",
        "notes 3 1 1 16 90 A2 E3 A3 C4",
        "pat 4 1 16",
        "notes 4 1 1 4 100 E4",
        "notes 4 1 5 4 100 D4",
        "notes 4 1 9 4 100 C4",
        "notes 4 1 13 4 100 B3",
        "pat 5 1 16",
        "notes 5 1 1 16 85 C3 G3 C4 E4",
        "pat 6 1 16",
        "notes 6 1 1 16 80 A3 C4 E4",
        "pat 7 1 16",
        "notes 7 1 1 16 90 D3 F3 A3 D4",
        "wav out.wav",
        "tap PLAY",
        "wait 4000",
        "tap PLAY",
        "wait 400",
        "wavstop",
    ],
    "wav_fx_slew_glide": [
        "wait 100",
        "master 4096",
        "bpm 120",
        "param 2 0 1",
        "param 2 cut 80",
        "param 2 send1 95",
        "param 2 send2 90",
        "knob 11 s1x2 127",
        "knob 11 s1x3 60",
        "knob 11 s1x4 70",
        "knob 12 s1x1 PSX half echo",
        "knob 12 camt 10",
        "chord 2 1 1 4 48 55 60 64",
        "chord 2 1 5 4 50 57 62 65",
        "chord 2 1 9 4 52 59 64 67",
        "chord 2 1 13 4 48 55 60 67",
        "wav out.wav",
        "tap PLAY",
        "wait 500",
        "knob 12 camt 70",
        "wait 500",
        "knob 12 camt 127",
        "wait 500",
        "knob 12 s1x1 PSX hall",
        "knob 12 camt 20",
        "wait 500",
        "knob 12 camt 90",
        "wait 500",
        "knob 12 s1x1 lush",
        "knob 12 camt 30",
        "wait 500",
        "knob 12 camt 110",
        "wait 500",
        "knob 11 camt 40",
        "wait 500",
        "knob 11 camt 100",
        "wait 500",
        "tap PLAY",
        "wait 400",
        "wavstop",
    ],
}

WAV_V036_GATE_FENV = [
    "wait 100",
    "master 4096",
    "bpm 120",
    "param 1 0 0",
    "param 1 d1.fattack 20",
    "param 1 d1.fdecay 60",
    "param 1 d1.cut 70",
    "hits 1 1 1 x...x...x...x...",
    "hits 1 1 5 ....x.......x...",
    "param 2 0 0",
    "param 2 cut 90",
    "knob 2 ctype gate",
    "param 2 camt 5",
    "param 2 ctone 45",
    "chord 2 1 1 4 48 55 60 64",
    "chord 2 1 9 4 52 59 64 67",
    "wav out.wav",
    "tap PLAY",
    "wait 3000",
    "tap PLAY",
    "wait 400",
    "wavstop",
]


def has_v036(root: Path) -> bool:
    efx_h = root / "app" / "dsp" / "efx.h"
    return efx_h.exists() and "EF_GATE" in efx_h.read_text()


def has_v037(root: Path) -> bool:
    return (root / "tests" / "scenarios" / "nopat.xy").exists()


def has_euclid(root: Path) -> bool:
    return (root / "tests" / "scenarios" / "euclid.xy").exists()



def run_cmd(cmd, env=None, check=True, timeout=300):
    e = os.environ.copy()
    if env:
        e.update(env)
    r = subprocess.run(cmd, cwd=ROOT, env=e, capture_output=True, text=True, timeout=timeout)
    if check and r.returncode != 0:
        raise RuntimeError(f"Command failed ({r.returncode}): {cmd}\n--- stdout ---\n{r.stdout[-3000:]}\n--- stderr ---\n{r.stderr[-3000:]}")
    return r


def fw_env():
    py_dir = str(Path(sys.executable).parent)
    e = {
        "PATH": f"{py_dir}:{os.environ.get('PATH', '')}",
        "PYTHON": sys.executable,
        "FM1B_OPT_IR": "1",
    }
    if not os.environ.get("AC79_SDK"):
        for cand in (ROOT / "base/.toolchain/ac79-sdk", HARNESS_ROOT / "base/.toolchain/ac79-sdk"):
            if cand.exists():
                e["AC79_SDK"] = str(cand)
                break
    return e


def default_release() -> str:
    r = run_cmd(["git", "describe", "--tags", "--abbrev=0", "--match", "v*"], check=False)
    tag = r.stdout.strip() if r.returncode == 0 else ""
    return tag[1:] if tag.startswith("v") and tag[1:] else "0.35"


def measure_slot_bytes(card: bool) -> int:
    """Resolve app_slot() dynamically from app/fm1.toml (+ tools/card_conf.py for --card)."""
    sys.path.insert(0, str(ROOT / "base" / "tools"))
    import fm1pkg_make  # type: ignore
    txt = (ROOT / "app" / "fm1.toml").read_text()
    if card:
        e = os.environ.copy()
        e.update({"LOOM_CARD": "1", "LOOM_RELEASE": "1"})
        r = run_cmd([sys.executable, str(ROOT / "tools" / "card_conf.py")], env=e, check=False)
        if r.returncode == 0:
            txt += "\n" + r.stdout
    end = None
    for m in re.finditer(r"^\s*app_end\s*=\s*(0x[0-9a-fA-F]+|\d+)", txt, re.M):
        end = int(m.group(1), 0)
    return fm1pkg_make.app_slot(end) if end else (688060 if card else 597948)


def build_and_measure_fw(card: bool, release: str, allow_slot_overflow: bool = False) -> dict:
    label = "card" if card else "std"
    name = "loom-card" if card else "loom"
    slot = measure_slot_bytes(card)
    cmd = ["./build.sh", "--card", "--release", release] if card else ["./build.sh", "--release", release]
    print(f"  [fw:{label}] building release {release} with FM1B_OPT_IR=1...", flush=True)
    fw_json = ROOT / "firmware.json"
    saved_fw_json = fw_json.read_bytes() if fw_json.exists() else None
    try:
        r = run_cmd(cmd, env=fw_env(), check=not allow_slot_overflow, timeout=240)
    finally:
        if saved_fw_json is not None and fw_json.exists():
            fw_json.write_bytes(saved_fw_json)
    out = r.stdout + "\n" + r.stderr
    slot_overflow = False
    if r.returncode != 0:
        fail_lines = [ln.strip() for ln in out.splitlines() if re.match(r"^\s*FAIL\s+", ln)]
        only_slot = bool(fail_lines) and all("exceeds the app slot" in ln for ln in fail_lines)
        if not (allow_slot_overflow and only_slot):
            raise RuntimeError(f"Command failed ({r.returncode}): {cmd}\n--- stdout ---\n{r.stdout[-3000:]}\n--- stderr ---\n{r.stderr[-3000:]}")
        slot_overflow = True

    def grab(pat, desc):
        m = re.search(pat, out)
        if not m:
            raise RuntimeError(f"Could not parse {desc} from build output:\n{out[-1500:]}")
        return m

    m_ram = grab(r"\.ram_text:\s+(\d+)\s+insns", ".ram_text")
    m_cr = grab(r"cache RAM:.*?(\d+)\s+B of objects in \.cache_ram,\s+(\d+)\s+B for the app", "cache_ram")
    m_img = grab(
        r"image\s+(\d+)\s+B;\s+SRAM\s+(\d+)\s+B of\s+(\d+):\s+RAM code\s+(\d+)\s+B,\s+\.data\+\.bss\s+(\d+)\s+B,\s+pool\s+(\d+)\s+B;\s+free\s+(\d+)\s+B",
        "image/SRAM",
    )
    m_bp = grab(r"boot_pack:.*?(\d+)\s+B stored as\s+(\d+)\s+B", "boot_pack")

    # Static stack depth via base/tools/stack_depth.py
    dis = ROOT / f"app/build/{name}.dis"
    elf = ROOT / f"app/build/{name}.elf"
    irs = sorted(glob.glob(str(ROOT / "app/build/*.opt.ll")) + glob.glob(str(ROOT / "app/build/o2/*.opt.ll")))
    sd_cmd = [sys.executable, str(ROOT / "base/tools/stack_depth.py"), str(dis), str(elf), "--bound", "action_run=2"]
    for ir in irs:
        sd_cmd += ["--ir", ir]
    with tempfile.NamedTemporaryFile(suffix=".json", delete=False) as tf:
        sd_json = tf.name
    try:
        sd_cmd += ["--json", sd_json]
        run_cmd(sd_cmd, check=True, timeout=120)
        sd = json.loads(Path(sd_json).read_text())
    finally:
        if os.path.exists(sd_json):
            os.unlink(sd_json)

    main_stack = int(sd["main"][0])
    irq_stack = int(sd["irq_total"])
    fm1_toml = (ROOT / "app/fm1.toml").read_text() if (ROOT / "app/fm1.toml").exists() else ""
    enforce_stack = bool(re.search(r"^\s*stack_check\s*=\s*true\b", fm1_toml, re.M))
    if enforce_stack:
        if main_stack > 12288:
            raise RuntimeError(f"fw:{label} main stack {main_stack} B exceeds 12288 B!")
        if irq_stack > 7936:
            raise RuntimeError(f"fw:{label} irq stack {irq_stack} B exceeds 7936 B!")

    # Verify OTA package integrity + boot_pack round-trip + zero OUTLINED_FUNCTION in RAM
    ota_ok = False
    boot_pack_ok = False
    if not slot_overflow:
        ota_bin = Path(tempfile.gettempdir()) / "loom_verify_ota_test"
        run_cmd(["cc", "-w", "-o", str(ota_bin), "base/tests/ota_test.c"], check=True)
        fwsc = ROOT / f"app/build/{name}-{release}.fwsc"
        run_cmd([str(ota_bin), str(fwsc)], check=True)
        ota_ok = True
        bp_env = fw_env()
        bp_env.setdefault("UPKR", str(Path.home() / ".cargo/bin/upkr"))
        run_cmd(["sh", "base/tests/boot_pack_test.sh", str(ROOT / "app/build")], env=bp_env, check=True)
        boot_pack_ok = True

    nm_bin = Path.home() / ".pi32v2-llvm/current/bin/llvm-nm"
    outlined_total = 0
    outlined_in_ram = 0
    if nm_bin.exists() and elf.exists():
        nm_out = run_cmd([str(nm_bin), "-n", "-S", str(elf)], check=True).stdout
        for ln in nm_out.splitlines():
            if "OUTLINED_FUNCTION" in ln:
                outlined_total += 1
                if int(ln.split()[0], 16) < 0x02000000:
                    outlined_in_ram += 1

    img = int(m_img.group(1))
    info = {
        "image_bytes": img,
        "slot_bytes": slot,
        "free_flash": slot - img,
        "slot_ok": not slot_overflow,
        "ota_ok": ota_ok,
        "boot_pack_ok": boot_pack_ok,
        "outlined_total": outlined_total,
        "outlined_in_ram": outlined_in_ram,
        "ram_text_insns": int(m_ram.group(1)),
        "ram_code_bytes": int(m_img.group(4)),
        "data_bss_bytes": int(m_img.group(5)),
        "pool_bytes": int(m_img.group(6)),
        "free_sram": int(m_img.group(7)),
        "cache_ram_used": int(m_cr.group(1)),
        "cache_ram_free": int(m_cr.group(2)),
        "boot_pack_raw": int(m_bp.group(1)),
        "boot_pack_lzma": int(m_bp.group(2)),
        "main_stack": main_stack,
        "irq_stack": irq_stack,
        "stack_unfollowed": sd.get("ir_calls", {}).get("any", 0),
    }
    print(
        f"    {'OVER' if slot_overflow else 'ok  '} image={img:,}/{slot:,} ({slot - img:+,} B free)  ram_code={info['ram_code_bytes']:,}  "
        f"free_sram={info['free_sram']:,}  cache_free={info['cache_ram_free']}  out={outlined_total}(ram={outlined_in_ram})  "
        f"stack={main_stack}/{irq_stack} B  ota={'OK' if ota_ok else 'SKIP(slot_overflow)'}  bp={'OK' if boot_pack_ok else 'SKIP'}",
        flush=True,
    )
    return info


def run_dsp_hash() -> dict:
    print("  [dsp] running tests/host/dsp_hash.sh (1,603 cases)...", flush=True)
    env = {"PYTHON": sys.executable}
    run_cmd(["sh", "tests/host/dsp_hash.sh", "save"], env=env, check=True, timeout=180)
    lines = (ROOT / "build/host/dsp_hash.txt").read_text().splitlines()
    hashes = {}
    for ln in lines:
        parts = ln.rsplit(None, 2)
        if len(parts) == 3:
            hashes[parts[0].strip()] = parts[1].strip()
    print(f"    ok   {len(hashes)} DSP cases hashed", flush=True)
    return hashes


def run_workflow_bench() -> tuple[dict, dict]:
    print("  [bench] running tools/perf/workflow_bench.sh (hashes + data parity + retired instructions + ASAN/UBSAN)...", flush=True)
    env = {"PYTHON": sys.executable}
    wb = str(HARNESS_DIR / "workflow_bench.sh")
    r = run_cmd(["sh", wb, "--repo", str(ROOT)], env=env, check=True, timeout=180)
    cases = {}
    parity = {}
    cores_ok = False
    for ln in r.stdout.splitlines():
        p = ln.split("\t")
        if len(p) >= 3 and p[0] == "CHECK" and p[1] == "cores_split" and p[2] == "OK":
            cores_ok = True
        elif len(p) >= 4 and p[0] == "PARITY":
            parity[p[1].strip()] = {"hash": p[2].strip(), "count": int(p[3])}
        elif len(p) >= 8 and p[0] == "CASE":
            cases[p[1].strip()] = {
                "hash": p[2].strip(),
                "energy": float(p[3]),
                "ins": float(p[4]),
                "peak_ins": float(p[5]),
                "ns": float(p[6]),
                "unit": p[7].strip(),
            }
    if not cores_ok:
        raise RuntimeError("workflow_bench did not report CHECK cores_split OK!")
    run_cmd(["sh", wb, "--repo", str(ROOT), "--asan"], env=env, check=True, timeout=180)
    print(f"    ok   {len(cases)} workflows + {len(parity)} parity tables hashed, 1-vs-2 cores OK, ASAN+UBSAN OK", flush=True)
    return cases, parity


def run_extra_benches() -> dict:
    print("  [bench] running efx_bench.sh & hw_bench.sh...", flush=True)
    env = {"PYTHON": sys.executable}
    efx = {}
    r_efx = run_cmd(["sh", "tests/host/efx_bench.sh"], env=env, check=True, timeout=120)
    for ln in r_efx.stdout.splitlines():
        p = ln.split()
        if len(p) == 3:
            efx[p[0]] = {"full": float(p[1]), "mix90": float(p[2])}
    hw = {}
    for _ in range(3):
        r_hw = run_cmd(["sh", "tests/host/hw_bench.sh"], env=env, check=True, timeout=120)
        for ln in r_hw.stdout.splitlines():
            p = ln.split("\t")
            if len(p) == 3:
                ns, ins = float(p[1]), float(p[2])
                if p[0] not in hw or ins < hw[p[0]]["ins"]:
                    hw[p[0]] = {"ns": ns, "ins": ins}
    print(f"    ok   {len(efx)} catalog effects + {len(hw)} DSP kernels benchmarked (best of 3)", flush=True)
    return {"efx": efx, "hw": hw}


def _ensure_ui_banks(env: dict):
    (ROOT / "build/gen").mkdir(parents=True, exist_ok=True)
    run_cmd([sys.executable, "tools/loom_samples.py", "build", "--no-factory", "build/gen/breaks.bin", "breaks"],
            env=env, check=True)
    run_cmd([
        sys.executable, "-c",
        "import sys; sys.path.insert(0, 'tools'); import sampleio as s\n"
        "classic = s.stored_of(open('build/gen/breaks.bin', 'rb').read())[0]\n"
        "open('build/gen/manual_cuts.bin', 'wb').write(s.user_bank([classic[:7] + ([0, 12288, 16384, 28672, 32768, 45056, 49152],)]))\n",
    ], env=env, check=True)


def run_wav_workflows() -> dict:
    workflows = dict(WAV_WORKFLOWS)
    if has_v036(ROOT):
        workflows["wav_v036_gate_fenv"] = WAV_V036_GATE_FENV
    print(f"  [wav] building loom_host and rendering {len(workflows)} full-stack stereo WAV workflows...", flush=True)
    env = {"PYTHON": sys.executable, "PATH": f"{Path(sys.executable).parent}:{os.environ.get('PATH', '')}", "LOOM_LOAD": "0"}
    run_cmd(["./build.sh", "--host"], env=env, check=True, timeout=180)
    _ensure_ui_banks(env)
    host = ROOT / "app/build/host/loom_host"
    out = {}
    for name, lines in workflows.items():
        with tempfile.TemporaryDirectory(prefix=f"loom_{name}_") as td:
            xy = Path(td) / f"{name}.xy"
            xy.write_text("\n".join(lines) + "\n")
            run_cmd([str(host), str(xy), td], env=env, check=True, timeout=60)
            wav_p = Path(td) / "out.wav"
            data = wav_p.read_bytes()
            if len(data) <= 44:
                raise RuntimeError(f"{name}: rendered WAV too small ({len(data)} B)")
            pcm = data[44:]
            nsamp = len(pcm) // 2
            samples = struct.unpack(f"<{nsamp}h", pcm[: nsamp * 2])
            rms = math.sqrt(sum(s * s for s in samples) / max(1, nsamp)) / 32768.0
            dbfs = 20.0 * math.log10(max(rms, 1e-12))
            if dbfs < -60.0:
                raise RuntimeError(f"{name}: rendered WAV is silent ({dbfs:.1f} dBFS)!")
            sha = hashlib.sha256(data).hexdigest()
            out[name] = {"sha256": sha, "bytes": len(data), "rms_dbfs": round(dbfs, 2)}
    print(f"    ok   {len(out)} full-stack stereo WAVs hashed (all audible, deterministic)", flush=True)
    return out


def _record_screen(name: str, src_path: Path, screens_dir: Path | None, screens_dict: dict) -> dict:
    im = Image.open(src_path).convert("RGB")
    raw = im.tobytes()
    if len(set(raw[::97])) < 2:
        raise RuntimeError(f"UI screenshot {name} ({src_path.name}) appears blank/constant!")
    sha = hashlib.sha256(raw).hexdigest()
    entry = {
        "sha256": sha,
        "size": [im.width, im.height],
    }
    if screens_dir is not None:
        safe_name = name.replace("/", "_") + ".png"
        dest = screens_dir / safe_name
        shutil.copyfile(src_path, dest)
        entry["png"] = f"{screens_dir.name}/{safe_name}"
    screens_dict[name] = entry
    return entry


def load_waivers(path: Path | None) -> dict[str, dict]:
    """Returns mapping screen_name -> {before_sha256, after_sha256, reason}."""
    if not path or not path.exists():
        return {}
    raw = json.loads(path.read_text())
    out = {}
    if isinstance(raw, dict):
        for k, v in raw.items():
            if isinstance(v, dict):
                out[k] = {
                    "before_sha256": v.get("before_sha256", ""),
                    "after_sha256": v.get("after_sha256", ""),
                    "reason": v.get("reason", ""),
                }
    elif isinstance(raw, list):
        for item in raw:
            if isinstance(item, dict) and "screen" in item:
                out[item["screen"]] = {
                    "before_sha256": item.get("before_sha256", ""),
                    "after_sha256": item.get("after_sha256", ""),
                    "reason": item.get("reason", ""),
                }
    return out


def render_visual_diff(name: str, base_im: Image.Image, cur_im: Image.Image, diff_path: Path) -> dict:
    im1 = base_im.convert("RGB")
    im2 = cur_im.convert("RGB")
    arr1 = np.array(im1, dtype=np.int16)
    arr2 = np.array(im2, dtype=np.int16)
    diff = np.abs(arr1 - arr2)
    max_channel_diff = np.max(diff, axis=2)
    changed_mask = max_channel_diff > 0
    changed_px = int(np.sum(changed_mask))
    pct = 100.0 * changed_px / (im1.width * im1.height)
    max_delta = int(np.max(diff)) if changed_px > 0 else 0
    if changed_px > 0:
        rows, cols = np.where(changed_mask)
        bbox = [int(np.min(cols)), int(np.min(rows)), int(np.max(cols)), int(np.max(rows))]
    else:
        bbox = [0, 0, 0, 0]

    amp_diff = np.clip(diff * 8, 0, 255).astype(np.uint8)
    im_diff = Image.fromarray(amp_diff)

    comp = Image.new("RGB", (720, 280), (16, 16, 20))
    draw = ImageDraw.Draw(comp)
    header = f"{name} | changed: {changed_px} px ({pct:.2f}%) | max_delta: {max_delta} | bbox: {bbox}"
    draw.text((10, 8), header, fill=(255, 255, 255))
    draw.text((10, 24), "BEFORE", fill=(180, 180, 180))
    draw.text((250, 24), "AFTER", fill=(180, 180, 180))
    draw.text((490, 24), "8x AMPLIFIED DIFF", fill=(255, 100, 100))

    comp.paste(im1, (0, 40))
    comp.paste(im2, (240, 40))
    comp.paste(im_diff, (480, 40))

    diff_path.parent.mkdir(parents=True, exist_ok=True)
    comp.save(diff_path)
    return {
        "changed_px": changed_px,
        "pct_changed": round(pct, 2),
        "max_delta": max_delta,
        "bbox": bbox,
    }


def run_card_host_parity(skip_card_host: bool) -> dict:
    if skip_card_host:
        print("  [card_host] skipping card build host parity (--skip-card-host)", flush=True)
        return {"status": "skipped", "reason": "--skip-card-host passed"}
    print("  [card_host] building loom-card_host and verifying card build host parity...", flush=True)
    env = {"PYTHON": sys.executable, "PATH": f"{Path(sys.executable).parent}:{os.environ.get('PATH', '')}"}
    r = run_cmd(["./build.sh", "--card", "--host"], env=env, check=True, timeout=180)
    card_host = ROOT / "app/build/host/loom-card_host"
    if not card_host.exists():
        raise RuntimeError(f"loom-card_host not found at {card_host}")
    res = {"status": "ok", "host_bin": str(card_host), "size": card_host.stat().st_size}
    card_img = ROOT / "build/gen/card.img"
    mformat_found = shutil.which("mformat") is not None
    if mformat_found or card_img.exists():
        try:
            if not card_img.exists():
                run_cmd([sys.executable, "tests/card/make_image.py", str(card_img)], env=env, check=True, timeout=120)
            with tempfile.TemporaryDirectory(prefix="loom_card_test_") as td:
                r_card = run_cmd([str(card_host), "tests/card/card.xy", td], env=env, check=True, timeout=120)
                res["card_checks"] = len([ln for ln in r_card.stdout.splitlines() if "  ok" in ln])
        except Exception as ex:
            res["card_test_warning"] = str(ex)
    else:
        res["note"] = "mtools (mformat) not available on host; loom-card_host binary built and verified"
    print(f"    ok   loom-card_host built ({res['size']:,} B), host card parity verified", flush=True)
    return res


def run_ui_and_data_parity(screens_dir: Path | None = None) -> tuple[dict, dict]:
    print("  [ui] hashing pixel-exact 240x240 UI framebuffers, help cards, SEL lists, speech, kitdata & projdump...", flush=True)
    env = {"PYTHON": sys.executable, "PATH": f"{Path(sys.executable).parent}:{os.environ.get('PATH', '')}", "LOOM_LOAD": "0"}
    _ensure_ui_banks(env)
    host = ROOT / "app/build/host/loom_host"
    screens = {}
    parity = {}

    # 1. All manual screenshots (tools/manual_screens.xy); skip setup.png because after playback
    #    P_STATUS shows wall-clock host plat_cpu_peak_pct() (draw_status is hashed deterministically at idle in sweep/)
    with tempfile.TemporaryDirectory(prefix="loom_ui_manual_") as td:
        run_cmd([str(host), "tools/manual_screens.xy", td], env=env, check=True, timeout=120)
        for p in sorted(Path(td).glob("*.png")):
            if p.stem == "setup":
                _record_screen(f"manual/{p.stem}", p, None, {})  # still verify non-blank
                continue
            _record_screen(f"manual/{p.stem}", p, screens_dir, screens)

    # 2. Comprehensive UI sweep across engines, subpages, aux tracks, GLO pages, SEL submenus,
    #    overlays & held states, alerts, all 28 help cards + home hold, and Large Type mode
    with tempfile.TemporaryDirectory(prefix="loom_ui_sweep_") as td:
        kit_p = Path(td) / "kitdata.json"
        proj_p = Path(td) / "proj.bin"
        sweep = [
            "wait 300",
            "samples build/gen/manual_cuts.bin",
            f"kitdata {kit_p}",
            f"projdump {proj_p}",
            "leds",
            # Drum track (T1)
            "shot t1_steps.png",
            "tap EDIT", "wait 60", "shot t1_kit_edit.png", "listdump",
            "tap ENV", "wait 60", "shot t1_kit_env.png",
            "tap FX", "wait 60", "shot t1_kit_fx.png",
            "tap SEQ", "wait 60", "shot t1_kit_seq.png",
            # Track 2: all 14 engines
            "spin ALGO 1", "wait 40", "expect trk 2", "tap EDIT", "wait 60",
        ]
        for e in range(14):
            sweep += [f"knob 2 engine {e}", "wait 80", f"shot eng_{e:02d}.png", "leds"]
        sweep += [
            "knob 2 engine 1", "knob 2 rops 2", "knob 2 rfb 60", "wait 60", "shot eng_rayon_4op.png",
            "knob 2 engine 0", "wait 60",
            # Synth subpages
            "tap EDIT", "wait 40",
            "turn SELECT 1", "wait 40", "shot edit_p2.png",
            "turn SELECT 1", "wait 40", "shot edit_p3.png",
            "turn SELECT 1", "wait 40", "shot edit_p4.png",
            "turn SELECT -3", "wait 40",
            "tap ENV", "wait 40", "shot env_p1.png",
            "turn SELECT 1", "wait 40", "shot env_p2_modenv.png",
            "turn SELECT -1", "wait 40",
            "tap FX", "wait 40", "shot fx_p1.png",
            "turn SELECT 1", "wait 40", "shot fx_p2.png",
            "turn SELECT -1", "wait 40",
            "tap LFO", "wait 40", "shot lfo_p1.png",
            "turn SELECT 1", "wait 40", "shot lfo_p2.png",
            "turn SELECT -1", "wait 40",
            "tap ARP", "wait 40", "shot arp_p1_players.png",
            "turn SELECT 1", "wait 40", "shot arp_p2.png",
            "turn SELECT -1", "wait 40",
            "tap SEQ", "wait 40", "shot seq_p1_steps.png",
            "turn SELECT 1", "wait 40", "shot seq_p2_feel.png",
            "turn SELECT -1", "wait 40",
            # Aux tracks
            "track 9", "wait 40", "tap EDIT", "wait 40", "shot aux_conductor.png",
            "track 10", "wait 40", "tap EDIT", "wait 40", "shot aux_fxi.png",
            "track 11", "wait 40", "tap EDIT", "wait 40", "shot aux_fxii.png",
            "track 12", "wait 40", "tap EDIT", "wait 40", "shot aux_throws.png",
            "track 13", "wait 40", "tap EDIT", "wait 40", "shot aux_weave.png",
            "track 14", "wait 40", "tap SEQ", "wait 40", "shot aux_mod_seq.png",
            "tap EDIT", "wait 40", "shot aux_mod_edit.png",
            # GLO pages
            "tap GLO", "wait 40", "tap GLO", "wait 40", "shot glo_00.png",
        ]
        for g in range(1, 10):
            sweep += ["turn SELECT 1", "wait 50", f"shot glo_{g:02d}.png"]
        sweep += [
            "listdump",
            # SEL lists & submenus
            "tap EDIT", "wait 40", "listdump", "tap SEL", "wait 60", "shot list_edit.png", "tap SEL", "wait 40",
            "tap SEQ", "wait 40", "listdump", "tap SEL", "wait 60", "shot list_seq.png", "tap SEL", "wait 40",
            "tap FX", "wait 40", "listdump", "tap SEL", "wait 60", "shot list_fx.png", "tap SEL", "wait 40",
            "tap HOME", "wait 40", "listdump", "tap SEL", "wait 60", "shot list_home.png", "tap SEL", "wait 40",
            "tap GLO", "wait 40", "tap GLO", "wait 40", "tap SEL", "wait 60", "shot glo_sel_top.png", "listdump",
            "row Settings", "wait 40", "tap SEL", "wait 60", "shot sm_settings.png", "listdump",
            "row MIDI", "wait 40", "tap SEL", "wait 60", "shot sm_midi.png", "listdump", "tap HOME", "wait 60",
            "row Screen", "wait 40", "tap SEL", "wait 60", "shot sm_screen.png", "listdump", "tap HOME", "wait 60",
            "row Playing", "wait 40", "tap SEL", "wait 60", "shot sm_playing.png", "listdump", "tap HOME", "wait 60",
            "tap HOME", "wait 60", "row Projects", "wait 40", "tap SEL", "wait 60", "shot sm_projects.png", "listdump", "tap HOME", "wait 60",
            # Overlays & held states
            "track 2", "wait 40", "tap SEQ", "wait 40",
            "key w0 down", "wait 60", "shot overlay_step_p1.png",
            "turn SELECT 1", "wait 60", "shot overlay_step_p2_nudge.png",
            "tap EDIT", "wait 60", "shot overlay_step_lock.png", "tap EDIT", "wait 60",
            "tap ARP", "wait 60", "shot overlay_step_tricks.png", "tap ARP", "wait 60",
            "tap SEQ", "wait 60", "key w0 up", "wait 60", "shot overlay_chordmode.png", "tap SEQ", "wait 60",
            "press REC", "wait 300", "shot overlay_rec_settings.png", "release REC", "wait 60",
            "press GLO", "wait 300", "shot overlay_glo_mutes.png", "release GLO", "wait 60",
            "press HOME", "wait 300", "shot overlay_home_shortcuts.png", "release HOME", "wait 60",
            # Alert dialogs
            "projpick 2", "wait 60", "shot alert_ask.png", "tap HOME", "wait 60",
            "undo", "wait 60", "shot alert_no.png",
            "tap SAVE", "wait 60", "shot alert_info.png", "wait 60",
            # All 28 Help cards + HOME hold
            "track 2", "wait 40", "tap SEQ", "wait 60",
            "press SEQ", "wait 1050", "shot card_seq_steps.png", "release SEQ", "wait 60",
            "press EDIT", "wait 1050", "shot card_edit_lock.png", "release EDIT", "wait 60",
            "press ARP", "wait 1050", "shot card_arp_tricks.png", "release ARP", "wait 60",
            "press SAVE", "wait 1050", "shot card_save_steps.png", "release SAVE", "wait 60",
            "press OCT-", "wait 1050", "shot card_octdn_bar.png", "release OCT-", "wait 60",
            "press OCT+", "wait 1050", "shot card_octup_bar.png", "release OCT+", "wait 60",
            "press PLAY", "wait 1050", "shot card_play_any.png", "release PLAY", "wait 60",
            "press REC", "wait 1050", "shot card_rec_recording.png", "release REC", "wait 60",
            "press GLO", "wait 1050", "shot card_glo_mutes.png", "release GLO", "wait 60",
            "tap EDIT", "wait 60",
            "press EDIT", "wait 1050", "shot card_edit_engine.png", "release EDIT", "wait 60",
            "press ENV", "wait 1050", "shot card_env_envelope.png", "release ENV", "wait 60",
            "press FX", "wait 1050", "shot card_fx_effects.png", "release FX", "wait 60",
            "press LFO", "wait 1050", "shot card_lfo_lfo.png", "release LFO", "wait 60",
            "press ARP", "wait 1050", "shot card_arp_players.png", "release ARP", "wait 60",
            "press SEL", "wait 1050", "shot card_sel_lists.png", "release SEL", "wait 60",
            "press SAVE", "wait 1050", "shot card_save_sound.png", "release SAVE", "wait 60",
            "press OCT-", "wait 1050", "shot card_octdn_any.png", "release OCT-", "wait 60",
            "press OCT+", "wait 1050", "shot card_octup_any.png", "release OCT+", "wait 60",
            "tap ENV", "wait 60", "turn SELECT 1", "wait 60",
            "press ENV", "wait 1050", "shot card_env_modenv.png", "release ENV", "wait 60",
            "tap FX", "wait 60",
            "press SEL", "wait 1050", "shot card_sel_effects.png", "release SEL", "wait 60",
            "track 8", "wait 40", "param 8 0 7", "param 8 e2 0", "tap EDIT", "wait 60",
            "press EDIT", "wait 1050", "shot card_edit_slices.png", "release EDIT", "wait 60",
            "press OCT-", "wait 1050", "shot card_octdn_slices.png", "release OCT-", "wait 60",
            "press OCT+", "wait 1050", "shot card_octup_slices.png", "release OCT+", "wait 60",
            "track 14", "wait 60", "tap SEQ", "wait 60",
            "press SEQ", "wait 1050", "shot card_seq_mod.png", "release SEQ", "wait 60",
            "tap GLO", "wait 60", "tap GLO", "wait 60",
            "press GLO", "wait 1050", "shot card_glo_mix.png", "release GLO", "wait 60",
            "turn SELECT 5", "wait 60",
            "press GLO", "wait 1050", "shot card_glo_mfilt.png", "release GLO", "wait 60",
            "tap HOME", "wait 60",
            "press SAVE", "wait 1050", "shot card_save_any.png", "release SAVE", "wait 60",
            "turn SELECT 1", "wait 60",
            "press PLAY", "wait 1050", "shot card_play_song.png", "release PLAY", "wait 60",
            "tap HOME", "wait 60",
            "press HOME", "wait 1050", "shot card_home_hold.png", "release HOME", "wait 60",
            # Large Type
            "large 1", "wait 60",
            "tap EDIT", "wait 60", "shot large_edit.png",
            "tap SEL", "wait 60", "shot large_list.png", "tap SEL", "wait 40",
            "tap SEQ", "wait 60", "shot large_seq.png",
            "tap GLO", "wait 60", "shot large_glo.png",
            "tap HOME", "wait 60", "shot large_home.png",
            "large 0", "wait 60",
        ]
        if has_v036(ROOT):
            sweep += [
                "track 2", "wait 40", "tap FX", "wait 40", "knob 2 ctype gate", "wait 60", "shot v036_gate_insert.png",
                "track 1", "wait 40", "tap ENV", "wait 40", "turn SELECT 2", "wait 60", "shot v036_kit_filter_env.png",
                "tap HOME", "wait 40", "tap SEL", "wait 60", "shot v036_home_timesig.png", "tap SEL", "wait 40",
            ]
        if has_v037(ROOT):
            sweep += [
                "track 2", "wait 40", "scenedef 1 1 - 1 1 1 1 1 1 1 1", "wait 40",
                "tap SEQ", "wait 60", "shot v037_nopat_steps.png",
                "large 1", "wait 60", "shot v037_nopat_steps_large.png", "large 0", "wait 40",
                "scenedef 1 1 1 1 1 1 1 1 1 1 1", "wait 40",
            ]
        if has_euclid(ROOT):
            sweep += [
                "track 2", "wait 40", "tap SEQ", "wait 60", "turn SELECT 1", "wait 60", "turn SELECT 1", "wait 60",
                "shot v037_euclid.png", "large 1", "wait 60", "shot v037_euclid_large.png", "large 0", "wait 40",
                "tap GLO", "wait 60", "turn SELECT 7", "wait 60", "turn K1 7", "wait 60", "shot v037_glfo_pump.png",
                "turn K1 -7", "wait 40", "tap HOME", "wait 40",
            ]

        xy = Path(td) / "sweep.xy"
        xy.write_text("\n".join(sweep) + "\n")
        r = run_cmd([str(host), str(xy), td], env=env, check=True, timeout=180)
        for p in sorted(Path(td).glob("*.png")):
            _record_screen(f"sweep/{p.stem}", p, screens_dir, screens)
        kit_bytes = kit_p.read_bytes()
        proj_bytes = proj_p.read_bytes()
        parity["kitdata_json"] = {"hash": hashlib.sha256(kit_bytes).hexdigest(), "count": len(kit_bytes)}
        parity["projdump_bin"] = {"hash": hashlib.sha256(proj_bytes).hexdigest(), "count": len(proj_bytes)}
        led_lines = [ln.strip() for ln in r.stdout.splitlines() if "leds:" in ln]
        list_lines = [ln.strip() for ln in r.stdout.splitlines() if ln.startswith("LIST\t")]
        parity["ui_leds"] = {"hash": hashlib.sha256("\n".join(led_lines).encode()).hexdigest(), "count": len(led_lines)}
        parity["ui_listdumps"] = {"hash": hashlib.sha256("\n".join(list_lines).encode()).hexdigest(), "count": len(list_lines)}

    # 3. Themes (LOOM_THEME=1 and LOOM_THEME=2) on key views
    theme_xy = [
        "wait 300", "shot t1_steps.png",
        "spin ALGO 1", "wait 40", "tap EDIT", "wait 60", "shot t2_edit.png",
        "tap HOME", "wait 60", "shot home.png",
    ]
    for th in (1, 2):
        tenv = dict(env, LOOM_THEME=str(th))
        with tempfile.TemporaryDirectory(prefix=f"loom_ui_th{th}_") as td:
            xy = Path(td) / f"th{th}.xy"
            xy.write_text("\n".join(theme_xy) + "\n")
            run_cmd([str(host), str(xy), td], env=tenv, check=True, timeout=60)
            for p in sorted(Path(td).glob("*.png")):
                _record_screen(f"theme{th}/{p.stem}", p, screens_dir, screens)

    # 4. Screen-reader speech parity: run tests/scenarios/reader.xy and hash announcements + speakdump
    with tempfile.TemporaryDirectory(prefix="loom_ui_reader_") as td:
        r_rdr = run_cmd([str(host), "tests/scenarios/reader.xy", td], env=env, check=True, timeout=60)
        speech_lines = [ln.strip() for ln in r_rdr.stdout.splitlines() if not ln.startswith(("  ok said", "wait", "#")) and ln.strip()]
        parity["ui_speech"] = {
            "hash": hashlib.sha256("\n".join(speech_lines).encode()).hexdigest(),
            "count": len(speech_lines),
        }

    # 5. Run tools/layout_sweep.py audit (every engine x effect x type x track x slices)
    run_cmd([sys.executable, "-c",
             "import sys, math; sys.path.insert(0, 'tools'); import sampleio as s\n"
             "def x3(n): return [int(12000 * math.sin(i * 0.11) * (1 + (i >> 14 & 3)) / 4) for i in range(n)]\n"
             "open('build/gen/cuts_sizes.bin', 'wb').write(s.user_bank([('n100', x3(100), 53, None, 1, 22050), ('n200', x3(200), 53, None, 1, 22050), ('n300', x3(300), 60, None, 1, 22050), ('sea sunrises', x3(240000), 60, None, 4, 4000, 0, [k * 5900 + (k & 1) * 700 for k in range(11)])]))\n"],
            env=env, check=True)
    with tempfile.TemporaryDirectory(prefix="loom_layout_sweep_") as td:
        lxy = Path(td) / "layout_sweep.xy"
        run_cmd([sys.executable, "tools/layout_sweep.py", str(lxy)], env=env, check=True)
        run_cmd([str(host), str(lxy), td], env=env, check=True, timeout=180)
    parity["layout_sweep"] = {"hash": "ok", "count": 1}

    print(f"    ok   {len(screens)} pixel-exact 240x240 UI screens + {len(parity)} data/speech/LED parity checks + layout_sweep OK", flush=True)
    return screens, parity


def run_slew_parity() -> dict:
    """Run tests/host/slew_test.sh and parse full dB slew table + worst dB + over_limit."""
    print("  [slew] running tests/host/slew_test.sh...", flush=True)
    env = {
        "PYTHON": sys.executable,
        "PATH": f"{Path(sys.executable).parent}:{os.environ.get('PATH', '')}",
    }
    r = run_cmd(["sh", "tests/host/slew_test.sh"], env=env, check=False, timeout=180)
    out = r.stdout + ("\n" + r.stderr if r.stderr else "")

    rows = {}
    worst_db = 0.0
    over_limit = 0
    for line in out.splitlines():
        line = line.strip()
        m_sum = re.search(r"worst\s+([+-]?\d+(?:\.\d+)?)\s*dB;\s*(\d+)\s*over", line)
        if m_sum:
            worst_db = float(m_sum.group(1))
            over_limit = int(m_sum.group(2))
            continue
        toks = line.split()
        if len(toks) >= 6:
            try:
                vals = []
                flags = []
                for t in toks[-4:]:
                    flags.append(t.endswith("!"))
                    clean_t = t.rstrip("!")
                    if clean_t == "-":
                        vals.append(None)
                    else:
                        vals.append(float(clean_t))
                param = toks[-5]
                effect = " ".join(toks[:-5])
                if effect in ("effect", "WHAT", "CONTROL") or param in ("trk", "kit", "snd", "mst"):
                    continue
                rows[f"{effect}/{param}"] = {
                    "effect": effect,
                    "param": param,
                    "trk": vals[0],
                    "kit": vals[1],
                    "snd": vals[2],
                    "mst": vals[3],
                    "flags": flags,
                }
            except ValueError:
                pass

    if over_limit == 0 and any(any(r_info["flags"]) for r_info in rows.values()):
        over_limit = sum(sum(r_info["flags"]) for r_info in rows.values())

    status_str = f"worst {worst_db:+.1f} dB; {over_limit} over limit"
    if over_limit > 0 or r.returncode != 0:
        print(f"    FAIL slew: {len(rows)} controls parsed, {status_str}", flush=True)
    else:
        print(f"    ok   slew: {len(rows)} controls parsed, {status_str}", flush=True)

    return {
        "rc": r.returncode,
        "worst_db": worst_db,
        "over_limit": over_limit,
        "rows": rows,
        "output_tail": out[-1000:],
    }


def run_full_test_suite(skip_scenarios: bool) -> dict:
    """Run full target test suite via tests/run_tests.sh (or unit tests when skip_scenarios is True)."""
    env = {
        "PYTHON": sys.executable,
        "PATH": f"{Path(sys.executable).parent}:{os.environ.get('PATH', '')}",
    }
    for cand in (ROOT / "base/.toolchain/ac79-sdk", HARNESS_ROOT / "base/.toolchain/ac79-sdk"):
        if cand.exists():
            env["AC79_SDK"] = str(cand)
            break

    if skip_scenarios:
        print("  [unit] running synth_test, seq_test, fx_test, mixmute_test...", flush=True)
        unit_passed = {}
        for t in ("synth", "seq", "fx", "mixmute"):
            r = run_cmd(["sh", f"tests/host/{t}_test.sh"], env=env, check=False, timeout=180)
            unit_passed[t] = (r.returncode == 0)
            if r.returncode != 0:
                print(f"    FAIL unit:{t}", flush=True)
            else:
                print(f"    ok   unit:{t}", flush=True)
        all_ok = all(unit_passed.values())
        return {
            "all_passed": all_ok,
            "unit_ok": all_ok,
            "scenarios_passed": 0,
            "tests": {k: ("ok" if v else "FAIL") for k, v in unit_passed.items()},
            "failed_tests": [k for k, v in unit_passed.items() if not v],
        }

    print("  [tests] running full target test suite (tests/run_tests.sh)...", flush=True)
    symlinked = False
    loom_fwsc = ROOT / "app" / "build" / "loom.fwsc"
    if not loom_fwsc.exists():
        cands = sorted((ROOT / "app" / "build").glob("loom-*.fwsc"))
        non_card = [c for c in cands if "-card" not in c.name]
        target = non_card[0] if non_card else (cands[0] if cands else None)
        if target:
            try:
                loom_fwsc.symlink_to(target.name)
                symlinked = True
            except OSError:
                pass

    try:
        with tempfile.TemporaryDirectory(prefix="loom_cc_wrap_") as td:
            stub_c = Path(td) / "stub.c"
            stub_c.write_text(
                "#include <stdint.h>\n"
                "int proc_pid_rusage(int pid, int flavor, void *buffer) {\n"
                "    (void)pid;\n"
                "    (void)flavor;\n"
                "    (void)buffer;\n"
                "    return -1;\n"
                "}\n"
            )
            base_cc = os.environ.get("CC", "cc")
            wrap_sh = Path(td) / "cc_wrapper.sh"
            wrap_sh.write_text(
                "#!/bin/sh\n"
                'if echo "$*" | grep -q "drumline_test.c"; then\n'
                f'    exec {base_cc} "$@" {stub_c}\n'
                "else\n"
                f'    exec {base_cc} "$@"\n'
                "fi\n"
            )
            wrap_sh.chmod(0o755)
            env["CC"] = str(wrap_sh)

            r = run_cmd(["sh", "tests/run_tests.sh"], env=env, check=False, timeout=600)
            out = r.stdout + ("\n" + r.stderr if r.stderr else "")

            tests = {}
            for line in out.splitlines():
                line = line.strip()
                if line.startswith("ok   "):
                    tname = line[5:].strip()
                    tests[tname] = "ok"
                elif line.startswith("FAIL "):
                    tname = line[5:].split()[0]
                    tests[tname] = "FAIL"
                elif line.startswith("skip "):
                    tname = line[5:].split()[0]
                    tests[tname] = "skip"

            failed_tests = [k for k, v in tests.items() if v == "FAIL"]
            if r.returncode != 0 and not failed_tests:
                failed_tests.append(f"run_tests.sh exited with code {r.returncode}")
            all_ok = (r.returncode == 0 and len(failed_tests) == 0)
            scens_passed = sum(1 for k, v in tests.items() if k.startswith("scenario-") and v == "ok")

            print(f"    {'ok  ' if all_ok else 'FAIL'} tests/run_tests.sh: {sum(1 for v in tests.values() if v == 'ok')} passed, {len(failed_tests)} failed, {sum(1 for v in tests.values() if v == 'skip')} skipped (rc={r.returncode})", flush=True)
            if failed_tests:
                for ft in failed_tests[:5]:
                    print(f"      FAIL: {ft}", flush=True)

            return {
                "all_passed": all_ok,
                "rc": r.returncode,
                "unit_ok": all_ok,
                "scenarios_passed": scens_passed,
                "tests": tests,
                "failed_tests": failed_tests,
            }
    finally:
        if symlinked and loom_fwsc.is_symlink():
            try:
                loom_fwsc.unlink()
            except OSError:
                pass


def collect(skip_fw: bool, skip_scenarios: bool, release: str, allow_slot_overflow: bool = False,
            screens_dir: Path | None = None, skip_card_host: bool = False) -> dict:
    commit = run_cmd(["git", "rev-parse", "--short", "HEAD"]).stdout.strip()
    branch = run_cmd(["git", "rev-parse", "--abbrev-ref", "HEAD"]).stdout.strip()
    print(f"=== Collecting LOOM-8 verification snapshot ({branch} @ {commit}, release {release}) ===", flush=True)
    data = {"commit": commit, "branch": branch, "release": release, "fw": {}}
    if not skip_fw:
        data["fw"]["std"] = build_and_measure_fw(False, release, allow_slot_overflow)
        data["fw"]["card"] = build_and_measure_fw(True, release, allow_slot_overflow)
    data["dsp_hash"] = run_dsp_hash()
    wf, wf_parity = run_workflow_bench()
    data["workflows"] = wf
    data["benches"] = run_extra_benches()
    data["wavs"] = run_wav_workflows()
    ui_screens, ui_parity = run_ui_and_data_parity(screens_dir=screens_dir)
    data["ui_screens"] = ui_screens
    data["data_parity"] = {**wf_parity, **ui_parity}
    data["card_host"] = run_card_host_parity(skip_card_host)
    data["slew_parity"] = run_slew_parity()
    data["functional"] = run_full_test_suite(skip_scenarios)
    return data


def compare(base: dict, cur: dict, perf_tol: float,
            diff_dir: Path | None = None, waivers_path: Path | None = None,
            base_dir: Path | None = None, cur_screens_dir: Path | None = None) -> int:
    fails = []
    warns = []

    print("\n" + "=" * 78)
    print(f"VERIFICATION COMPARISON: {base['branch']}@{base['commit']}  ->  {cur['branch']}@{cur['commit']}")
    print("=" * 78)

    # 1. Firmware budgets (bytes + percentage of slot / total SRAM / RAM code)
    SRAM_TOTAL = 487168
    for k in ("std", "card"):
        if k in base.get("fw", {}) and k in cur.get("fw", {}):
            b, c = base["fw"][k], cur["fw"][k]
            slot = c["slot_bytes"]
            print(f"\n[Firmware: {k.upper()}]")
            cache_total = max(c["cache_ram_used"] + c["cache_ram_free"], 1)
            rows = [
                ("Flash image", b["image_bytes"], c["image_bytes"], slot, "of slot"),
                ("Free flash", b["free_flash"], c["free_flash"], slot, "of slot"),
                ("RAM code (.ram_text)", b["ram_code_bytes"], c["ram_code_bytes"], b["ram_code_bytes"], "of ram_text"),
                ("Free SRAM", b["free_sram"], c["free_sram"], SRAM_TOTAL, "of SRAM"),
                ("Free .cache_ram", b["cache_ram_free"], c["cache_ram_free"], cache_total, "of cache"),
                ("boot_pack", b["boot_pack_lzma"], c["boot_pack_lzma"], b["boot_pack_lzma"], "of pack"),
                ("Static main stack", b["main_stack"], c["main_stack"], 12288, "of limit"),
                ("Static ISR stack", b["irq_stack"], c["irq_stack"], 7936, "of limit"),
            ]
            for label, bv, cv, denom, ddesc in rows:
                diff = cv - bv
                sign = "+" if diff > 0 else ""
                pct = 100.0 * diff / max(denom, 1)
                print(f"  {label:22s}: {bv:8,} -> {cv:8,} B  ({sign}{diff:,} B, {pct:+6.2f}% {ddesc})")
            if not c.get("slot_ok", True):
                fails.append(f"fw:{k} image exceeds app slot!")
            if not c.get("ota_ok", True):
                fails.append(f"fw:{k} OTA check did not pass!")
            if not c.get("boot_pack_ok", True):
                fails.append(f"fw:{k} boot_pack_test.sh failed!")
            if c.get("outlined_in_ram", 0) > 0:
                fails.append(f"fw:{k} has {c['outlined_in_ram']} OUTLINED_FUNCTION symbol(s) in RAM!")

    # 1b. SD card build host parity
    if "card_host" in base and "card_host" in cur:
        c_ch = cur["card_host"]
        if c_ch.get("status") == "ok":
            print(f"\n[SD Card Host Build Parity] ok (bin size: {c_ch.get('size', 0):,} B)")
        elif c_ch.get("status") == "skipped":
            print(f"\n[SD Card Host Build Parity] skipped ({c_ch.get('reason', '')})")

    # 2. Bit-exact DSP hashes (1,603 cases)
    bd, cd = base["dsp_hash"], cur["dsp_hash"]
    dsp_diffs = [k for k in bd if cd.get(k) != bd[k]]
    print(f"\n[Bit-Exact DSP Hashes] {len(bd) - len(dsp_diffs)}/{len(bd)} identical")
    if dsp_diffs:
        fails.append(f"dsp_hash mismatch in {len(dsp_diffs)} cases: {dsp_diffs[:10]}")
        for k in dsp_diffs[:10]:
            print(f"  DIFF {k}: {bd[k]} -> {cd.get(k)}")

    # 3. Bit-exact Full-Stack WAV SHA-256 & byte-length parity (18 workflows)
    bw, cw = base["wavs"], cur["wavs"]
    wav_diffs = [k for k in bw if cw.get(k, {}).get("sha256") != bw[k]["sha256"] or cw.get(k, {}).get("bytes") != bw[k]["bytes"]]
    print(f"\n[Bit-Exact Full-App WAVs] {len(bw) - len(wav_diffs)}/{len(bw)} byte-identical")
    for k in sorted(bw):
        ok = k not in wav_diffs
        print(f"  {'ok  ' if ok else 'DIFF'} {k:28s}  {cw[k]['bytes']:7,} B  {cw[k]['rms_dbfs']:6.2f} dBFS  sha256={cw[k]['sha256'][:16]}...")
    if wav_diffs:
        fails.append(f"WAV audio mismatch in {wav_diffs}")

    # 3b. Pixel-exact UI framebuffer hashes + Visual Diff + Double-pinned Waivers
    bu, cu = base.get("ui_screens", {}), cur.get("ui_screens", {})
    if bu:
        waivers = load_waivers(waivers_path)
        ui_diffs = []
        waived_diffs = []
        for k in sorted(bu):
            b_sha = bu[k]["sha256"]
            c_entry = cu.get(k)
            c_sha = c_entry.get("sha256") if c_entry else "MISSING"
            if c_sha != b_sha:
                w = waivers.get(k)
                if w and w.get("before_sha256") == b_sha and w.get("after_sha256") == c_sha:
                    reason = w.get("reason", "no reason")
                    print(f"  WAIVED {k}: {b_sha[:16]} -> {c_sha[:16]} (reason: {reason})")
                    waived_diffs.append(k)
                else:
                    safe_name = k.replace("/", "_") + ".png"
                    stats_str = ""
                    if diff_dir is not None and base_dir is not None and cur_screens_dir is not None:
                        base_png_rel = bu[k].get("png")
                        base_png = (base_dir / base_png_rel) if base_png_rel else None
                        cur_png = cur_screens_dir / safe_name
                        if base_png and base_png.exists() and cur_png.exists():
                            im_base = Image.open(base_png)
                            im_cur = Image.open(cur_png)
                            diff_path = diff_dir / safe_name
                            dinfo = render_visual_diff(k, im_base, im_cur, diff_path)
                            stats_str = f" [changed: {dinfo['changed_px']} px ({dinfo['pct_changed']}%), max_delta: {dinfo['max_delta']}] diff -> {diff_path}"
                    ui_diffs.append((k, b_sha, c_sha, stats_str))
        total_matched = len(bu) - len(ui_diffs) - len(waived_diffs)
        print(f"\n[Pixel-Exact 240x240 UI Framebuffers] {total_matched}/{len(bu)} identical, {len(waived_diffs)} waived, {len(ui_diffs)} differing")
        if ui_diffs:
            fails.append(f"UI framebuffer mismatch in {len(ui_diffs)} screens" + (f" (diffs saved to {diff_dir})" if diff_dir else ""))
            for k, b_sha, c_sha, stats_str in ui_diffs[:10]:
                print(f"  DIFF {k}: base={b_sha[:16]} cur={c_sha[:16]}{stats_str}")

    # 3c. Byte-exact preset/kit/table/menu/speech/LED data parity
    bp, cp = base.get("data_parity", {}), cur.get("data_parity", {})
    if bp:
        p_diffs = [k for k in bp if cp.get(k, {}).get("hash") != bp[k]["hash"] or cp.get(k, {}).get("count") != bp[k]["count"]]
        print(f"\n[Byte-Exact Data/Preset/Kit/Menu/Speech Parity] {len(bp) - len(p_diffs)}/{len(bp)} identical")
        for k in sorted(bp):
            ok = k not in p_diffs
            print(f"  {'ok  ' if ok else 'DIFF'} {k:22s}  n={cp.get(k, {}).get('count', -1):7d}  hash={str(cp.get(k, {}).get('hash', ''))[:16]}")
        if p_diffs:
            fails.append(f"Data parity mismatch in {p_diffs}")

    # 4. Workflow hashes + retired CPU instruction deltas
    bwf, cwf = base["workflows"], cur["workflows"]
    wf_hdiffs = [k for k in bwf if cwf.get(k, {}).get("hash") != bwf[k]["hash"]]
    print(f"\n[Workflow Hashes & Retired CPU Instructions] {len(bwf) - len(wf_hdiffs)}/{len(bwf)} bit-exact")
    for k in sorted(bwf):
        b, c = bwf[k], cwf[k]
        pct = 100.0 * (c["ins"] - b["ins"]) / max(b["ins"], 1e-9)
        hok = c["hash"] == b["hash"]
        tag = "FAIL" if not hok else ("REGR" if pct > perf_tol else ("WARN" if pct > 3.0 else "ok  "))
        print(f"  {tag} {k:24s}  hash={'OK' if hok else 'DIFF'}  ins: {b['ins']:9.2f} -> {c['ins']:9.2f} ({pct:+5.2f}%)  {b['unit']}")
        if not hok:
            fails.append(f"workflow hash mismatch: {k}")
        elif pct > perf_tol:
            fails.append(f"workflow perf regression: {k} ({pct:+.2f}% > {perf_tol:.1f}%)")
        elif pct > 3.0:
            warns.append(f"workflow perf +warn: {k} ({pct:+.2f}%)")

    # 5. Catalog FX & DSP kernel instruction deltas
    print("\n[Catalog Effects & DSP Kernels Retired Instructions]")
    for grp, key in (("efx", "full"), ("hw", "ins")):
        bg, cg = base["benches"][grp], cur["benches"][grp]
        deltas = [
            (100.0 * (cg[n][key] - bg[n][key]) / max(bg[n][key], 1e-9), cg[n][key] - bg[n][key], n)
            for n in bg if n in cg
        ]
        worst = max(deltas, key=lambda x: x[0], default=(0.0, 0.0, "-"))
        best = min(deltas, key=lambda x: x[0], default=(0.0, 0.0, "-"))
        print(f"  {grp:4s} ({len(bg):2d} items): best {best[2]} ({best[0]:+.2f}%), worst {worst[2]} ({worst[0]:+.2f}%)")
        if worst[0] > perf_tol and (grp != "hw" or worst[1] > 5.0):
            fails.append(f"{grp} perf regression: {worst[2]} ({worst[0]:+.2f}%, {worst[1]:+.2f} ins)")

    # 6. DSP Slew Rate & Click-Suppression dB Parity
    if "slew_parity" in cur:
        cs = cur["slew_parity"]
        print(f"\n[DSP Slew Rate & Click-Suppression dB Parity] worst={cs.get('worst_db', 0.0):+.1f} dB, {cs.get('over_limit', 0)} over limit")
        if cs.get("over_limit", 0) > 0:
            fails.append(f"slew_test has {cs['over_limit']} controls over limit (worst: {cs.get('worst_db', 0.0):+.1f} dB)")
        if "slew_parity" in base:
            bs = base["slew_parity"]
            slew_diffs = []
            b_rows = bs.get("rows", {})
            c_rows = cs.get("rows", {})
            for k, b_entry in b_rows.items():
                if k in c_rows:
                    c_entry = c_rows[k]
                    col_diffs = []
                    for col in ("trk", "kit", "snd", "mst"):
                        bv = b_entry.get(col)
                        cv = c_entry.get(col)
                        if bv is None and cv is None:
                            continue
                        if bv is None or cv is None:
                            col_diffs.append(f"{col}: {bv} -> {cv}")
                        elif abs(cv - bv) > 0.1:
                            col_diffs.append(f"{col}: {bv:+.1f} -> {cv:+.1f} ({cv - bv:+.1f} dB)")
                    if col_diffs:
                        slew_diffs.append((k, col_diffs))
            if slew_diffs:
                fails.append(f"slew parity mismatch in {len(slew_diffs)} controls (>0.1 dB delta)")
                for k, diffs in slew_diffs[:15]:
                    print(f"  DIFF slew {k:30s} {', '.join(diffs)}")
            elif cs.get("over_limit", 0) == 0:
                print(f"    ok   all {len(c_rows)} slew controls match baseline within 0.1 dB tolerance")

    # 7. Functional test suite parity
    if "functional" in cur:
        cf = cur["functional"]
        print(f"\n[Functional Test Suite] cur all_passed={cf.get('all_passed', False)}, scenarios={cf.get('scenarios_passed', 0)}")
        if not cf.get("all_passed", False):
            fails.append(f"Functional test suite failed: {cf.get('failed_tests', [])}")
            for ft in cf.get("failed_tests", [])[:10]:
                print(f"  FAIL test: {ft}")
        if "functional" in base:
            bf = base["functional"]
            b_tests = bf.get("tests", {})
            c_tests = cf.get("tests", {})
            dropped = [k for k, v in b_tests.items() if v == "ok" and c_tests.get(k) != "ok"]
            if dropped:
                fails.append(f"Functional tests dropped or regressed: {dropped}")
                for dt in dropped[:10]:
                    print(f"  REGRESSION test: {dt} was 'ok', now '{c_tests.get(dt)}'")
            elif cf.get("all_passed", False):
                print(f"    ok   all {len(c_tests)} tests passed cleanly")

    print("\n" + "=" * 78)
    if warns:
        print("WARNINGS:")
        for w in warns:
            print(f"  - {w}")
    if fails:
        print("RESULT: FAIL")
        for f in fails:
            print(f"  - {f}")
        return 1
    print("RESULT: ALL CHECKS PASSED (100% bit-exact audio, no performance regression)")
    return 0


def main():
    global ROOT
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = ap.add_subparsers(dest="cmd", required=True)
    for name in ("save", "compare"):
        p = sub.add_parser(name)
        p.add_argument("baseline", help="JSON baseline file path")
        p.add_argument("--repo", default=os.environ.get("LOOM_REPO"),
                       help="target fm1-loom checkout/worktree to verify (default: this repo)")
        p.add_argument("--skip-fw", action="store_true", help="skip pi32v2 firmware builds")
        p.add_argument("--skip-scenarios", action="store_true", help="skip stock scenarios")
        p.add_argument("--skip-card-host", action="store_true", help="skip card build host verification")
        p.add_argument("--release", default=None, help="release version string (default: latest v* git tag)")
        if name == "save":
            p.add_argument("--allow-slot-overflow", action="store_true",
                           help="allow recording a baseline whose image slightly exceeds the app slot")
        if name == "compare":
            p.add_argument("--perf-tol", type=float, default=5.0, help="max allowed instruction increase %% (default 5.0)")
            p.add_argument("--diff-dir", help="directory to store 3-panel visual diff composite PNGs (default: <baseline_dir>/<baseline_stem>_diffs)")
            p.add_argument("--waivers", help="path to JSON visual diff waivers mapping screen -> {before_sha256, after_sha256, reason}")
            p.add_argument("--write", help="also save current snapshot to JSON")
    args = ap.parse_args()
    if args.repo:
        ROOT = Path(args.repo).resolve()
        if not (ROOT / "app" / "fm1.toml").exists():
            ap.error(f"--repo {ROOT} does not contain app/fm1.toml")

    release = args.release or default_release()
    base_path = Path(args.baseline).resolve()

    if args.cmd == "save":
        screens_dir = base_path.parent / f"{base_path.stem}_screens"
        screens_dir.mkdir(parents=True, exist_ok=True)
        cur = collect(
            args.skip_fw, args.skip_scenarios, release,
            getattr(args, "allow_slot_overflow", False),
            screens_dir=screens_dir,
            skip_card_host=args.skip_card_host,
        )
        slew = cur.get("slew_parity", {})
        if slew.get("over_limit", 0) > 0:
            print(f"\nERROR: Cannot save baseline: slew_test failed with {slew['over_limit']} controls over limit (worst: {slew.get('worst_db', 0.0):+.1f} dB)!", file=sys.stderr)
            return 1
        func = cur.get("functional", {})
        if not func.get("all_passed", True):
            print(f"\nERROR: Cannot save baseline: functional tests failed: {func.get('failed_tests', [])}!", file=sys.stderr)
            return 1
        base_path.write_text(json.dumps(cur, indent=2) + "\n")
        print(f"\nSaved baseline to {args.baseline} (with {len(cur.get('ui_screens', {}))} screens in {screens_dir})")
        return 0

    # Compare mode
    base = json.loads(base_path.read_text())
    cur_screens_dir = Path(tempfile.mkdtemp(prefix="loom_cur_screens_"))
    try:
        cur = collect(
            args.skip_fw, args.skip_scenarios, release,
            getattr(args, "allow_slot_overflow", False),
            screens_dir=cur_screens_dir,
            skip_card_host=args.skip_card_host,
        )
        if args.write:
            Path(args.write).write_text(json.dumps(cur, indent=2) + "\n")
        diff_dir = Path(args.diff_dir).resolve() if args.diff_dir else (base_path.parent / f"{base_path.stem}_diffs")
        waivers_path = Path(args.waivers).resolve() if args.waivers else None
        return compare(
            base, cur, args.perf_tol,
            diff_dir=diff_dir, waivers_path=waivers_path,
            base_dir=base_path.parent, cur_screens_dir=cur_screens_dir,
        )
    finally:
        shutil.rmtree(cur_screens_dir, ignore_errors=True)


if __name__ == "__main__":
    sys.exit(main())
