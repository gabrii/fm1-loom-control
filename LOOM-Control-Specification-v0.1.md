# LOOM / CONTROL

## Living product & engineering specification

**Specification revision:** 0.1 · 11 December 2026  
**Target:** LOOM-8 v0.30-based Controller Link fork + LOOM Control v0.7 (TouchOSC)  
**Hardware:** Akai APC Key 25 MK2 · FM-1 · iPhone  
**Status:** Design baseline; firmware extension not yet implemented

## 01 / Purpose and design principles

Turn the APC into a hands-on extension of LOOM-8, not a second, independent groovebox. The FM-1 remains the sound engine, sequencer and source of truth. The APC provides tactile performance and sound editing; the iPhone bridges MIDI, translates controls and displays context without duplicating the physical pad grid.

The target experience is to select an instrument, play it, shape its sound with eight immediately useful encoders, see all eight tracks' audio activity, launch scenes when needed and operate transport without reaching for the phone or repeatedly changing knob banks.

### Decision register — current baseline

| ID | Decision | Status |
|---|---|---|
| D01 | One shared active instrument; changes on either device synchronize. | Agreed |
| D02 | Five pad rows: two for scenes/drums, three for per-track meters and selection. | Agreed |
| D03 | Scenes displayed 16 at a time, grayscale; existing/empty/active/queued are distinct. | Agreed |
| D04 | Left/right select tracks; up/down browse presets. No scene paging on arrows. | Agreed |
| D05 | Eight encoders address the selected instrument: level, FX I, FX II, pan, ADSR. No persistent bank switching. | Agreed |
| D06 | Drum mode uses eleven pads across six columns, always targets T1 by default. | Agreed |
| D07 | Landscape phone dashboard; no duplicate 40-pad matrix. | Agreed |
| D08 | Native APC octave controls stay local; shared octave synchronization is not required. | Agreed |
| D09 | Full bidirectional state wherever feasible, including transport/record, scenes, parameters and presets. | Agreed |
| D10 | Opt-in, generic firmware extension, compatible with ordinary MIDI; exact wire protocol to be finalized. | Proposed |

**Status vocabulary:** Agreed = user-selected design direction. Proposed = suggested implementation or interaction detail, available for revision. Open = still requires a design choice or hardware verification. Existing = behavior observed in the working prototype or verified in the referenced source. Requirement IDs remain stable as this document grows.

### Navigation

02 Hardware and current baseline · 03 Pad surface and lighting · 04 Physical controls and encoders · 05 Shared state and transport · 06 Landscape dashboard · 07 Firmware architecture · 08 Protocol and synchronization · 09 Implementation and acceptance · 10 Open decisions and history.

## 02 / Hardware, routing and current baseline

### System topology

| Component | Role and connection |
|---|---|
| APC Key 25 MK2 | USB-powered 25-key controller; 8 × 5 RGB pads, eight relative encoders, buttons and native octave controls. Separate Keys and Control USB MIDI ports. |
| iPhone / TouchOSC | USB host for APC; Bluetooth LE MIDI connection to FM-1. Runs native .tosc document, root Lua script and landscape dashboard. |
| FM-1 / LOOM-8 | Audio generation, track selection, presets, parameters, patterns, scenes, transport and recording. Authoritative state in the target design. |

**Data flow:** APC Keys + Control ⇄ TouchOSC ⇄ FM-1 BLE MIDI. Control messages and LED updates are separate from musical note routing. Sound stays on the FM-1; no iPhone audio processing is required. An appropriate USB adapter or powered hub may be required.

| TouchOSC connection | Send port | Receive port |
|---|---|---|
| 1 — APC control | APC Key 25 mk2 Control | APC Key 25 mk2 Control |
| 2 — LOOM-8 | FM-1 01A1 Bluetooth | FM-1 01A1 Bluetooth |
| 3 — APC keys | None required | APC Key 25 mk2 Keys |

All three connections are enabled. The FM-1 must have BT MIDI enabled. Existing MIDI Wrench, network and bridge ports are unnecessary for this setup. Device names can vary. If a custom track MIDI channel is set on the FM-1, the target controller must use the reported routing rather than assuming Tn = channel n.

### Existing prototype and compatibility

The working proof of concept supports scene launches, T1 drum pads, keyboard routing, relative encoders, pad lighting and manual/follow modes. v0.5 hardware functionality was reported to be working. v0.6 added a landscape TouchOSC interface; v0.6.1 removed the unsupported Lua `pcall` call after the runtime error was observed. The new synchronized layout is not built yet. Preserve the existing working document as a rollback option.

