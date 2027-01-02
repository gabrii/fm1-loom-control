# Projects over SysEx: list, read and replace one

For whoever writes an app or a page that talks to LOOM-8. With these messages it lists the FM-1's projects, reads one, and
puts one into a slot. They work over USB-MIDI and over a computer's or phone's Bluetooth MIDI link, and nobody has to press
SEL. The firmware's side is [app/projio.c](../app/projio.c). The app's side, complete and short, is
[tests/host/loom_projects.py](../tests/host/loom_projects.py) (Python, no MIDI in it); its `App` class does everything this
page asks for.

What you can rely on:

- **A slot has its old project or the new one, never a mix**, whatever happens to the link, the power or the card.
- Reading works while the FM-1 plays. Replacing needs it stopped.
- You can replace only a project that you have just read: you send its *mark*. Keep the copy you read, because the FM-1 keeps
  none.
- The screen says which project was replaced. If it was the open one, it opens again at once.
- Presets, kits and samples can't be written this way. A backup of everything, and putting it back, is the backup page's.

## Frames

```
request   F0 7D 46 4C 2A  op        tag  arguments ..     sum F7
answer    F0 7D 46 4C 2A  op + 40h  tag  code  body ..    sum F7
```

- Every byte between `F0` and `F7` is 0 to 127.
- `tag`: a number of yours, 0 to 127. The answer repeats it. Take the next one for each new request; send the same bytes
  again for a retry. Ignore an answer with another tag or op than the one you wait for.
