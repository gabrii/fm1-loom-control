---
name: release-spool-8
description: >-
  Build, package, and publish a SPOOL-8 release: Standard and SD Card firmware
  packages, signed Android APK, SHA256SUMS, GitHub Release under the spool-* tag convention,
  and the updated GitHub Pages site. Use when the user asks to cut or publish a
  new SPOOL-8 release.
---

# Release SPOOL-8

Follow this runbook to publish a complete **SPOOL-8** release (firmware + Android APK + GitHub Release + site).

> **Execution, Review & Release Ownership:** Delegate mechanical builds, APK compiles, checksums, and flashing to **fresh single-use cheaper subagents** *(Antigravity: `flash`; Claude Code: **Haiku** for builds/verification/flashing, **Sonnet** for routine edits)*. The main/stronger model *(Antigravity main model; Claude Code **Opus**)* reviews all build sizes/checksums and authors the release notes. Whenever restoring FM-1 backups over USB, use `tools/perf/verify_hw.py` (`FM1B_AUTO_RESTORE=1` restorer, zero physical `SEL` presses — never enable `FM1B_AUTO_RESTORE` in release builds).

## Naming & Tag Convention

- **Version string:** `<upstream_ver>` (e.g. `0.43`) or `<upstream_ver>-rc<N>` for pre-releases (e.g. `0.43-rc1`).
- **New apps for the same firmware:** `<upstream_ver>-<N>` (e.g. `0.45-2`). Its firmware files are the last release's own, neither built again nor
  changed (compare them with its `SHA256SUMS`); the APK and the IPA are new and carry the release's name; the site is
  `tools/publish_installer.sh 0.45 0.45-2`.
- **Git tag:** **`spool-<version>`** (e.g. `spool-0.48`). Until 0.47-3 they were `lc-<version>`, with the name LOOM-8 Control: those tags, releases and
  files stay as they are, and the site reads both.
  - **Never** use a `v*` tag on `gabrii/SPOOL-8` — `v[0-9]*` triggers upstream's `.github/workflows/release.yml`.
- **Release title:** `SPOOL-8 <version>`.
- Always pass the exact `<version>` string to `./build.sh --release <version>` because `<version>` is embedded inside `loom.bin` (`VERSION 0.43`).
- **Files:** the build's are called `loom-*`, after upstream's `name` in `app/fm1.toml`; a release's are `spool-8-<version>.fwsc`, `spool-8-sd-<version>.fwsc`, each
  with its `-res.bin`, and `spool-8-<version>.apk` (step 4 copies them under these names).

- **Build number** (`SPOOL_BUILD`): goes up by at least one with every release whose firmware is new, and is how the app knows which of two is
  newer. `tools/release_list.py` refuses one that didn't.
- **Interface number** (`SPOOL_INTERFACE` in `app/app.h`, with `AppInterface.NEWEST` in the app): a new engine raises it, as
  does any change that an app from before can't play with or draw.

## The Releases the App Finds