| Firmware behavior | Baseline / target impact |
|---|---|
| v0.8–v0.25-era drum mapping | Earlier firmware inspected used notes 1–11 for incoming kit triggers and a GM-style outgoing mapping. Do not assume compatibility for all intermediate builds. |
| v0.30 kit mapping | Notes 36–46 (chromatic) in and out. Target fork uses this mapping; pad numbering is 1–11 independent of MIDI note numbers. |
| Relative CC input | Introduced in v0.12. On supported stock firmware set CC IN to relative/endless. CC OUT, NOTES, Program Change/Scenes Out and track MIDI OUT enable ordinary feedback. |
| Stock limitations | Track/preset selection, full parameter snapshots and true scene cue/landing state not exposed. Transport Start/Stop depends on receive-clock mode. Mute CC 9 feedback exists in v0.30. |

The target is based on the latest release examined in the discussion, v0.30 (10 December 2026), with its pinned fm1-base submodule. Do not require the user to abandon the tested stock setup before the fork is validated.

## 03 / Pad surface and lighting

### P01 — Fixed physical geometry

Rows are numbered top-to-bottom, columns left-to-right. The upper 16 pads change function with pad mode; the lower 24 pads retain the same meter/track meaning in every normal mode. The controller must never change sound or select a track merely because an LED updates.

| Row | C1 | C2 | C3 | C4 | C5 | C6 | C7 | C8 |
|---|---|---|---|---|---|---|---|---|
| 1 | S1 | S2 | S3 | S4 | S5 | S6 | S7 | S8 |
| 2 | S9 | S10 | S11 | S12 | S13 | S14 | S15 | S16 |
| 3 | T1 hi | T2 hi | T3 hi | T4 hi | T5 hi | T6 hi | T7 hi | T8 hi |
| 4 | T1 mid | T2 mid | T3 mid | T4 mid | T5 mid | T6 mid | T7 mid | T8 mid |
| 5 | T1 | T2 | T3 | T4 | T5 | T6 | T7 | T8 |

*Scene page A shown. Page B substitutes S17–S32; lower rows are unchanged. The bottom pad is both track selector and lowest meter segment.*

### P02 — Scene mode

Scene numbers run left-to-right on the first row, then the second. Show 1–16 by default; a second page shows 17–32. Side button 1 enters Scenes; pressing it again while in Scenes toggles the page (proposed mapping, rather than using arrows). The phone can also change the page. Active scene and queued scene are independent of the current browsing page.

| Authoritative scene state | LED behavior |
|---|---|
| Scene does not exist | Off (black). |
| Existing, not active | Dim white/gray. No track colors on scene pads. |
| Currently active | Bright white. |
| Queued to become active | Pulsing white; distinguish from steady active. |

The firmware reports all 32 existence flags at initial synchronization and on project load, creation, deletion and undo. It reports both the actual playing scene and the queued destination; the requested scene must not be presented as confirmed active before the sequencer switches. A cue cancellation or change must clear the old pulse. A stopped project still has a current scene.

**Proposed safeguard:** ordinary presses on unused scenes do nothing; Shift + empty pad explicitly creates a copy of the current scene using LOOM-8's native behavior. Shift + existing pad is not assigned yet. Avoid accidental creation during performance. Whether empty pads can launch/create directly is open.

**Page behavior:** report the FM-1's scene page separately if linked. Explicit browsing on either interface may synchronize pages; do not make automated scene transitions steal a page the user is browsing without defining that policy. Show off-page active/queued status on the phone.

### P03 — Drum mode

Side button 2 enters Drums. The top two rows use six columns, matching the requested arrangement. The eleven sounds always address the kit on T1 in the initial setup, independent of the selected instrument. No octave shift is applied to drum pads.

| Row | C1 | C2 | C3 | C4 | C5 | C6 | C7 | C8 |
|---|---|---|---|---|---|---|---|---|
| 1 | Kick | Snare | CH | OH | Clap | Tom 1 | — | — |
| 2 | Tom 2 | Perc 1 | Perc 2 | Perc 3 | Perc 4 | — | — | — |

Labels reflect the initial kit mapping, not fixed model identities: custom kits may assign different models or samples. Prefer reported sound names when available. v0.30 drum pads send notes 36 through 46 in pad order on the kit's assigned channel; note release is sent to the same target. Pads use recognizable colors, flash on local or reported remote hits, and return to their resting color when released. Inactive upper pads are off. Do not infer ongoing audio level from note-on alone. If T1 is not a kit, disable drum triggers with a clear status rather than play arbitrary pitched notes. Supporting other kit tracks is an extension, not a requirement for the initial mapping.

