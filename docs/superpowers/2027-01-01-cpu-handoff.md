# A faster sound: handoff (2027-01-01)

For the next agent. The aim was a lower CPU load with the same sound to the bit, from `main` 0.47 (`284d9db2`), for at most
10 KB of flash, better 5. It is merged into `loom-control`, and upstream since v0.48 (last section).

## What it gives

On an FM-1, Standard, all 12 songs with the guards off so that both builds do the same work, in points of the whole time
(100 = all of a block's time), USB audio being recorded:

| Songs | `main` | now | |
| --- | --- | --- | --- |
| the three dense ones (`stress`, `stress_new`, `stress_lace`) | 67.3 | 43.5 | −23.8 points, −35 % |
| the nine of the panel (every engine, effect and kit) | 57.6 | 40.3 | −17.3 points, −30 % |
| the three dense ones, no USB audio | 62.0 | 40.4 | −21.5 points, −35 % |

- **The worst block** of `stress` went from 103 to 91, of `stress_new` from 107 to 87, of `panel_plate` from 103 to 84. Above 100
  the sound can break up.
- **Voices that are no longer cut**, guards on, 3 runs: `pack_overload`'s first song made `main` go down to 8 voices and lose
  audio 3 times; now all 16 voices stay, nothing is lost. Its second song adds load step by step: `main` gives way at step 6,
  now at step 10.
- **An engine alone** (chords and fast notes on one track): 6 to 14 points less for each of the 13.
- **Flash: +1,660 B** Standard, **+2,116 B** SD Card. SRAM left: 4,208 and 3,368 B (`main`: 3,792 and 3,144). The second core's
  stack has 248 B less room (1,716 B never used).
- Two runs of one build differ by 0.02 to 0.05 points. Where the code happens to lie in the flash's cache is worth up to 0.3.

In `loom-control`, against itself before: the dense three 67.5 to 44.2 (−23.3 points, −35 %), the panel's nine 57.9 to 40.9
(−17.0, −29 %). Flash +3,188 B and +3,456 B, SRAM left 2,568 and 1,752 B. The overload songs give way as they do on `main`, before
and after.

How to work on it (methods, traps, what failed) is in the skill `optimize-firmware`; the tools are in
`tools/perf/cpu_lab/README.md`. This file has what is in the build, what its code depends on, and what is left.

## What is in it

| Area | What changed | Where |
| --- | --- | --- |
| Voices | A chunk of a voice (its filter, its gains, its sends) is made in one call, not in sub-blocks of 16; what the knobs give is worked out once a stretch, the filter's numbers only when something moved; an LFO or a mod envelope without a target costs next to nothing | `synth.c`: `voice_chunk`, `voice_knobs`, `flt_channel`, `bus_out`, `lfo_make` |
| Engines | Tartan, cane, lace, voile, jacquard, rayon, bellows, tulle, knit, samples and slices make a whole call at once. Tartan finds the edges of its waves first and runs plain loops between them | `synth.c` |
| Drums | Each model in passes over the samples (its noise, then its envelope), the kick past its click is its body alone, the 909's cymbals unpack each sample once, the kit's bus is touched only when it changes something | `drumline.c`, `d909.c` |
| Effects | Lush, the console reverbs, the delay, the chorus, the lofi, the phaser and the rumble run one job a pass, with what a pass needs in registers; the plate reads its words without a jump | `efx.c`, `fx.c` |
| Engine | The second core also adds the returns, converts half of the output and clears buffers beside the master. Memory for effects is looked for only when one needs another amount | `engine.c` |
| Sequencer | It asks what is due next and lets time run until then; throws, ramps and lanes are looked at only where there are any | `seq.c` |
| The CPU's own loop | `tools/loops.py` turns the sound's short loops into `rep`: no jump back, 6 cycles less a turn, no byte more | `app/fm1.toml` `asm_pass`, `base/tools/build.py` |
| RAM | What waits longest for the flash runs from RAM; what only a start or an update runs left it (2.3 KB) and is copied there when it runs | `tools/ram_far.py`, `base/device/ram_once.h` |

## Rules the new code depends on

- **A filter's numbers are kept from chunk to chunk** (`voice_t.fhz`). Whatever writes `cut_oct`, `fenv_oct`, `kq`, `kres` or
  `ftype` has to set `v->fhz = 0`, or the filter stays where it was.
- **A chunk in which nothing can move passes its parameters by** (`trk_t.live`). Anything new that moves a voice from chunk to
  chunk (a new modulation, a glide) has to set `live` for its track.
- **A loop's body in `rep` is 32 bytes at most** and has no branch or call. `LOOPS=list` prints which loops became one. Write
  a hot loop as `for (; n > 0; n--)`, a sample a turn: unrolling by hand makes it slower now. `tools/loops_check.py` walks
  through both forms and compares; run it on both images.
- **A name in `RAM_FAR` can not be inlined.** Never put a function of a few instructions there.
- **A gain is at rest when `glide_rests` says so, not when it equals its target** (`dsp/fx.h`; the master's: `glide1_done`). Sent to
  0.5 or more, it stops some 1.3e-5 short for good. Ask the same way wherever a glide has a shorter path for "there".
- **A send's line longer than what a call writes:** the chorus, the delay and lush read a whole call before they write it. If a
  line gets shorter or a call longer than 32 frames, look at the `_Static_assert`s and the comments beside them.
- **The plate's words are only what `pl_put` writes.** Memory that another mode used has to be cleared before the plate reads
  it. That holds today since another mode's size differs (a send) or any change of mode clears (a slot, the master).

- **`base/bsp` is untouched** (felucca-bsp at `9baba54e`). `base/device/ram_once.h` takes its functions whole into sections of
  their own. They run from a copy past the pool, so they may call nothing and name no address in the flash:
  `base/tools/ramcode.py` checks that on every build.

## In `loom-control`

The same work merged into the fork. Three things differ there (and `seq_same.sh` plays the chord pads too, against the fork's own
older sequencer):

- **Tartan's "notes" chord keeps its notes in `v->o[12..15]`,** where the new code keeps what its cached pitches were made from.
  With "notes" on, `tt_prep` therefore makes them anew each time (`c->ex[8] = -1.0f`).
- **The chord counts the calls in which its voices are held** (`tt_held`). `voice_pages` has to report a held voice even when
  nothing moved: it returns 2 for that, beside 1 for "something moved".
- **The user presets' names stay in the normal RAM** (`app/project.c`): the fork's cache RAM was 56 B too small for them.

It costs more flash there than on `main` (3.2 and 3.4 KB, Standard and SD Card, against 1.7 and 2.1): the fork had already made
the old versions of some of these functions smaller.

## How it was checked

Everything below is against `main` with fault 1 mended, the one sound that is meant to differ.

- **On this Mac:** 1,603 DSP cases, 19 workflows, 31 songs and 104 tours and scenarios the same to the bit, for every commit by
  itself (`tools/perf/same_sound.sh`), and both images build at each. Thousands of random voice sessions
  (`tools/perf/fuzz_voices/`). The sequencer
  against the old one over thousands of random songs, event by event (`tests/host/seq_same.sh`). `verify_opt.py`'s ASAN and
  UBSAN runs, screens, speech and sizes.
- **The compiled code:** each `rep` loop run in a model of the CPU, before and after (`tools/loops_check.py`).
- **Reviews** of each area by an agent that had not written it. The one of the effects ran 13,000 random sessions.
- **On the FM-1:** every track recorded digitally over USB and compared sample by sample (`cpu_lab/exact.py`). Of the 79
  tracks of the 12 songs, those that repeat when `main` plays them twice are the same here; the others (drift, random parts)
  differ from `main` by as much as `main` from itself.
  The deep run of `verify_hw.py` passes, no crash saved.
- **Not checked on an FM-1: the SD Card build.** It is built and tested on the Mac only, the sampler's new stack among it.

## Faults found in `main` on the way

Seen in the code or in the simulator, not on an FM-1. **1, 2, 3, 8 and the delay's part of 4 are fixed**, here and upstream
([fm1-loom 194](https://github.com/charlesvestal/fm1-loom/pull/194)), each with a test in `fx_test` that fails without it. The others are open.

1. A send's effect changed for another while it sounds. The old effect fades out for a block, but on the numbers of the new
   one. From lofi to lush, shimmer or lush S, and from phaser to lofi, the output becomes infinite and every voice is cut. From
   reverb to delay or phaser within 15 to 50 ms of picking the reverb, it reads and writes outside its memory. Other pairs
   bend the last 6 ms.
2. **Master FX wrote to a garbage address.** While something plays: Master FX on tape, lofi, chorus or juno, then a delay whose
   SMEAR is above 0. `master_room` (`fx.c`) took any memory for enough, `master_regrow` still had the small one, the delay's line
   had length 0, and `sap_run` ran over the delay's own state. In the simulator, a crash every time (`tests/scenarios/fxdelaynext.xy`).
   A player gets there with a delay with SMEAR as Master FX and a controller that jumps on CC 20 (channel 11) from juno to delay:
   the CC leaves SMEAR as it is, the panel puts it back to 0. Now it needs a line in the memory (`efx_delay_len(..) > 0`).
   The fixed version took 96 such jumps on an FM-1 with SMEAR at 78; the old one was never run through it there.
3. **A burst on a send.** From tape or juno straight to delay, the delay played whatever lies beside its memory for a block or more,
   and wrote a few words there. `fx_has` (`fx.c`) had the same test, and has the same fix.
4. `fx_set` writes the next effect's knobs at once. So a delay that faded out could lose its memory (delay to lofi at the default
   knobs: a click): fixed at the top of `fx_need`. Still open: an effect that is none of the send's own five fades out on the next
   one's knobs (53 of 324 pairs wrong by more than 2 % of the last block). To mend it, keep the running effect's values until the
   switch.
5. Two voices share a line when a track turns from lace or tulle to cane while a voice is being stolen (`voice_start` takes the
   slot that was kept for the other engine). Seen in random runs of the synth alone, never in the whole app.
6. `slot_awake` reads a slot's counters before its memory is cleared, after a project is loaded: a kit can play one stretch more
   or less. `!sl->clr &&` mends it. One step of 16 bits was the most that was seen.
7. An effect changed and changed back within two blocks comes back at full level. After `fx_regrow` the next turn of a knob starts
   the delay again once.
8. Juno read one sample past its memory now and then (`efx.c`, its read points: just below 0, adding 1024 rounds to 1024), once in
   several minutes of playing. Fixed: `& (EFX_INS_N - 1)` on both.
9. SD Card: a stereo sample whose slot is emptied in the middle of a chunk plays an uninitialized right side for the rest of it.

## Left to do

1. **Upstream has it all since v0.48:** the bug fixes ([fm1-loom 194](https://github.com/charlesvestal/fm1-loom/pull/194)), the
   base ([fm1-base 163](https://github.com/tidelands/fm1-base/pull/163)) and the speed ([fm1-loom 195](https://github.com/charlesvestal/fm1-loom/pull/195)).
   This fork has upstream's version of it. Where either side changes the sound's code, `same_sound.sh`, `seq_same.sh` and
   `fuzz_voices.sh` say in minutes whether it still sounds the same.
2. **The smaller faults above that are open:** 4's other effects, 5, 6, 7 and 9.
3. **The SD Card build on an FM-1,** above all the sampler (m-app): its stack was moved.
4. **Speed that was left out for its bytes,** to choose from: the last table of `2026-12-31-flash-ideas.md`. The best are the drums'
   first voice writing the kit's buffer (490 B, some 0.3 points) and the metal voice in passes (1,170 B, 0.9 for each one playing).
5. **The flash campaign**, from the same file.