- `sum` makes the sum of everything from `op` to `sum` a multiple of 128.
- One request at a time: wait for the answer, or until the time is up. Over Bluetooth two GETs may be on their way
  ([Step by step](#step-by-step)). The FM-1 never sends one of these unasked.

**Numbers** are groups of 7 bits, the lowest first: u14 in two bytes, u21 in three, u35 in five (for 32-bit values).
**Data** is packed in groups of up to 7 bytes, each group after a byte with their top bits (bit 0: the first byte's). So n
bytes take n + ceil(n / 7), and a frame has at most D = 192 of them: 236 bytes as Bluetooth MIDI, one write at an MTU of 247.

**Check the length too.** A 7-bit sum misses a lost packet once in 128 times. A request of the wrong length gets FRAME; you
must ignore an answer of the wrong length, as if it was lost.

| op | | arguments, bytes | an OK answer, bytes from its code on |
|---|---|---|---|
| 0 | HELLO | 0 | 11 (more only in a later version) |
| 1 | STAT | 1 | 68 |
| 2 | GET | 6 | 1 + the packed data |
| 3 | BEGIN | 62 | 5 |
| 4 | DATA | 4 + the packed data | 4 |
| 5 | END | 2 | 7 |
| 6 | DROP | 1 | 1 |

An answer with the code ORDER or CRC has 4 bytes, one with any other code 1.

## A project

A project is 8 parts, in this order. An empty one has the length 0 and the CRC 0.

| part | | bytes, at most |
|---|---|---|
| 0 | the settings: tempo, tracks, scenes | 3,840 |
| 1 to 6 | the patterns, packed | 3,840 each |
| 7 | LOOM-8 SD: the names of its samples' files. The standard edition: always empty | 9,896 |

They are the objects as they are stored, and as a `.loom8` backup has them. You never need to look inside or change them. CRC is
zlib's CRC-32 (`123456789` gives `CBF43926`).

If you do want to show something, part 0 begins (little-endian) with the magic `384D4F4C` (u32) and the format (u32); the
tempo x 10 is at 20 (u16), the number of scenes at 40 (u8). STAT tells all of these. Projects have no names, only slots.

### The mark

The mark tells two saved projects apart. You need it to know what an answer's mark should be:

1. An empty slot's is 0.
2. In a copy of part 0, clear the bytes 25, 26, 27, 29, 33, 36, 37, 38, 39 and 41; keep only the bits `0F` of byte 32, `03`
   of 34 and `78` of 35. (They are that FM-1's own: its theme, lights, clock, save count and slot.)
3. Take the CRC-32 of the copy. Go on with it over the CRC-32 of each part from 1 to 7, as 4 bytes, the lowest first (an
   empty part: four zeros).
4. If that gives 0, the mark is 1.

Equal marks: the same project. Different ones don't prove that somebody changed it: LOOM-8 tidies a project as it opens it and
saves its settings again. So say "saved again on the FM-1", not "changed".

### Part 7, the sample names

One record after another, only for numbers in use, in rising order:

```
u8   number   0 .. 31: a sample's; 128 .. 135: an instrument's (.sfz)
u32  size     the file's (an instrument's: 0)
u32  date     the file's, as the card has it (an instrument's: 0)
u8   n        1 .. 239, an instrument's 1 .. 231
n bytes       its path on the card, with no 0 at the end
```

LOOM-8 finds a file by its path, and one that was renamed by its size and date. Records that make no sense are left out.

Between the two editions: send part 7 empty to a standard LOOM-8. In both directions, samples have to be chosen again on the
FM-1, because the standard edition keeps its samples in a bank, by number.

## The operations

**HELLO** (no arguments): `0, version (1), edition (0 standard, 1 SD), slots (3 or 16), the open slot (127: none), flags, D
(u14), parts (8), the oldest format it loads, the newest`. The flags: 1 playing or recording, 2 a card is in, 4 this link may
write, 8 a backup is on its way. No answer, twice: a LOOM-8 from before these messages.

**STAT** `slot`: `0, slot, flags, format, tempo x 10 (u14), scenes, mark (u35)`, then for each of the 8 parts `length (u14),
CRC (u35)`. The flags: 1 a project is there, 2 it is the open one, 4 it has changes that aren't saved, 8 out of reach, because
the card is out or doesn't answer (the rest may not be all of it then: don't take the slot for an empty one). It is always the project as it was saved. Slots count from 0. Slot 126
is the user presets and kits: parts 0, 1 and 2, to read only, and no mark. It takes the FM-1 up to about 0.2 s.

**GET** `slot, part, offset (u14), n (u14)`: `0, data`. n is 1 to D. Read all parts and compare each CRC with STAT's. If one
differs, somebody saved meanwhile: begin again with STAT. Past the part's end: ARG. An empty part: NONE.

**BEGIN** `slot, the old mark (u35)`, then for each of the 8 parts `length (u14), CRC (u35)`: `0, session (1 to 127), the next
offset (u21)`. The old mark is the mark of the project you read and kept; 0 for an empty slot. The offset counts through all
parts, one after another. The same BEGIN again, while its session is there, gives the same session and where it is now: so you go
on after the link was lost. All parts empty: the slot is emptied (BEGIN, then END); not the open one.

**DATA** `session, offset (u21), data`: `0, the next offset (u21)`. Always send as much as there is, D at most, but never past a
part's end: the next part begins a new frame. What the FM-1 already had is OK again. ORDER: you were too far; go on from the
offset in the answer. CRC: the part arrived wrong; the offset is its beginning.

**END** `session, flags`: `0, slot, mark (u35)`. Flag 1: the open project's unsaved changes may go. Only now is the slot
replaced. It can take some seconds: wait up to 10. The same END again gets the same answer, until another one ends or the FM-1
restarts. Keep the mark from this answer: for the open slot it is not the one you work out, because the project was opened and
its settings saved.

**DROP** `session`: always OK. What came is thrown away.

## The codes

| | | what to do |
|---|---|---|
| 0 | OK | |
| 1 | FRAME | damaged on the way: send it again |
| 2 | ARG | no such slot, part, offset or operation: a mistake in the app |
| 3 | NONE | nothing there; for DATA and END, no such session: STAT, then BEGIN again if it was not done |
| 4 | ORDER | go on from the offset in the answer |
| 5 | CRC | send the part again, from the offset in the answer |
| 6 | BUSY | another app is writing, or the FM-1 asks something, plays from the card, or has a backup on its way: try again in half a second, for 10 s |
| 7 | PLAYING | ask the person to stop it. The session waits |
| 8 | UNSAVED | the open project has changes that aren't saved: ask, then END again with flag 1 |
| 9 | CHANGED | the slot has not what the mark says: read it again, ask again |
| 10 | ROOM | the flash has no room for the old one and the new one together. Empty this slot, or another one, first |
| 11 | CARD | the card is out |
| 12 | FORMAT | the project is from a newer LOOM-8 |
| 13 | BAD | it is no project |
| 14 | FLASH | the flash or the card could not be written (the card may be full): the old project is still there |
| 15 | DENIED | this link may only read |
| 16 | HALF | stored, but not finished: it is done when the FM-1 starts again (with its card in). Until then the slot is out of reach, or STAT, GET and BEGIN answer HALF too |

Treat a code you don't know as final. BAD, FORMAT, ROOM, CARD, FLASH and CHANGED end the session; PLAYING, BUSY and UNSAVED
don't. Another app can begin when the first one was silent for 3 s.

## Step by step

- **Times**: 1 s for an answer, 1.5 s for DATA's over Bluetooth, 10 s for END's. Send a request up to 6 times, then open the
  link again, HELLO, the same BEGIN, and go on.
- **List**: HELLO, then STAT for each slot.
- **Read**: STAT, GET each part, check the CRCs.
- **Read faster over Bluetooth**: send the next GET before the answer to the last one is there, never more than two. Send it at least
  40 ms after the last one went out, and later than one connection interval: the FM-1 keeps one request while it answers another,
  and drops one that begins before it has taken that. Know the answers by their tags. After the first one that doesn't come, go on
  one at a time.
- **Replace**: read the slot and *keep that copy*; ask the person, with the slot's number; BEGIN with the mark you read; DATA until
  the next offset is the whole length; END.
- **If END's answer never came** and NONE comes back: STAT. The mark you expect, or for the open slot the lengths and CRCs of parts
  1 to 7 as you sent them: it is done. The old mark: begin again. Neither: somebody saved there, don't write.
- Use *write without response* over Bluetooth. Frames may be cut into packets anywhere.

How long it takes over Bluetooth, measured with a Mac (30 ms between packets): 118 ms for a GET and its answer, 89 ms for a DATA, 0.24 s
for an END. A project of 3.4 KB is written in 2.1 s and read in 2.2 s, one of 11.4 KB in 6.1 s and 7 s. With two reads on their way they
took 55 to 61 ms each and none of some 2,000 was lost; the 3.4 KB are read in 1.4 s then. Over USB a GET takes 6 ms.

Over Bluetooth, of LOOM-8's other messages (the head of [app/samples.c](../app/samples.c)) only those that read are answered.

## An exchange to compare with

A standard LOOM-8; slots 0 and 1 (the screen's 1 and 2) are in use, 1 is open, 2 is empty and gets a project. The same frames are in
[tests/fixtures/projects_tiny.txt](../tests/fixtures/projects_tiny.txt), with the GET that reads part 0 back.

```
HELLO
  > F0 7D 46 4C 2A 00 01 7F F7
  < F0 7D 46 4C 2A 40 01 00 01 00 03 01 04 40 01 08 0A 28 3B F7
STAT slot 2: empty
  > F0 7D 46 4C 2A 01 02 02 7B F7
  < F0 7D 46 4C 2A 41 02 00 02 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00
    00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00
    00 00 00 3B F7
BEGIN slot 2
  > F0 7D 46 4C 2A 03 03 02 00 00 00 00 00 5C 00 1C 69 17 77 0F 54 01 27 6B 6D 5E 04 00 00 00 00 00 00 00 00 00
    00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 44 F7
  < F0 7D 46 4C 2A 43 03 00 01 00 00 00 39 F7
DATA at 0, 92 bytes
  > F0 7D 46 4C 2A 04 04 01 00 00 00 00 4C 4F 4D 38 28 00 00 00 00 54 49 4E 59 00 00 40 00 00 00 00 00 00 7B 00
    04 32 00 00 01 00 01 00 00 01 00 00 23 04 01 00 40 09 00 00 00 02 03 00 00 00 00 00 00 00 00 00 00 00 00 00
    00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 15 00 00 0C 00 74 3D 40 40 62 16 50 2B 46 7E 6B 4D 0F 6B 2F
    79 68 47 7D 62 4E 2D 01 78 1C F7
  < F0 7D 46 4C 2A 44 04 00 5C 00 00 5C F7
DATA at 92, 192 bytes
  > F0 7D 46 4C 2A 04 05 01 5C 00 00 10 02 00 00 00 10 01 00 26 00 4D 2B 34 12 44 00 70 00 00 77 0A 08 50 72 65
    42 3A 04 31 20 45 41 24 37 1D 2D 78 2C 7E 6A 48 48 20 13 7A 63 4B 69 0F 63 12 36 5A 45 51 31 57 20 36 7D 65
    1E 4C 36 49 11 24 70 30 7C 06 17 75 2F 70 08 11 58 02 40 0B 18 55 59 4A 3B 55 0D 64 67 52 19 3B 06 42 2F 72
    57 5F 76 47 51 64 50 09 55 29 23 13 30 11 2B 0A 36 38 4E 79 4C 20 61 6C 08 47 2E 45 3D 19 33 0B 26 3B 01 7F
    6B 1F 10 1C 58 5B 2C 5C 62 3D 2A 2C 66 72 7E 72 4F 43 3E 6A 37 67 40 61 2E 71 49 43 38 69 73 1A 65 19 64 60
    39 37 6C 02 0B 3A 5D 18 2F 66 75 25 44 64 03 5B 14 17 28 24 4E 72 17 7E 28 56 3D 24 1A 36 17 3C 37 64 78 3D
    41 1F 69 3F 14 4B 44 36 39 5A 64 05 7A 29 09 33 F7
  < F0 7D 46 4C 2A 44 05 00 1C 02 00 19 F7
DATA at 284, 20 bytes
  > F0 7D 46 4C 2A 04 06 01 1C 02 00 5C 53 23 7F 0A 56 3B 0C 5F 15 0C 09 0D 52 7D 39 04 7D 7E 6A 7F 77 64 7E F7
  < F0 7D 46 4C 2A 44 06 00 30 02 00 04 F7
END
  > F0 7D 46 4C 2A 05 07 01 00 73 F7
  < F0 7D 46 4C 2A 45 07 00 02 59 44 76 40 0E 51 F7
STAT slot 2: there
  > F0 7D 46 4C 2A 01 08 02 75 F7
  < F0 7D 46 4C 2A 41 08 00 02 01 28 7B 09 02 59 44 76 40 0E 5C 00 24 54 35 12 01 54 01 27 6B 6D 5E 04 00 00 00
    00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00
    00 00 00 53 F7
```