### P04 — Track selectors and color identity

The bottom row always selects T1–T8 directly. At rest, every track retains its FM-1 color, with the selected track brighter. Use the actual theme palette where the protocol can report it, approximated to the APC's available colors. The preferred reference palette discussed is purple-magenta, teal, yellow, blue, orange, green, violet and tan. The current firmware has multiple themes, so do not hardcode a palette as universal.

| T1 | T2 | T3 | T4 | T5 | T6 | T7 | T8 |
|---|---|---|---|---|---|---|---|
| Magenta | Teal | Yellow | Blue | Orange | Green | Violet | Tan |

### P05 — Three-segment live audio meters

Each track's column combines its bottom selector plus the two pads immediately above it. During playback with nonzero audible level, the bottom pad becomes the lowest segment; the middle and upper segments light progressively with increasing level. Use the same track hue and multiple LED brightness levels for finer resolution. A silent track (below a small noise floor) or stopped transport returns to the idle selector state, with both upper pads off. The selector remains clickable in all states. The phone must always identify the selected track even when meter animation temporarily dominates its selector brightness.

Use real post-fader audio peaks, not velocity or sequencer triggers; reuse `ui_peak[]`/`eng_peak[]` captured by existing metering. Do not read/reset the engine's peak accumulator a second time. Proposed implementation: accumulate peaks over the telemetry interval, send eight quantized values around 10–15 Hz, apply fast attack and smooth decay (initial target 24 dB/s), and update only changed LED cells. Calibrate thresholds/brightness in hardware; a logarithmic range such as −48 to +6 dB is a sensible starting point, not a fixed requirement. Exclude synthetic muted-track ghost activity. Clear stale meters on disconnect, stop or timeout. Showing audition meters while stopped remains open.

### P06 — Mutes and other pad actions

Shift + bottom track pad is proposed for toggling note mute; report state from firmware, not a guessed local boolean. Distinguish scene/Arrange note mute from Mix audio mute and solo. The two meter rows are display-only initially; do not assign accidental destructive actions. Muted track/kit state must be visible on the dashboard; exact pad overlay and per-drum mute gestures are open.

## 04 / Physical controls and encoders

### C01 — Physical navigation and transport

| Control | Target behavior |
|---|---|
| Left / right | Previous / next active instrument T1–T8. Direct bottom pad selection remains available. |
| Up / down | Previous / next preset for the selected instrument. No scene paging. |
| Side button 1 | Scenes; repeated press toggles scene page (proposed). |
| Side button 2 | Drums; no effect on selected melodic track. |
| Side buttons 3–5 | Available for future ideas; old Follow button no longer required. |
| Play / Record / Stop All Clips | Start playback / record or overdub / stop playback, using native firmware actions. Exact physical transport mapping to test. |
| Shift + track pad | Proposed track note mute toggle. |
| Native OCT− / OCT+ | Normal APC local transposition. No shared octave state or remapping. |
| Volume, Pan, Send, Device buttons | Freed from persistent bank selection. Leave unassigned pending further ideas. |

Preserve note-on/off pairing across track changes and preset changes; release held notes against their original track/channel and pitch. Avoid stuck notes when switching pad modes, loading a project, reconnecting or entering panic. Relative encoder CCs (48–55) and button note IDs come from the working APC Control port mapping; verify exact semantics against hardware instead of relying solely on labels.

### C02 — Eight encoders: permanent active-instrument layout

| Position | Synth / melodic instrument | Drum kit (proposed adaptation) |
|---|---|---|
| Top 1 | Track level (`TP_LEVEL`, CC 7) | Kit level |
| Top 2 | FX I send (`TP_SEND1`, CC 91) | Kit-wide FX I offset, or selected drum send |
| Top 3 | FX II send (`TP_SEND2`, CC 93) | Kit-wide FX II offset, or selected drum send |
| Top 4 | Pan (`TP_PAN`, CC 10) | Kit pan |
| Bottom 5 | Attack (`TP_A`, CC 73) | Kit lag |
| Bottom 6 | Decay (`TP_D`, CC 75) | Kit attack |
| Bottom 7 | Sustain (`TP_S`, new mapping) | Kit random |
| Bottom 8 | Release (`TP_R`, CC 72) | Kit length |

