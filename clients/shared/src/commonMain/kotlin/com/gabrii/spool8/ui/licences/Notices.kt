package com.gabrii.spool8.ui.licences

/**
 * Something in the app that others made, or that says where its source is. Its terms, as they want them passed on, are [file] of
 * composeResources. [groups]: the build's libraries it speaks for, by how their groups start.
 */
internal class Notice(val name: String, val licence: String, val what: String, fileName: String, val groups: List<String> = emptyList()) {
    val file: String = "files/$fileName"
}

/** All of them, whichever app this is. */
internal val NOTICES = listOf(
    Notice("SPOOL-8", "Mozilla Public License 2.0", "This app, and the FM-1's screens in it", "SPOOL-8.txt"),
    Notice("Sound engines in the firmware", "MIT License", "In the code that draws the FM-1's screens", "Firmware-MIT.txt"),
    Notice("M-Flasher, m-bootloader", "MIT License", "Full backups", "M-Flasher-MIT.txt"),
    Notice("wasm3", "MIT License", "The screens of other versions, on Android and iPhone", "wasm3-LICENSE.txt"),
    Notice(
        "Kotlin, Compose, AndroidX", "Apache License 2.0", "What the app is made with", "Apache-2.0.txt",
        listOf("androidx.", "com.google.guava", "org.jetbrains", "org.jspecify"),
    ),
    Notice("Parts of Kotlin", "BSD, MIT and fdlibm's licenses", "Time, numbers and mathematics", "Kotlin-parts.txt"),
    Notice("js-joda", "BSD License", "Dates, in the browser", "js-joda-BSD.txt"),
    Notice("Emscripten, musl", "MIT License", "In the browser", "Emscripten-MIT.txt"),
    Notice("Barlow Semi Condensed", "SIL Open Font License 1.1", "The letters of the app and of the FM-1's screens", "Barlow-OFL.txt"),
    Notice("Terminus", "SIL Open Font License 1.1", "Letters on the FM-1's screens", "Terminus-OFL.txt"),
    Notice("Skia", "BSD License", "Draws the app, on iPhone and in the browser", "Skia-BSD.txt"),
    Notice("HarfBuzz", "MIT License", "Text, with Skia", "HarfBuzz-MIT.txt"),
    Notice("ICU", "Unicode License", "Text, with Skia", "ICU-Unicode.txt"),
    Notice("FreeType", "FreeType License", "Letters, in the browser", "FreeType-FTL.txt"),
    Notice("libjpeg-turbo", "IJG and BSD Licenses", "Pictures, with Skia", "libjpeg-turbo.txt"),
    Notice("libpng", "PNG Reference Library License 2", "Pictures, with Skia", "libpng.txt"),
    Notice("libwebp", "BSD License", "Pictures, with Skia", "libwebp-BSD.txt"),
    Notice("Adobe DNG SDK", "DNG SDK License", "Pictures, on iPhone", "DNG-SDK.txt"),
    Notice("Expat", "MIT License", "With Skia", "Expat-MIT.txt"),
    Notice("zlib", "zlib License", "With Skia", "zlib.txt"),
)

/**
 * A notice's paragraphs: each as wide as the screen, not as the file's lines are, and without the rules drawn between them, which a
 * screen reader would spell out.
 */
internal fun paragraphsOf(notice: String): List<String> {
    val all = mutableListOf<String>()
    var goesOn = false
    for (raw in notice.lineSequence()) {
        val line = raw.trim().removePrefix("#").trim().replace(SPACES, " ")
        if (line.all { it in RULES }) {
            goesOn = false
            continue
        }
        if (goesOn && !NEW_LINE.matches(line)) all[all.lastIndex] += " $line" else all += line
        // (a short line ends there: a name, a title)
        goesOn = line.length >= FULL_LINE
    }
    return all
}

private const val RULES = "-=_*"
private const val FULL_LINE = 48
private val NEW_LINE = Regex("""([*•o-]|\(?[0-9a-z]{1,2}[.)]|Copyright(?= [(©0-9])|\([cC]\)) .*""")
private val SPACES = Regex(" {2,}")
