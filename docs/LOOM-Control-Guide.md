# LOOM / CONTROL v0.9 — Visual Guide & State Machines

> **Setup:** Akai APC Key 25 MK2 ↔ iPhone (TouchOSC v0.9, pure display companion) ↔ M-VAVE FM-1 (`LOOM-8 v0.30` Controller Link over BLE MIDI, LCP v1)

---

## 1. Akai APC Key 25 MK2 Hardware Map

![Akai APC Key 25 MK2 Complete Control Map](img/apc-key25-map.png)

### Design Principles
- **Zero buttons in TouchOSC:** The iPhone app is strictly a display mirroring the FM-1 `b/w` theme verbatim (bold white values, light gray names, Home-style track/pattern column, 2×4 APC-mimetic knob layout). Everything is performed on the APC Key 25 MK2.
- **No green on soft keys:** All side and bottom soft keys light **white** (`vel = 3`), except `REC ARM (85)` which lights **red** (`vel = 5`). Green is reserved strictly for **Create Confirmation** on empty pads; red on pads is reserved for **3-Second Delete Confirmation** and **Muted/Silenced Level Meters**.
- **Heavy UX stays in TouchOSC:** Create/delete timers, drum color averaging, discrete knob quantization, and latching sustain run in TouchOSC Lua so FM-1 stays lean (~40 KB free flash, ~35 KB free SRAM).

---

## 2. M-VAVE FM-1 ↔ TouchOSC System & Keyboard Link

![M-VAVE FM-1 and TouchOSC v0.9 Bidirectional System Link](img/fm1-companion-link.png)

### Automatic FM-1 Screen Jumps & Keyboard Mirroring

```mermaid
flowchart LR
    Key["Play APC Piano Key (note n)"] --> OctCheck{"Inside FM-1 ui.oct range?"}
    OctCheck -- "Yes (lo <= n <= hi)" --> PageCheck{"On non-sound page?"}
    OctCheck -- "No (n < lo or n > hi)" --> Scroll["Auto-scroll FM-1 ui.oct +/-"] --> PageCheck
    PageCheck -- "Arrange / Steps / Mix / etc." --> JumpEdit["Jump FM-1 to Engine (Edit)"] --> Light["Light matching FM-1 Key LED"]
    PageCheck -- "Already on Sound page or Step Rec" --> Stay["Keep current page"] --> Light
    Light --> SnapCheck{"COND + Snap or Harmony active?"}
    SnapCheck -- "Yes" --> Sibs["Light ALL FM-1 keys resolving to same snapped note"]
    SnapCheck -- "No" --> Done["Single key lit on FM-1"]
```

- **Auto-Octave Scroll (`app/controller.c`):** FM-1's 27 physical keys cover `F..G` across 2+ octaves (`ui.oct` in `-4..+4`). Playing any APC key already inside FM-1's visible range leaves `ui.oct` untouched; playing a note below or above scrolls `ui.oct` just enough to bring that note onto the FM-1 keyboard and illuminates it at its true pitch position (skipped while physical FM-1 keys are held to prevent stuck notes).
- **Scale Snap Equivalence Lighting (`app/ui.c` + `app/seq/seq.c`):** When a track follows `COND` with `snap` (or `harmony`), holding any key (on either the APC or FM-1 itself) lights **every key on the FM-1 keyboard that snaps to the exact same pitch**.

---

## 3. APC 8 × 5 Pad Matrix — All Four Modes

![APC 8x5 Pad Matrix LED States Across All Four Modes](img/pad-modes-visual.png)

### Master Mode & Pad Ownership State Machine

```mermaid
stateDiagram-v2
    [*] --> Scenes: Boot default

    state "Scenes Mode (82 lit white)" as Scenes {
        [*] --> ScenePg1: Rows 1-2 = S1..S16
        ScenePg1 --> ScenePg2: Right arrow (67)
        ScenePg2 --> ScenePg1: Left arrow (66)
    }

    state "Drums Mode (83 lit white)" as Drums {
        [*] --> DrumMeters: Rows 1-2 = 11 Drums · Rows 3-4 = Meters
        DrumMeters --> DrumSeqHeld: Hold any drum pad d
        DrumSeqHeld --> DrumSeqAll: Release all drum pads
        DrumSeqAll --> DrumSeqHeld: Hold any drum pad d
        DrumSeqAll --> DrumMeters: Click any Track pad (Row 5)
        DrumSeqAll --> DrumMeters: Open Pattern Selector (86)
    }

    state "Free Nav Mode (82 & 83 off)" as Free {
        [*] --> FreeReady: Rows 1-2 off · Arrows ◀/▶ FREE
    }

    Scenes --> Free: Tap 82 (CLIP STOP)
    Free --> Scenes: Tap 82 (CLIP STOP)
    Scenes --> Drums: Short-tap & release 83 (SOLO)
    Free --> Drums: Short-tap & release 83 (SOLO)
    Drums --> Scenes: Tap 82 (CLIP STOP)
    Drums --> Free: Short-tap & release 83 (SOLO)
```

---

## 4. Create (Green) & 3-Second Delete (Red) Confirmation Guards

```mermaid
stateDiagram-v2
    [*] --> Idle

    Idle --> ArmedCreate: Tap EMPTY slot (pad turns solid GREEN)
    ArmedCreate --> Created: Tap SAME pad again (creates & switches)
    ArmedCreate --> Idle: Any other pad / button / knob / key (disarms)
    Created --> Idle

    Idle --> Holding: Press FILLED slot (timer starts)
    Holding --> Selected: Release before 3.0s (switches / queues)
    Holding --> ArmedDelete: Held >= 3.0s (pad turns solid RED)
    ArmedDelete --> ArmedDelete: Release pad (stays armed RED)
    ArmedDelete --> Deleted: Tap SAME pad again (clears / empties)
    ArmedDelete --> Idle: Any other pad / button / knob / key (disarms)
    Selected --> Idle
    Deleted --> Idle
```