The main assignment is agreed. Drum kit sends and adaptation are proposed: kits have per-sound sends, and their global envelope differs from ADSR. The stock CC map omits sustain; the fork must expose it and the appropriate kit parameters explicitly. MIDI-only, sample, slice and other engines need engine-aware descriptors so unsupported controls are disabled or relabeled. Do not send misleading CCs or invent scalar values for aggregated kit sends.

### C03 — Optional momentary modifier, not a bank system

Hold Shift while turning to temporarily expose: cutoff, resonance, Insert I mix, Insert II mix, LFO rate, LFO amount, glide and low cut (knobs 1–8 respectively). This was proposed, not required. Releasing Shift immediately restores normal labels and assignments. All edits target the active instrument; no persistent bank cycling. Master/FX-wide or individual drum mixing remains accessible through future deliberate modes or the phone, not competing with the default eight controls.

Use native relative steps for no jumps. The FM-1 must return the actual clamped value after edits, including preset load, undo and changes made on the hardware. Never send absolute estimates when the current value is unknown.

## 05 / Shared state and transport

### S01 — Shared active instrument and keyboard

The FM-1 is authoritative. Pressing a bottom pad or left/right requests `SELECT_TRACK`; the firmware invokes native `track_select()` and reports the resulting instrument ID and UI selection. Turning ALGORITHM or selecting a track directly on the FM-1 triggers the same state update. Update the track highlight, keyboard target, encoder descriptors and values together from confirmed state. The old Follow/Manual split is removed in linked mode.

The FM-1 can select auxiliary tracks (conductor, throws, FX, weave, MOD). Report both actual UI selection and the last/active playable instrument. The APC's eight track selectors only represent instruments; when an auxiliary is selected the keyboard follows the native last-instrument behavior and the phone identifies the auxiliary context. Final aux-navigation behavior is open. Musical notes use the actual reported channel of the selected instrument (or the agreed selected-instrument route with safe note release); explicit channel assignment collisions must be detected. Native APC octaves are already encoded in note numbers, so do not transpose again. Drum pads stay independent.

### S02 — Presets, kits and parameter snapshots

Up/down must invoke genuine previous/next preset selection for the target engine, not simulate the contextual PRESETS knob on Arrange/Steps where it can change scenes or patterns. The FM-1 returns actual sound name, engine and preset identity where known, plus parameter values and available controls. Support factory and user presets; kit loading uses the separate native kit path. Skip empty user slots. Modified sounds may have no unique preset ID; show their real name and an edited/unknown identity instead of guessing. A browsable preset/kit catalogue and direct load by ID are part of the wider target; navigation scope (current engine vs all sounds) is open. Preserve track mix, undo and native preset loading behavior.

### S03 — Transport and recording

Play, Stop and Record must work while the FM-1 is the internal tempo master, not require external MIDI clock. Use application-level transport commands and native play/record semantics; ordinary MIDI Start/Continue/Stop behavior stays compatible. External-clock mode still waits for valid clock. Report stopped/playing/waiting-for-clock and recording (off, armed step record, count-in/wait, live/latched); distinguish a request from its confirmed state.

| Operation | Proposed behavior |
|---|---|
| Play / Stop | Start from native current scene/song context; stop using native cleanup. Play may toggle if chosen. |
| Record while playing | Toggle native latched live recording/overdub; preserve current recording mode. |
| Record while stopped | Define whether to arm step record or prepare live recording; do not accidentally start/overwrite a take. |
| Shift + Record / Shift + Play | Optional step record / start live take from stopped. Exact mapping open. |
| Panic / Release notes | Release locally held notes; optional confirmed native panic command. Do not erase patterns. |

Keep count-in, metronome, undo, auto/extend/overdub and selected-track recording behavior consistent with LOOM-8. Stop/reset must not leave record UI latched. State updates also reflect FM-1 front-panel changes and song completion. Tempo and clock source are reportable; remote tempo setting and song/scene playback selection are wider-scope commands.

### S04 — Scenes, patterns, mutes and song progress

Report scene existence, active/cued scenes and switch policy (next bar or T1 pattern end), and active/queued patterns by track. Support direct individual pattern selection and song-slot selection as later pad modes or phone controls; do not displace current Scenes/Drums layout. Report song playback/slot/repeat and playhead when implemented. Report note mute, Mix audio mute/solo and per-kit sound mute separately; native note mute CC 9 already reports changes on v0.30, but audio mutes/solo and kit mutes require explicit state support.

