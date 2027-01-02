# SPOOL-8 in a browser

The same app as on Android and the iPhone, as a page: its engine, protocol and screens are [`../shared`](../shared/), in Kotlin,
compiled to WebAssembly. What is the browser's own (Web MIDI for the cables, Web Bluetooth for the FM-1) is in
`../shared/src/wasmJsMain/`, and here are its build script and this.

## What works where

| | FM-1 and APC over USB | FM-1 over Bluetooth |
|---|---|---|
| **Chrome, Edge** on Windows, macOS, Linux, ChromeOS | yes | yes (on Linux it may have to be switched on: `chrome://flags`, Web Bluetooth) |
| **Firefox** on a computer | yes, after its own question | no |
| **Safari** | no | no |

It is for computers only. On a phone or a tablet the page says so, sends people to [the app](https://gabrii.com/spool/#app) and loads
nothing else.

- **The first time**, press `ALLOW MIDI` and say yes to the browser. It remembers that, and links by itself from then on.
- **Bluetooth** has to be chosen again after the page is loaded again: `CHOOSE FM-1` in Devices opens the browser's own list. While
  the page is open the link comes back by itself.
- **It goes on in the background**, behind other tabs and windows, as long as the page is open. Keep it in view while it installs.
- **As an app**: the browser's Install button puts it in a window of its own. It opens without a network after the first visit.
- **On Windows** only one program at a time can use a MIDI device: close the DAW if the FM-1 or the APC doesn't show.
- Keyboard: `Space` play, `R` record, `1`–`8` tracks, arrows and `Shift` as on the APC, `Esc` closes. The right mouse button keeps a
  pad held, to tap another one meanwhile; the wheel turns a knob.

## Build

It needs a JDK and the Android SDK (the Gradle project is [`../android`](../android/)); Kotlin fetches the rest.

```sh
clients/web/build.sh            # clients/web/build/app: files for any web server, with https
clients/web/build.sh serve      # and serves it at http://localhost:8018
```

`tools/publish_installer.sh` puts it at <https://gabrii.com/spool/app/> with a release's site.

The page asks nothing of other servers, and a rule in `index.html` holds it to that. So the symbols that the app's font lacks are a
font of ours: `tools/gen_app_symbols.py` draws it, and says when a text has one that isn't there yet.

## Test

```sh
cd clients/android && ./gradlew :shared:wasmJsBrowserTest       # the shared tests and the browser's own, in Chrome without a window
```

**Without the devices**, on a Mac: `clients/ios/standin/standin.sh mac` makes a stand-in FM-1 (the real firmware, from
`./build.sh --host`) and APC that the page sees as if they were plugged in, like every other program on the Mac with MIDI. More
about it in [`../ios/README.md`](../ios/README.md#test-without-the-devices).
