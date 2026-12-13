# LOOM-8 Control

A fork of [LOOM-8](https://github.com/charlesvestal/fm1-loom) for the **M-VAVE FM-1** that adds the bidirectional **LOOM Control Protocol (LCP v1)** over USB Cable MIDI and Bluetooth LE MIDI, paired with a companion app for controlling LOOM-8 with an **Akai APC Key 25 MK2**.

- **Web Installer** (Chrome or Edge, FM-1 connected over USB): <https://gabrii.github.io/fm1-loom-control/install/>
- **Web Installer — LOOM-8 Control SD** (m-card mod or FAT32 USB drive): <https://gabrii.github.io/fm1-loom-control/install/card/>
- **Releases** (FM-1 firmware `.fwsc` & Android `.apk`): <https://github.com/gabrii/fm1-loom-control/releases>
- **Android Companion App**: [`clients/android/`](clients/android/)
- **Protocol Specification**: [`docs/LCP-v1.md`](docs/LCP-v1.md)
- **LOOM-8 Manual**: [`docs/MANUAL.md`](docs/MANUAL.md) (upstream: [charlesvestal/fm1-loom](https://github.com/charlesvestal/fm1-loom))

> Installing custom firmware is at your own risk — back up your projects first. The web installer includes a Backup tool and can restore M-VAVE's stock firmware at any time.

## What's Added Over Upstream LOOM-8

- **Full-feature firmware + LCP v1 (`app/controller.c`)**: bidirectional track/pattern/scene/drum-step/parameter/transport sync, live meters, playhead tracking, and hardware key-LED mirroring over both USB MIDI and BLE MIDI — with all upstream features (14 engines, Bluetooth MIDI/audio, 10-channel USB audio, dual-core rendering) kept intact.
- **Android companion app (`clients/android/`)**: live dashboard matching the FM-1's colors and layout, full Akai APC Key 25 MK2 pad/LED/knob/keyboard bridge, scene & pattern management (including hold-to-clone and delete guards), drum step sequencer, and automatic USB/BLE transport switching.

## Building

Clone with submodules (`base/` and `base/bsp/`):

```sh
git clone --recursive https://github.com/gabrii/fm1-loom-control.git
```

- **Firmware**: see [`BUILDING.md`](BUILDING.md) — e.g. `./build.sh --release 0.35-rc1` (host tests: `./build.sh --host && python3 tests/host/controller_test.py`).
- **Android app**: open `clients/android/` in Android Studio or run `cd clients/android && ./gradlew assembleDebug`.

## Licensing & Credits

Built on [LOOM-8](https://github.com/charlesvestal/fm1-loom) by Charles Vestal, [fm1-base](https://github.com/charlesvestal/fm1-base), and [felucca-bsp](https://github.com/hugelton/felucca-bsp) (from [Felucca](https://github.com/hugelton/Felucca) by Leo Kuroshita / Hügelton Instruments). See [`LICENSING.md`](LICENSING.md) for full upstream credits and per-file provenance; the firmware as a whole is **GPL-3.0-only** ([`COPYING`](COPYING)), with most files individually **MPL-2.0** ([`LICENSE`](LICENSE)).