## 06 / Landscape iPhone dashboard

### U01 — Visual hierarchy and interactions

Landscape is the agreed default. The native TouchOSC document is generated, not manually laid out by the user. Reuse the working 960 × 432 design canvas or adapt to safe-area/aspect ratio; require readable fit on the actual iPhone. The phone complements the tactile hardware: no mirrored 40-pad grid and no eleven persistent bank buttons.

| Region | Contents and interaction |
|---|---|
| Header / status | LOOM / CONTROL; connected, syncing, linked/stock or disconnected; firmware/protocol version as needed. Active track, instrument name, engine and preset; tempo, play/record state. |
| Scene status | Current and queued scene, scene page (1–16 or 17–32), optional compact availability count; page toggle and pad mode. No duplicate scene matrix by default. |
| Main controls | Eight large parameter readouts arranged in two groups of four or one clear horizontal row, matching the APC's numbering. Names, actual values, units, range/indicator and touch +/- or direct adjustment if supported. |
| Track meters | Eight compact color-coded audio bars, labels T1–T8, selection/mute distinction even while sounding. Touch track selection is useful if implemented. |
| Transport | Play, Stop, Record, release held notes/panic. Show waiting/count-in/latch explicitly. |
| Secondary panel | Compact preset previous/next or browse, connection/settings, diagnostics, optional advanced controls. No permanent bank selector. |

### U02 — Dynamic, truthful values

The label/value for each encoder follows the selected engine, the selected instrument and the held Shift modifier. Change track/preset or load project → refresh descriptors and values atomically, not a mix of old and new instrument data. Display actual raw/normalized or formatted units reported by firmware, never estimated values as confirmed. Distinguish stored/base settings from live automation/locks; optionally show a secondary live indicator. Disabled controls show unavailable; missing data shows “—” or “syncing.”

Meters use the same stream as APC LEDs, ideally higher resolution on screen. The scene indicator separates current from queued; the selected track remains unmistakable even when bottom APC pads are being used as meters. Touch actions use the same commands as hardware controls, so every path has consistent feedback. Preset/scene names and labels come from the FM-1 when supported.

### U03 — Settings, fallback and resilience

Retain settings for the three MIDI ports, kit track, compatibility, encoder sensitivity, relative format, and diagnostic logging. In linked mode the firmware advertises channel and drum mapping; do not require editing Lua for these. Native octave controls need no dashboard state. Keep a stock compatibility mode using existing MIDI routing (limited state, no fake synchronization) and clearly label it. No full controller link on incompatible firmware.

The restricted TouchOSC Lua environment must be used in tests: `pcall` is not available. Avoid unsupported functions and dynamic dependency assumptions. Use root script message routing, named UI controls, incremental redraws and explicit reconnect behavior. On disconnect, mark cached values stale, clear stale meter/queued indicators, release held notes where possible and request a full state on reconnect. Actual physical-device UI testing is required; a generated document or simulator alone does not establish hardware correctness.

## 07 / Firmware architecture

### F01 — Small, maintainable extension to v0.30

Keep ordinary MIDI and project storage compatible when Controller Link is disabled. Fork the tagged release and pin its fm1-base submodule (4ac1a169be2d95da77b4b82c9fddfcf78f64ac68). Build for standard FM-1; test the SD variant too. Add a dedicated module such as `app/controller.c` plus protocol definitions (`controller.h`) in the unity build, rather than scattering controller-specific logic through DSP. Generic protocol, not an Akai-specific firmware mode.

| Source area | Responsibility / existing hook |
|---|---|
| `app/ui.c` | Reuse `track_select()`, `preset_step()`, `preset_apply()`, kit load path, `scene_go()`, `pattern_pick()`, `set_tp()`, `set_tempo_x10()`, `rec_begin()`, `rec_off()` and native play logic. Respect dialogs, undo, native recording state and dirty marking. |
| `app/midicc.c` | Existing CC/PC handling, native relative input, mapped parameter output, scene echo suppression and v0.30 mute feedback. Dispatch opt-in controller commands without echo loops or CC64 sustain collisions. |
| `app/engine.c` | `engine_transport()`, `engine_panic()`, MIDI input routing, existing `eng_peak[]` and live parameter reads. Do not do blocking controller work inside audio/render or interrupt paths. |
| `app/pages.c` | `meters_take()` obtains `ui_peak[]`; reuse once, aggregate at telemetry rate. Theme track ink and `tp_page_param()` mappings support descriptors. |
| `app/seq/seq.c` | Current/cued scene and patterns, song position, transport flags. Read confirmed state and honor asynchronous sequencer boundaries. |
| `app/project.c` | Project load, user preset/kit catalogues and names. Snapshot and revision invalidation after load, undo, preset changes. |
| `app/app.c`, `app/app.h`, settings | Include module, main-loop service, protocol opt-in/capabilities and user-facing Controller Link setting. Avoid storage format changes unless required. |
| `fm1-base` / BLE | Verify transport of custom messages. Existing app SysEx hook is USB-oriented; BLE codec support alone does not prove app-layer BLE SysEx. |

