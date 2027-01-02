# SPOOL-8 on Google Play

What to give Google for the app's page and its forms, in the order the Play Console asks. The pictures are in this folder. Google
changes its questions now and then: where one reads differently, what the app does is at the end of this page.

## Before the first upload

1. Publish the site, for <https://gabrii.com/spool/privacy/> to be there. Google checks the address, and the app's Settings link to it.
   The page, the texts here and the app go out together: each says what that release's app does.
2. Build and sign the app: `clients/android/play.sh`. It asks for the keystore's password and makes
   `clients/android/build/play/spool-8-VERSION.aab`. Every upload needs a higher `versionCode` than the one before.
3. **Create app** in the Play Console: name `SPOOL-8`, language English (United States), App, Free. The package name,
   `com.gabrii.spool8`, comes from the file and can't be changed afterwards.
4. Before anybody installs it, give Google the key that signs the APK of our releases: Protected with Play → Play Store distribution →
   Play app signing → Change key, and follow its steps with the same keystore. Then the APK and the app from Google Play update one
   another. With a key of Google's own, people with the APK would have to uninstall it first. It can only be changed before the first open
   test or production release.
5. Internal test first (up to 100 people, by e-mail address), then the closed test, whose testers are the members of
   <https://groups.google.com/a/gabrii.com/g/spool-8-testers>: 12 people for 14 days in a row, which a new personal account needs before
   it can apply for production.

## Store listing

**App name** (30 characters at most)

    SPOOL-8

**Short description** (80 at most)

    Your M-VAVE FM-1's screen, knobs and steps on your phone or tablet, live.

**Full description** (4000 at most)

    SPOOL-8 puts your M-VAVE FM-1 on your phone or tablet: its screen, its knobs, its tracks and its steps, large and live while you play.

    WHAT YOU NEED
    • An M-VAVE FM-1 with the SPOOL-8 firmware, made from Charles Vestal's LOOM-8. Install it from the app with a USB cable, or from a computer at gabrii.com/spool. Both back up your projects first.
    • Bluetooth, or a USB cable.
    Without an FM-1 you can look around and read the guide, but there is nothing to control.

    THE FM-1'S SCREEN, SHARP AT ANY SIZE
    Whatever page the FM-1 is on shows in the app, drawn again for your screen: steps, envelopes, filters, waveforms and the mixer. Swipe to the next page, or tap its name.

    EVERY TRACK AT A GLANCE
    All eight tracks with their level, pattern and sound. Solo and mute each one with a tap. Tap a sound to choose another from the list, or a knob to set it.

    PLAY WITH A CONTROLLER
    Plug an Akai APC Key 25 MK2 into your phone or tablet and it plays the FM-1, even when the FM-1 is linked over Bluetooth:
    • scenes and patterns on the pads, lit in the tracks' colors
    • step sequencers for tracks and drums
    • the eight knobs on the FM-1's, and the keys to play
    • copy, delete and undo from the pads
    It goes on working while the screen is off or you use another app.

    MORE ROOM ON A TABLET
    The controller's 40 pads and its buttons are on the screen too, so you can play scenes, steps and drums without having one.

    THEMES OF YOUR OWN
    Change the colors and see the FM-1's pages in them at once. Put your theme on the FM-1, and share it as a line of text.

    A GUIDE THAT SHOWS YOU HOW
    An animated guide shows what each pad, button and knob does.

    PRIVATE AND OPEN
    No account, no ads and no analytics. It uses the internet only to get SPOOL-8's releases from gabrii.com. The source is on GitHub: github.com/gabrii/SPOOL-8

    Installing custom firmware on your FM-1 is at your own risk. SPOOL-8 is an independent project, not affiliated with M-VAVE, Akai or LOOM-8. FM-1 and APC Key 25 are trademarks of their owners.

**Category**: Music & Audio. **Website**: `https://gabrii.com/spool`. **E-mail**: `me@gabrii.com`, which everybody sees. **Phone**: leave
it empty.

**Release notes** of the first version

    The first version on Google Play. It needs the SPOOL-8 firmware on your FM-1, and can install it with a USB cable. More at gabrii.com/spool

### Pictures

| File | Where | Its description (alt text, 140 at most) |
| --- | --- | --- |
| `icon.png` | App icon, 512 × 512 | |
| `banner.png` | Feature graphic, 1024 × 500 | A phone with the app's step sequencer in front of a drawing of the FM-1 |
| `phone-1-steps.png` | Phone | The steps of a drum kit playing, with all eight tracks beside them |
| `phone-2-filter.png` | Phone | The filter of a pad sound, as a curve with its four knobs |
| `phone-3-mix.png` | Phone | The mixer, with the level of every track |
| `phone-4-knobs.png` | Phone | The FM-1's eight knobs in large letters |
| `phone-5-presets.png` | Phone | Choosing a sound from the list of presets |
| `phone-6-sample.png` | Phone | The waveform of a piano sample, with where it starts and ends |
| `phone-7-scenes.png` | Phone | The eight tracks of the scene that plays, and the scenes of the song |
| `phone-8-guide.png` | Phone | The animated guide to the controller's pads and knobs |
| `tablet-1-scenes.png` | 7-inch and 10-inch tablet | On a tablet: tracks, knobs, and pads with scenes |
| `tablet-2-steps.png` | 7-inch and 10-inch tablet | On a tablet: a drum's steps on the pads |
| `tablet-3-drums.png` | 7-inch and 10-inch tablet | On a tablet: the drums of a kit on the pads |
| `tablet-4-mix.png` | 7-inch and 10-inch tablet | On a tablet: the mixer across the whole screen |

