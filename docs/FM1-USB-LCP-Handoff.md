# FM-1 Firmware Handoff: Unified LCP v1 over USB Cable MIDI & Bluetooth LE MIDI

This document specifies the **implemented and verified** FM-1 firmware changes on branch `loom-control` (`LOOM-8 v0.34`, [app/controller.h](../app/controller.h), [app/controller.c](../app/controller.c)) so the companion app (Android / TouchOSC / desktop) can adapt directly to the live firmware spec.

---

## 1. Breaking Wire Change: New Unified SysEx Prefix (`7D 4C 50`)

### What Changed
| Field | Old (deprecated) | **New (implemented, both USB & BLE)** |
| :--- | :--- | :--- |
| SysEx header | `F0 7D 4C 43 01 <msg> ... F7` (`"LC"`) | **`F0 7D 4C 50 01 <msg> ... F7`** (`"LP"`) |
| `LCP_HDR0` | `0x7D` | `0x7D` |
| `LCP_HDR1` | `0x4C` (`'L'`) | `0x4C` (`'L'`) |
| `LCP_HDR2` | `0x43` (`'C'`) | **`0x50` (`'P'`)** |
| `LCP_VER` | `0x01` | `0x01` |
| `HELLO_REPLY` `fw_maj, fw_min` | `0, 33` | **`0, 34`** (`v0.34`) |

### Why (Root Cause Verified on Real Hardware)
In `fm1-base`'s `base/device/main_fm1.c`, USB-MIDI SysEx is routed to `remote_frame()` **before** `app_sysex()` (`ctl_sysex()`). `remote_frame()` claims **all** `F0 7D 4C 43` (`"LC"`) frames and interprets byte `p[3] == 0x01` as hardware button-hold masks (`remote.btn`), returning `F0 7D 4C 43 01 F7` without ever calling `app_sysex()`. Because `LCP_CMD_BYE` and `LCP_CMD_PANIC` are 6-byte frames with `p[3] == 0x01`, they were wire-indistinguishable from `remote_frame` button packets.

Switching both **USB Cable MIDI** and **Bluetooth LE MIDI** cleanly to **`F0 7D 4C 50 01`** (`"LP"`):
- Has **zero legacy duality** (old `7D 4C 43` frames are ignored by `ctl_sysex()` and `ctl_midi_pkt()`).
- Has **zero collisions** with `fm1-base` (`7D 4C 43/47/48/53/57/41/44`, `7D 53 52`, `00 59`) or LOOM-8 sample/perf SysEx (`7D 46 4C`).
- Requires **zero patches** to the `base/` submodule.

### App-Side Action Required
Update the single 3rd header byte constant from `0x43` to **`0x50`** in both TX encoder and RX decoder (for both USB and BLE transports):
- `HEADER = [0xF0, 0x7D, 0x4C, 0x50, 0x01]` (or payload prefix `[0x7D, 0x4C, 0x50, 0x01]` inside `F0 ... F7`).
- No command IDs (`0x01..0x18`), reply IDs (`0x40..0x51`), capability bits, or payload layouts changed.

---

## 2. Implemented USB Transport Robustness (`app/controller.c`)

All changes live in `app/controller.c` (`LOOM_CR` `.cache_ram`, **+0 B SRAM `.bss`**, **0 `base/` submodule changes**):

### 2.1 Abrupt USB Unplug / Bus Suspend Cleanup (Prevents `TO_USB | TO_BLE_HOST` Starvation)
- `ctl_frame()` now calls `ctl_usb_dead(now)` on every main-loop tick while `TO_USB` is active:
  1. **Cable pull / bus suspend:** checks `!plat_usb_alive()` (`usb.config && !usb.suspended`), which flips to `0` within ~3 ms of cable unplug or host suspend (even though `plat_usb_session()` stays unchanged until the next bus reset).
  2. **Bus reset / re-enumeration:** checks `plat_usb_session() != ctl.usb_sess`.
  3. **Deaf / force-closed USB host (bus stays awake, e.g. powered USB-C hub):** monitors `plat_sysex_queued()` (bytes waiting in `sx_out_q`). Whenever bytes drain (`q == 0 || q < last`), `usb_stall_t` resets; if bytes remain queued without draining for **`CTL_USB_STALL_MS = 600 ms`**, `ctl_usb_dead()` returns `1` and `ctl_drop_port(TO_USB)` immediately removes `TO_USB` from `ctl.ports`, `ctl.hello_pend`, and `ctl.snap_to`.
- **Instant (`0 ms`) USB -> BLE failover:** when `LCP_CMD_HELLO` arrives on `TO_BLE_HOST` while `TO_USB` is still set, firmware immediately drops `TO_USB` if `ctl_usb_dead(now)` OR if `plat_sysex_queued() > 0 && plat_sysex_room() < 64`, so BLE never waits or starves.
- Similarly, `LCP_CMD_HELLO` arriving on `TO_USB` immediately drops a disconnected `TO_BLE_HOST` (`!plat_ble_connected()`) and flushes `ctl_ble_q`.
- `LCP_CMD_BYE` cleanly clears `ctl.ports`, `ctl.hello_pend`, and `ctl.snap_to` for the departing port (and flushes `ctl_ble_q` for BLE) before emitting `LCP_MSG_ACK`.