### F02 — State capture and data flow

Observe authoritative state after existing native actions, including UI edits, controller commands, project/preset loads, undo/redo and sequencer changes. A main-loop state collector compares stable values and sends deltas. A snapshot provides all initial data needed by the phone/APC. For UI-sensitive operations reuse/refactor the native helper rather than directly mutating `proj.trk_sel`, `ui.rec_latched` or arbitrary project bytes; preserve validation and side effects. Changes that occur in the audio thread must be observed via safe snapshots or queued notifications.

For parameter edits, use logical parameter identifiers and firmware descriptors/ranges, not raw enum offsets as a stable external API. Reuse `set_tp()` and relevant recording path so CC/remote edits preserve automation and clamping. Distinguish direct changes from live modulation. Do not transmit every audio-rate value. Meter telemetry is a separate, bounded priority stream; control responses and musical note timing take priority.

### F03 — Compatibility and safety

Controller Link disabled by default (proposed). Negotiate capabilities rather than assuming every fork supports every command. No reserved channel takeover without explicit configuration and collision checks (custom track channels 1–16 are supported in v0.30). Ensure standard scene PC on ch11, relative CC, notes, clock, USB/TRS/BLE and existing sample/preset SysEx stay functional. No dynamic allocation, flash writes or slow serialization in the audio interrupt. Use bounded queues, coalescing, rate limits and overflow recovery. Keep stored project data compatible and back up before flashing.

## 08 / Protocol and synchronization contract

### LCP — Proposed logical API (wire encoding not frozen)

Use a versioned LOOM Control Protocol. Prefer a compact structured protocol for rich state, including names. A first opt-in CC implementation can cover basic control and feedback while BLE SysEx integration is validated; a reserved/configurable control channel must be explicitly conflict-free. If using SysEx, use a distinct/versioned namespace within the existing noncommercial framing, validate seven-bit encoding and avoid existing commands. Do not reuse sample/preset transfer commands. All protocol messages below are conceptual names, not currently supported MIDI commands.

| Controller → firmware command | Payload / semantics |
|---|---|
| `HELLO`, `GET_STATE` | Version negotiation, capabilities, snapshot request; optional requested sections. |
| `SELECT_TRACK`, `PRESET_STEP`, `PRESET_LOAD` | Instrument ID; preset direction or catalogue ID/type. Target explicit track; validate range/engine. |
| `GET_PRESETS` | Paginated factory/user/kit catalogue by engine/type. |
| `PARAM_DELTA`, `PARAM_SET` | Target track + stable parameter ID + signed steps or absolute value. Return actual clamped value. |
| `SCENE_SELECT`, `SCENE_CREATE`, `SCENE_PAGE` | Scene index 0–31, explicit create/copy or page A/B; preserve native queue/switch timing. |
| `TRANSPORT_SET`, `RECORD_SET`, `PANIC` | Explicit desired play/stop/continue and record modes, not ambiguous retries of toggles. |
| `MUTE_SET`, `TEMPO_SET` | Track/kit and note/audio/solo target, desired state; tempo in fixed-point units. |
| `PATTERN_SELECT`, `SONG_SLOT_SELECT` | Track/pattern or song-slot IDs; later performance functions. |

