#!/usr/bin/env python3
# SPDX-License-Identifier: MPL-2.0
"""Grid with chords of five to eight notes, as tests/scenarios/gridwide.xy shot it: a step of eight shows the lower four
and the upper four together, each as long as it sounds, and a chord pad held in free play lights the notes it plays.
  tests/gridwide_check.py DIR"""
import sys
from PIL import Image, ImageChops

NOTES = (0, 38, 240, 186)       # the keys and the notes (under the track's name, over the path)


def main(d):
    pic = {n: Image.open(f"{d}/{n}.png").convert("RGB").crop(NOTES) for n in ("wide8", "low4", "high4", "pad", "hand", "none")}
    fails = []
    for name, a, b, same in (
        ("the eight notes, and the two halves over each other", pic["wide8"], ImageChops.lighter(pic["low4"], pic["high4"]), True),
        ("the two halves", pic["low4"], pic["high4"], False),
        ("a chord pad, and its notes by hand", pic["pad"], pic["hand"], True),
        ("a chord pad, and no key", pic["pad"], pic["none"], False),
    ):
        box = ImageChops.difference(a, b).getbbox()
        print(f"gridwide: {name}: {'the same' if not box else f'apart in {box}'}")
        if (not box) != same:
            fails.append(f"{name}: {f'apart in {box}' if box else 'the same'}")
    for f in fails:
        print("  FAIL", f)
    return 1 if fails else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1]))