They are the release app itself, in Android's emulator, linked to SPOOL-8 running in its simulator. `tools/make_mark.py` draws the icon, and `banner.py` the banner.

## App content

**Privacy policy**: `https://gabrii.com/spool/privacy/`

**Ads**: no.

**Sign-in details** (app access): everything works without signing in. If there is room for a note:

    There is no account. The app controls a hardware synthesizer, the M-VAVE FM-1, over Bluetooth or USB, and shows OFFLINE until one is linked. Without one you can open every menu, the settings and the guide (the ? button). The video shows it linked to an FM-1: [link]

**Content rating**: the category for all other app types, neither a game nor a social app. Every answer is no: no violence, sex, bad language, drugs or
gambling, nobody meets or writes to anybody in it, no location is shared, nothing is sold, and it isn't a browser.

**Target audience**: 13 and older (13–15, 16–17, 18 and over). Younger groups bring Google's rules for children's apps with them. It
wouldn't attract children without meaning to.

**Data safety**: does the app collect or share any of the required user data types? No. With that there are no more questions. (Google counts as
collected what leaves the device. The settings, the FM-1's Bluetooth address, and the backups, projects and themes saved in the app stay on it, unless the
person shares one. What goes to the FM-1 is notes, knobs, themes, the firmware they install and what they put back on it. From gabrii.com the app only gets files, SPOOL-8's
releases, and it sends nothing about the person. GitHub, which hosts them, sees the address of the connection, as of any web page; Google asks about
an address by what it's used for, such as finding out where somebody is, and the app and its developer use it for nothing.)

**Advertising ID**: not used. **News**, **health**, **financial features**, **government app**: no to each.

**Foreground service permissions**: one, *Connected device*.

- What it is for:

      The app links a hardware synthesizer (M-VAVE FM-1, over Bluetooth LE MIDI or USB MIDI) with a USB MIDI controller (Akai APC Key 25 MK2). The service carries notes, knob turns and pad lights between them, live. When the user leaves the app in the middle of an install, a backup or a copy of a project, it finishes that. It starts when the user opens the app and links a device, or begins one of those, shows as a notification, and ends with Stop Bridge, there or in the app.

- If the system starts it later:

      The controller stays silent and dark: what the user plays on it doesn't reach the synthesizer. An install can be cut off when the user leaves the app.

- If the system interrupts it:

      The music stops responding in the middle of a performance: keys and pads do nothing, and a note that is held can go on sounding. An install, a backup or a copy is cut off and has to be started again.

- Video: a link to one on YouTube, unlisted is fine. Google wants to see the device linked inside the app, not in Android's settings, and
  then used. About 45 seconds, phone, FM-1 and APC in one picture:
  1. Open the app. It says OFFLINE.
  2. Tap the link button at the top right, and in Devices link the FM-1 over Bluetooth, until it says LINKED.
  3. Plug in the APC: it says READY.
  4. Back on the first screen, press play on the APC, tap a pad and turn a knob: the FM-1 and the app follow.
  5. Go to the phone's home screen, pull down the notification, and play on: the APC still plays the FM-1.
  6. Tap Stop Bridge in the notification: it lets go.

## What the app does, for any other question

- Internet permission, only to get the list of SPOOL-8's releases, and the files of the one that is installed or runs on the FM-1, from gabrii.com. No account, no
  ads, no purchases, no analytics, no code of other companies but Google's and JetBrains' libraries for the screens.
- It asks for Bluetooth (`BLUETOOTH_SCAN`, never for location, and `BLUETOOTH_CONNECT`) and notifications. Location is asked for only on
  Android 11, which wants it for any Bluetooth search.
- It keeps its settings, the name and Bluetooth address of the last FM-1, and the backups, projects and themes saved in it on the device. These
  three are not in Google's backup of the phone, nor moved to a new one. They are gone when the app is removed, and the person can save or
  share each as a file, a theme as a line of text too. It reads the clipboard only when they press Paste to add a theme.
- For Android 11 and later, phones and tablets, 64-bit and 32-bit ARM. It is made for Android 17 (API 37), and its native code is ready
  for 16 KB memory pages.

## To settle before everybody can find it

- **The name.** LOOM-8 is Charles Vestal's project, and Google takes apps down that could be mistaken for somebody else's. SPOOL-8 is a name
  of its own, and the description says what it is made from: keep both so.
- **The pictures**: look at them again when the app's first screen changes.
- **The texts** are of the app that installs the firmware and keeps backups and projects: change the listing when that one is published, not
  before.