| Firmware → controller state | Required information |
|---|---|
| `HELLO_REPLY` / `ACK` / `ERROR` | Protocol/firmware, supported features, request ID, result or validation error. ACK is acceptance, not necessarily execution. |
| `STATE_BEGIN` / records / `STATE_END` | Revision, complete snapshot boundary. Snapshot includes project identity/generation and current context. |
| `TRACK_INFO`, `TRACK_SELECTED` | 8 IDs, actual channels, engine, name, preset/kit, palette; selected UI/last instrument distinction. |
| `PARAM_DESCRIPTOR`, `PARAM_STATE` | Stable ID, name/unit/range/step/availability, actual base value; optional formatted and live values. |
| `SCENE_MASK`, `SCENE_STATE`, `SCENE_PAGE` | 32-bit existence mask, active/cued scene, switch policy and browse page. No pending scene sentinel ambiguity. |
| `TRANSPORT_STATE`, `RECORD_STATE`, `MUTE_STATE` | Confirmed playback/record/clock state; note/audio/solo/kit mute distinctions. Tempo and count-in where relevant. |
| `TRACK_METERS` | Eight real peak levels, stream sequence/time; quantization and cadence separate from authoritative settings. |
| `PATTERN_STATE`, `SONG_STATE` | Active/cued track patterns, current slot/length/repeat, optional playhead. |

### LCP rules

All tracks use IDs 0–7 on the wire (display T1–T8); scenes 0–31; user-facing labels are one-based. Exact IDs/types and sentinel values must be published before implementation. Encode larger numbers and masks losslessly (e.g. 32-bit mask in five 7-bit groups for SysEx); paginate names/metadata in bounded chunks. Separate commands from state notifications; never feed state back as commands. Use correlation/revision or sequence numbers to reject duplicates, stale project data and out-of-order results. Only send accepted changes; retry idempotent requests or request a fresh snapshot after loss. For a queued scene, ACK may arrive immediately, while active state arrives only at the actual boundary.

## 09 / Delivery plan and verification

### Implementation milestones

| Stage | Deliverable and exit condition |
|---|---|
| M0 — Preserve baseline | Save v0.6.1 .tosc and Lua/config; pin v0.30 fork and base dependency. Confirm installed firmware and exact APC messages. Verify BLE command round trip, transport and build tooling. |
| M1 — Core link | Opt-in negotiation, track selection both ways, preset stepping/kit browsing, play/stop/record, confirmed state. Native UI semantics and normal MIDI preserved. |
| M2 — State and meters | Full initial snapshot, actual parameter values/labels, scene availability/cue/landing, mute state and eight meter streams. Coalesced LED redraws; test BLE load. |
| M3 — Controller v0.7 | New 2+3 pad layout, fixed active-track knobs, grayscale scenes, drum mode, transport and landscape .tosc dashboard. No duplicate pads or persistent banks. |
| M4 — Extended control | Direct preset catalogue, patterns/song slots, tempo/clock controls, optional automation/playhead and advanced modes. Confirm new design decisions first. |
| M5 — Upstream readiness | Document generic protocol, tests, compatibility, performance and configuration; prepare PR or maintain small rebaseable fork. |

### Acceptance tests (hardware + host where possible)

| ID | Pass condition |
|---|---|
| T01 | Startup handshake receives full state without changing the FM-1 project; track, preset, eight values, scenes/mask, mute and transport match hardware. Reconnect repeats it. |
| T02 | Select T2 on APC, then T5 on FM-1: both indicators, keyboard notes and encoder target agree. Held notes release correctly even across rapid track changes. |
| T03 | Up/down load adjacent valid presets. Native changes update name, engine and actual values; user/kit empty slots handled. No unexpected scene/pattern change. |
| T04 | Turn each encoder on two tracks; only intended parameter changes, no jump. Change it on FM-1, load preset and undo; controller reflects final values. ADSR and kit descriptors correct. |
| T05 | Create/delete scenes on FM-1 and load another project; mask changes correctly. Gray pads, steady white active and pulsing white queued match actual state across both pages. No accidental empty-scene creation. |
| T06 | Play notes/pattern with varying levels; three-segment meters respond to real audio, show decay, keep track pads selectable, clear on stop/loss. Muted ghost notes do not fake audio. |
| T07 | In drum mode eleven pads map in six columns to T1; note-on/off and remote hit lights work. Track changes do not redirect them; scene mode restores cleanly. |
| T08 | Play/stop/record with internal clock, and test receive-clock waiting. Native count-in, overdub, step record (if enabled), record end and panic work without stuck notes. |
| T09 | Track/kit mute changes from both sides reflect actual state; scene changes update note mutes; audio mute/solo distinct. |
| T10 | Drop/reorder messages, disconnect and reconnect; no feedback loops, stale values or incorrect selected scene. Unsupported firmware falls back safely. |
| T11 | Run busy playback/recording and meter telemetry; no unacceptable audio dropouts, note latency or BLE saturation. Normal USB/TRS/BLE MIDI, sample transfer and standard/SD builds regressions checked. |
| T12 | Import .tosc on real iPhone; landscape fills screen, readable controls, restricted Lua runtime no errors, all assigned physical/touch controls work. |