| Slot State | Scene Pad (Rows 1–2) | Pattern Pad (Row 4, track ink `c`) |
|---|---|---|
| **Empty / unused** | 10% faintest dim white `(0, 3)` | 10% faintest dim white `(0, 3)` |
| **Filled (inactive)** | 50% dim white `(2, 3)` | 25% light track color `(1, c)` |
| **Active (playing)** | 100% full-bright white `(6, 3)` | 100% full-bright track color `(6, c)` |
| **Queued (switching to)** | Blinking full-bright white `(9, 3)` | Blinking full-bright track color `(9, c)` |
| **Create armed** | Solid full-bright green `(6, 21)` | Solid full-bright green `(6, 21)` |
| **Delete armed (3s hold)** | Solid full-bright red `(6, 5)` | Solid full-bright red `(6, 5)` |

---

## 5. Transport, `REC ARM`, `REC+PLAY`, Solo/Mute & 1-Click Sustain

```mermaid
stateDiagram-v2
    state "Transport & Recording" as TR {
        [*] --> Stopped
        Stopped --> Armed: Tap REC ARM (85) [85 = solid RED]
        Armed --> Stopped: Tap REC ARM (85) [85 = off]
        Stopped --> Playing: Tap PLAY (91) [81 blinks WHITE @ BPM]
        Stopped --> PlayingRec: Tap REC (93) [REC+PLAY shortcut!]
        Armed --> PlayingRec: Tap REC (93)
        Playing --> PlayingRec: Tap REC ARM (85) or REC (93)
        PlayingRec --> Playing: Tap REC ARM (85) or REC (93)
        Playing --> Stopped: Tap PLAY (91) or STOP ALL CLIPS (81)
        PlayingRec --> Stopped: Tap PLAY (91) or STOP ALL CLIPS (81)
    }

    state "1-Click Sustain (CC 64)" as SUS {
        [*] --> SusOff
        SusOff --> SusArmed: 1 click Sustain (no keys held)
        SusOff --> SusOn: 1 click Sustain (while holding keys)
        SusArmed --> SusOn: Play first piano key
        SusArmed --> SusOff: 1 click Sustain OR STOP ALL CLIPS (81)
        SusOn --> SusOff: 1 click Sustain OR STOP ALL CLIPS (81) [releases notes]
    }
```

---

## 6. Unified Arrows (`◀ 66` / `▶ 67`) & Smart Quantized Knobs

```mermaid
flowchart TD
    Arrow["Press Left (66) or Right (67)"] --> ShiftQ{"Shift (98) held?"}
    ShiftQ -- "Yes & Free" --> ShiftFree["Left = HOME/Close · Right = Prev View"]
    ShiftQ -- "Yes & Paginating" --> ShiftNav["Left = FM-1 SELECT · Right = Next View"]
    ShiftQ -- "No" --> DrumQ{"In Drums & (holding drum OR seq >16 steps)?"}
    DrumQ -- "Yes" --> DrumPg["Paginate 16-step Drum Seq (blinking arrow = more pages)"]
    DrumQ -- "No" --> SceneQ{"In Scenes mode?"}
    SceneQ -- "Yes" --> ScenePg["Paginate Scenes Page 1 <-> Page 2 (blinking arrow = other page)"]
    SceneQ -- "No (FREE)" --> NavFree["Left = FM-1 SELECT · Right = Switch View in Current Page"]
```

### Quick Button Reference

| Control | MIDI | Function | LED |
|---|---|---|---|
| `CLIP STOP` | Note `82` | Toggle **Scenes** mode (exit to free arrows) | White when Scenes |
| `SOLO` | Note `83` | **Hold + Track Pad** = Multi-track Solo · **Short release** = Toggle **Drums** mode | White when Drums / held |
| `MUTE` | Note `84` | **Hold + Track Pad** = Mix Audio Mute | White while held |
| `REC ARM` | Note `85` | Arm/disarm recording (stopped) / live punch (playing) | Solid Red (armed) · Red BPM unison blink (rec) |
| `SELECT` | Note `86` | Toggle **Pattern Selector** on Row 4 (`P1–P8`) | White when open |
| `STOP ALL CLIPS` | Note `81` | Stop transport + clear Sustain (`Shift` = Panic) | White BPM blink (playing) |
| `PLAY / PAUSE` | Note `91` | Toggle Play/Stop (`Shift` = Continue / Restart) | Follows Play |
| `REC` | Note `93` | **`REC + PLAY` shortcut** (instant play + live rec; punch out while playing) | Follows Rec |
| `SUSTAIN` | CC `64` | **1 click** = Arm/Hold · **1 click** = Release & Disarm (double-click to re-arm) | Header `SUS` pill |
| `SHIFT` | Note `98` | Momentary layer: `LFO`/`Filter` knobs, always-available nav arrows, Note Mute (`Shift+Track`) | Header `SHIFT` crumb |
| `▲` / `▼` | `64` / `65` | Step Synth Preset / Drum Kit previous / next | Off |
| `◀` / `▶` | `66` / `67` | Paginate Drum Seq or Scenes · When free: **`◀` = `SELECT`**, **`▶` = Switch View** | Blink when more pages |