The app installs and updates from <https://gabrii.com/spool/releases/>: `releases.json`, its signature `releases.sig`, and a folder a version
with its six files, about 2.1 MB (both editions' package, resource region and pages for the app to draw). Beside them is `sounds/`, LOOM-8's own
sounds for a first install (1 MB), which the releases share: a file is added only when a sound changed. `tools/publish_installer.sh` keeps what is there, adds the release, signs and checks the list. What is published there never changes and never goes: an app finds an older FM-1's pages there.
So a mistake in a release is put right with a new one, never with other files under the same version. The folder stays at that address for good: apps
have it built in.

**The key** signs that list, so that nobody else's is taken. Until there is one, `RELEASE_KEYS` in `Signature.kt` is empty, nothing is signed, and
the tools say so in a warning but go on. An app without a key trusts whatever gabrii.com sends it over https: whoever can write to the site could
offer everybody a firmware of their own, which is as much as the site's own installer trusts. An app stays so until it is updated, so the key is
best made before the first release that many people get. It is made once, by the user, in their own terminal, never by an agent:

```sh
tools/release_key.py make /Volumes/STICK/spool-8-key.pem   # into the login keychain, and a copy to keep offline (or print it)
```

It prints a line: put it in `RELEASE_KEYS` in `clients/shared/src/commonMain/kotlin/com/gabrii/spool8/update/Signature.kt` and commit that (it is the
public half). From then on signing asks nothing while the Mac is unlocked. In plain words, the risk: any program that runs as the user on this
Mac, an agent's too, can read the key and sign with it, and push to the site as `gh` is signed in. So the key guards against whoever gets hold of
the site or the network, not of this Mac. `tools/release_key.py --help` says what to do when the key is lost, or may have got out. Never print or read the private half, in a terminal or in a file.

With its line in `RELEASE_KEYS`, the next `tools/publish_installer.sh` signs the list that is there. From then on apps with the key take no list
without it, and apps from before go on with the signed one. Publish the site in the same hour as the first APK with the key: until then that APK
finds the list unsigned, and offers nothing. There is no way back to an empty `RELEASE_KEYS`: `tools/release_key.py apps` and the script refuse a
source that has no key for a list that is signed already.

## Environment Defaults

```sh
export PATH="/Users/gab/.pyenv/versions/3.11.5/bin:$PATH"
export PYTHON=/Users/gab/.pyenv/versions/3.11.5/bin/python
export AC79_SDK=/Users/gab/side/fm1-loom-controller/base/.toolchain/ac79-sdk
export UPKR="$HOME/.cargo/bin/upkr"
export HW_PY=/Users/gab/g22/base/.venv/bin/python
```

## Step-by-Step Release Procedure

### 1. Verify Clean `loom-control` Branch

```sh
cd /Users/gab/side/fm1-loom-controller
git checkout loom-control
git pull --ff-only origin loom-control
git status --short   # must be clean
git push origin loom-control
```

### 2. Build Both Release Firmware Packages (SD Card + Standard)

Restore `app/web/install/firmware.json` & `app/web/install/card/firmware.json` around release builds so the working tree stays clean:

```sh
VER="0.43"   # replace with target version

./build.sh --card --release "$VER"
UPKR="$UPKR" sh base/tests/boot_pack_test.sh "$PWD/app/build"

./build.sh --release "$VER"
UPKR="$UPKR" sh base/tests/boot_pack_test.sh "$PWD/app/build"

git checkout -- app/web/install/firmware.json app/web/install/card/firmware.json 2>/dev/null || true
```

Verify the 4 firmware outputs exist and record their identities (`FM-1_1000XXXX`, `FM-1_1600XXXX`), Flash/SRAM sizes, and `FM1B_BUILD` ID from the build logs:
- `app/build/loom-$VER.fwsc` + `app/build/loom-$VER-res.bin`
- `app/build/loom-card-$VER.fwsc` + `app/build/loom-card-$VER-res.bin`

### 3. Build, Sign & Verify the Android Release APK

Before any app is built to be published (the APK, Google Play's bundle, TestFlight's build, the one for a browser), this has to pass:

```sh
"$PYTHON" tools/release_key.py apps
```

`clients/android/play.sh` and `clients/ios/testflight.sh` run it themselves. Follow the `build-android-apk` skill (`clients/android/app/build/outputs/apk/release/app-release.apk`). The user types the
keystore password: start the signing command in a terminal tab **and open that tab for them** (`mcp__terminal__run_in_terminal`, then at once
`mcp__ccd_view__show_pane` with `pane: "terminal"` and its `tab_id`). Before packaging, verify:
- File timestamp is newer than the latest Kotlin edits.
- `apksigner verify --print-certs` succeeds.
- `shasum -a 256 <apk>` differs from the previous release's APK.

For Google Play, `clients/android/play.sh` builds the app bundle and asks for the keystore password as above; the user uploads it in the
Play Console. `clients/android/play/README.md` has the store's texts and pictures and the answers to Google's forms.
Once Google approves the closed test, put its address in `GOOGLE_PLAY_TEST` in `tools/make_installer_pages.py` (it's in the comment there)
and publish the site again: Android's button then says how to join the test, with the APK as the second choice. `GOOGLE_PLAY`, for when the
app is in the store, goes before it.

The iPhone and iPad app goes to TestFlight with `clients/ios/testflight.sh`, once the user says so: it uploads to their App Store Connect
account. A build there works for 90 days, and App Store Connect takes the next build number by itself if `Config.xcconfig`'s is used.
The site's iPhone button, `README.md` and `clients/ios/README.md` have the public invite, which gives the latest build of its group:
the user adds each new one to that external group in App Store Connect, at the latest when the one before is 90 days old. A new
invite goes in `TESTFLIGHT` in `tools/make_installer_pages.py`, with its QR code in `tools/installer_page/testflight.svg`.

### 4. Assemble Release Assets, Tag, and Publish GitHub Release

```sh
REL_DIR="/tmp/spool-release-$VER"
APK_PATH="clients/android/app/build/outputs/apk/release/app-release.apk"

rm -rf "$REL_DIR" && mkdir -p "$REL_DIR"
cp "app/build/loom-$VER.fwsc" "$REL_DIR/spool-8-$VER.fwsc"
cp "app/build/loom-$VER-res.bin" "$REL_DIR/spool-8-$VER-res.bin"
cp "app/build/loom-card-$VER.fwsc" "$REL_DIR/spool-8-sd-$VER.fwsc"
cp "app/build/loom-card-$VER-res.bin" "$REL_DIR/spool-8-sd-$VER-res.bin"
cp "$APK_PATH" "$REL_DIR/spool-8-$VER.apk"

(cd "$REL_DIR" && shasum -a 256 \
  "spool-8-$VER.fwsc" "spool-8-$VER-res.bin" \
  "spool-8-sd-$VER.fwsc" "spool-8-sd-$VER-res.bin" \
  "spool-8-$VER.apk" > SHA256SUMS)

git tag -a "spool-$VER" -m "SPOOL-8 $VER"
git push origin "spool-$VER"

# Add --prerelease for -rc releases; omit for stable releases.
# Note: avoid bare "#N" commit indices in notes so GitHub does not auto-link unrelated issues.
gh release create "spool-$VER" \
  -R gabrii/SPOOL-8 \
  --verify-tag \
  --title "SPOOL-8 $VER" \
  --notes "<release notes covering upstream changes, LCP adaptations, Android changes, and asset list>" \
  "$REL_DIR/spool-8-$VER.fwsc" \
  "$REL_DIR/spool-8-$VER-res.bin" \
  "$REL_DIR/spool-8-sd-$VER.fwsc" \
  "$REL_DIR/spool-8-sd-$VER-res.bin" \
  "$REL_DIR/spool-8-$VER.apk" \
  "$REL_DIR/SHA256SUMS"

rm -rf "$REL_DIR"
```

Verify the published release shows all 6 assets and zero leftover drafts:

```sh
gh release list -R gabrii/SPOOL-8
gh release view "spool-$VER" -R gabrii/SPOOL-8 --json tagName,name,isPrerelease,assets
```

### 5. Publish the Site (gabrii.com/spool)

After the release, as the page links to its APK (the script checks that it's there), and from its tag's source, as the pages that the app draws are
built here. The app in a browser goes with it, to <https://gabrii.com/spool/app/>:

```sh
clients/web/build.sh
cat > build/notes.txt <<'N'
What is new, for who updates from the app: a short sentence a line, two to five of them.
N
NOTES=build/notes.txt ./tools/publish_installer.sh "$VER"
```

It prints the release's build number, the size of `releases/` against its limit, and the key that the list is signed with, or that it isn't. From here on every app
offers the release. Ten minutes later, when GitHub's cache has let go of the list from before, check what the apps get:

```sh
"$PYTHON" tools/release_key.py check
curl -fsS https://gabrii.com/spool/releases/releases.json | cmp - build/site_releases/releases.json && echo "the site has this list"
```

A wrong word in the notes: the same command again with the new `NOTES`, which changes the list alone.

Between releases the first and the last command, with the last release's `VER` and without `NOTES`, publish a changed page or browser app alone. The packages in
`app/build/` have to be that release's own: compare their sums with its `SHA256SUMS` first (their names differ).

**The privacy page goes with the app.** `tools/installer_page/privacy.html` and the texts in `clients/android/play/README.md` say what this tree's app
does: that it gets releases from gabrii.com, that backups and projects stay on the device, and that Android leaves them out of its backup and iOS is
asked to. Only `tools/publish_installer.sh` puts the page on the site, whatever it's run for, a changed page between releases too. So as long as no
APK and no TestFlight build with all of that is out, don't run it from a tree with that text, and once it is, publish the site on the same day, with
that day in the page's "In force since", and only then change the Play listing. When an app keeps, sends or asks for something new, its text changes
in the same pull request.

Its Features page (`tools/installer_page/features.html`) lists what this fork adds to LOOM-8: bring it up to date with the README's
"Differences From Upstream" and with this release's changes, and take out of "Fixes" what upstream has fixed since. When the look of
the FM-1's screens has changed, record the ones that both pages play again: `node tools/installer_page/make_screens.mjs` (its first
lines say what to build before).

It goes to the folder `spool/` of [gabrii/gabrii.github.io](https://github.com/gabrii/gabrii.github.io), which GitHub Pages serves as gabrii.com. The folder `loom/`, its address until 0.47-3, gets a page for each of the site's that goes on to the new one (`tools/forward_site.py`). This repository's own `gh-pages` branch only sends the address the page had until 0.45, <https://gabrii.github.io/fm1-loom-control/>, on to it: leave it as it is.

The page, <https://gabrii.com/spool/>, connects, backs up (step 2, with the backup page's own code) and installs: it writes `spool-8-$VER.fwsc` or `spool-8-sd-$VER.fwsc` (the person picks) over any firmware, checks the resource region (`loom-$VER-res.bin`, `loom-card-$VER-res.bin`, beside the packages in `app/build/`) and adds LOOM-8's sounds with upstream's own steps (`app/web/install_app.js`, `install_card.js`). Beside it, `manual/` is this tree's `docs/MANUAL.md` as a page (publish again after changing it), `changes/` is every release's notes without their Install and Files sections (publish again after editing them), and `samples/`, `samples/card/` and `backup/` are upstream's pages from this tree under our header, so publish from a tree whose backup format (`APP_BACKUP_VERSION`) and `PROJ_FORMAT` are the release's. It says "Updated to `$VER` on" the day the release was published. Once the app is in a store, put its address in `GOOGLE_PLAY` or `APP_STORE` in `tools/make_installer_pages.py`: the page's Android and iPhone buttons follow. Its source is `tools/installer_page/`; test it with `node tests/host/installer_page_test.mjs`. Both packages must carry their resource region (every `--release` build does).

### 6. Optional: Flash & Sanity-Check Attached FM-1

```sh
"$HW_PY" base/tools/fm1_install.py --info
"$HW_PY" base/tools/fm1_install.py --yes "app/build/loom-$VER.fwsc"
"$HW_PY" base/tools/fm1_remote.py crashes   # expect: crashes: none saved
```

After reboot, send a non-destructive LCP v1 `HELLO` (`F0 7D 4C 50 01 01 01 1F 00 43 F7`) and clean `BYE` (`F0 7D 4C 50 01 13 02 F7`) over USB-MIDI to verify `HELLO_REPLY` reports the expected firmware version and detaches cleanly.