Existing host scenarios `midicc.xy`, `kitmidiin.xy`, `midisteprec.xy` and sequencer/mixmute tests are useful regression starting points. Add explicit protocol tests plus simulated TouchOSC message routing, then on-device tests. None of the fork-specific acceptance tests has been executed yet.

## 10 / Open decisions, deferred ideas and revision history

### O — Decision backlog

| ID | Question / proposal to resolve |
|---|---|
| O01 | Exact physical Play/Record/Stop mapping and Record behavior when stopped; toggle vs explicit start; optional Shift transport shortcuts. |
| O02 | Scene button repeated press for page switching; page sync vs independent browsing; empty pad explicit create gesture and deletion safeguards. |
| O03 | Meter calibration, idle/selection overlay, stopped audition display, LED brightness and BLE update rate; distinguish actual quiet audio from noise floor. |
| O04 | Kit adaptation: all-sound FX offsets vs selected drum sends, per-sound envelope/level controls, kit preset stepping. Other kit tracks and custom sound names. |
| O05 | Preset navigation within engine vs cross-engine; exact factory/user/kit identity, edited preset status and direct catalogue UI. |
| O06 | Final momentary Shift knob layer; use of freed Volume/Pan/Send/Device and side buttons 3–5. |
| O07 | Aux-track selection behavior, exact track/kit mute LED treatment, optional audio mute/solo gestures. |
| O08 | Wire protocol: CC-first channel/encoding, BLE SysEx support, message IDs, snapshot framing, request/ack timing, subscriptions and error policy. |
| O09 | Dashboard exact layout/safe area, touch +/- vs encoders, advanced settings, whether to display live automation and more detailed meters. |

### Deferred feature ideas (preserved, not committed to v0.7)

Individual pattern launching/editing, song sections and slot navigation, APC step-sequencer mode and playhead, automation recording/lock displays, preset catalogue browser, master FX performance controls, mixer/individual drum parameter layer, chord/scale pads and note-based visual animations. Reserve space to evaluate each against the principle of minimal mode switching. Do not automatically restore the earlier persistent bank layout. Octave synchronization is explicitly out of current scope; the native octave buttons remain local.

### Revision history and source anchors

| Revision | Changes |
|---|---|
| Prototype v0.1–0.4 | Scene/drum modes, corrected drum notes, six-column layout, colored track pads, follow/manual routing and feedback. |
| Prototype v0.5 | Multiple relative encoder banks, old compatibility fallback. User reported core hardware working. |
| Prototype v0.6/0.6.1 | Landscape native .tosc UI; pcall runtime fix. Existing baseline retained. |
| Specification 0.1 | Consolidates fork proposal and latest layout: 16 grayscale scene pads, three-row track meters, fixed knobs, synchronized tracks/presets, no octave sync. |

**Primary reference points (from the source review):** [LOOM-8 v0.30 release](https://github.com/charlesvestal/fm1-loom/releases/tag/v0.30); [UI actions](https://github.com/charlesvestal/fm1-loom/blob/v0.30/app/ui.c); [MIDI CC map and feedback](https://github.com/charlesvestal/fm1-loom/blob/v0.30/app/midicc.c); [MIDI routing / engine](https://github.com/charlesvestal/fm1-loom/blob/v0.30/app/engine.c); [page parameters / meters](https://github.com/charlesvestal/fm1-loom/blob/v0.30/app/pages.c); [sequencer](https://github.com/charlesvestal/fm1-loom/blob/v0.30/app/seq/seq.c); [existing SysEx](https://github.com/charlesvestal/fm1-loom/blob/v0.30/app/samples.c); [pinned base platform contract](https://github.com/charlesvestal/fm1-base/blob/4ac1a169be2d95da77b4b82c9fddfcf78f64ac68/include/plat.h); [TouchOSC scripting reference](https://hexler.net/touchosc/manual/script). Existing project files: `poc.tosc`, `apc_loom_v05.lua`, `LOOM-Control-v06.tosc`, `LOOM-Control-v061.tosc`.

**Revision workflow:** Add new ideas here or to their relevant section, assign stable IDs, mark each as proposed/agreed/open, record superseded choices explicitly, and update the change log. Keep the Markdown version alongside the eventual fork as the source-of-truth specification and regenerate the editable document when the design changes. Do not treat this specification as implemented firmware.