### 2.2 Stale `sx_out_q` Handling After Force-Close & Deferred `HELLO_REPLY`
- `fm1-base`'s USB SysEx TX ring (`sx_out_q`) is **64 USB-MIDI packets = 192 bytes max** (`base/bsp/chip/usb.c`, `SXQ = 64`). Because `ctl_emit()` checks `plat_sysex_room() >= k` before enqueueing, `sx_out_q` only ever contains **complete, well-formed `F0 ... F7` frames** (never partial/corrupted frames, and `ota_wire_send()` never spins for its 200 ms timeout).
- Because `base/` is kept unmodified (no direct flush of `sx_out_q` from `app/`), up to 192 bytes of complete pre-force-close frames may remain in `sx_out_q` until the reconnecting app opens the USB MIDI IN endpoint and drains them (typically 2–5 ms).
- **Firmware guarantee:** If `LCP_CMD_HELLO(req)` arrives on USB while `sx_out_q` is still full (`plat_sysex_room() < 20`), firmware **does NOT drop `HELLO_REPLY`**. Instead it sets `ctl.hello_pend |= TO_USB; ctl.hello_req = req;` and emits `LCP_MSG_HELLO_REPLY(req)` inside `ctl_frame()` as soon as room opens — strictly **before** `LCP_MSG_STATE_BOUNDARY(BEGIN, req)` and the initial snapshot stream.
- **App-side recommendation:** When opening USB MIDI and sending `HELLO(req)` with a fresh non-zero `req` (`1..127`), discard any incoming LCP frames received *before* `LCP_MSG_HELLO_REPLY` matching your `req` (those are at most <= 192 bytes of stale pre-force-close frames draining from `sx_out_q`).

### 2.3 USB RX Ring & Burst Pacing Constraints (`fm1-base` unmodified)
- `base/bsp/chip/usb.c` buffers incoming USB SysEx in a **`FELUCCA_SX_IN = 648 B`** ring (~50–65 typical 9–12-byte LCP commands).
- `base/device/main_fm1.c` dispatches **1 USB SysEx frame per main-loop pass** (~200–1000 Hz idle, ~30–60 Hz during full LCD redraws).
- **App-side recommendation:** Coalesce rapid continuous knob deltas (`LCP_CMD_PARAM_DELTA`) to at most 1 frame per ~15–20 ms per parameter (or rely on `ACK` / rate-limiting) so continuous multi-knob turns never outrun a 30–60 Hz LCD redraw frame. Pad taps, track switches, transport, scenes, and patterns fit easily in the 648 B RX ring without throttling.

---

## 3. USB Device Identification & Transport Parity Checklist

- **USB VID / PID / Names:** `VID 0x1209` / `PID 0x0001` (`"LOOM-8 FM-1"` / manufacturer `"LOOM-8"`).
- **Wire parity (USB == BLE):**
  - Identical framing (`F0 7D 4C 50 01 <msg> ... F7`), identical capability bits (`CTL_CAPS_SUP = 0x3F`), identical `HELLO` -> `HELLO_REPLY(req)` -> `STATE_BOUNDARY(BEGIN, req)` -> snapshot -> `STATE_BOUNDARY(END, req)` sequence.
  - Identical `LCP_CMD_BYE` clean-switch flow (app sends `BYE` on outgoing transport, waits briefly or switches immediately, sends `HELLO` on incoming transport).
  - Real-time musical MIDI notes (piano keys, sustain, pad triggers) continue to travel on standard USB-MIDI / BLE-MIDI note channels completely independently of LCP SysEx.

## 4. Verification Status
- Verified on `loom_host` (`tests/host/controller_test.py`):
  - Silent before `HELLO`, full snapshot & reconnect, all commands/deltas/meters/drum hits, old `7D 4C 43` ignored.
  - Abrupt `usb unplug` -> `usb plug` drops `TO_USB` cleanly (zero unsolicited frames until fresh `HELLO`).
  - Deaf USB host (`usb stall` > 600 ms) auto-drops `TO_USB` and lets `BLE HELLO` + live deltas run with zero starvation.
  - `HELLO(req)` sent while `sx_out_q` is full defers `HELLO_REPLY(req)` and emits it strictly before `STATE_BOUNDARY(BEGIN, req)` once `usb read` drains the queue.
- Verified BLE MIDI framing (`tests/host/controller_ble_test.c`, MTU 23 / 65 / 247) and all 10 full-stack E2E integration tests (`tests/host/e2e_integration_test.py`).
- Full-feature Release build (`app/build/loom-control/loom-0.34.fwsc`): `588,516 / 597,948 B` flash (`+9,432 B` free), `9,584 B` free SRAM, `0` disabled features.
