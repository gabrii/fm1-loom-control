package com.gabrii.spool8.update

import com.gabrii.spool8.mirror.MirrorEdition
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * The list of releases on the site, one JSON file with its signature beside it. [releases] has the newest first. A later
 * [format] may have more in it, which is skipped; one this app can't read has a number above [FORMAT].
 * tools/release_list.py makes it, and reads this file's numbers.
 */
@Serializable
data class ReleaseList(
    val format: Int,
    /** Goes up whenever anything in the list changes: an app never goes back to a list with a lower one. */
    val serial: Int,
    val releases: List<Release>,
) {
    companion object {
        const val FORMAT = 1

        /** The most bytes a file of a release can have. */
        const val MAX_FILE = 4_000_000

        /** And the list itself: some 500 releases. */
        const val MAX_LIST = 1_000_000
    }
}

@Serializable
data class Release(
    /** What people call it, "0.48". */
    val version: String,
    /** Goes up by at least one with every release, and says which of two is newer. */
    val build: Int,
    /** What an app must know to play on it and draw its pages: [AppInterface]. */
    @SerialName("interface") val interfaceNumber: Int,
    /** "2027-01-31" */
    val date: String,
    /** What is new, a sentence each. */
    val notes: List<String> = emptyList(),
    val standard: EditionFiles,
    val card: EditionFiles,
) {
    fun filesOf(edition: MirrorEdition): EditionFiles = if (edition == MirrorEdition.SD_CARD) card else standard
}

@Serializable
data class EditionFiles(
    /** The package the FM-1 installs. */
    val firmware: HostedFile,
    /** Its fonts and pictures, written after the package when the FM-1 has others. */
    val resources: HostedFile,
    /** Its pages, for the app to draw (the mirror's core as WebAssembly). */
    val core: HostedFile,
    /**
     * LOOM-8's own sounds, which a first install has to bring too: the standard edition's bank as one image, the SD's a file each
     * for the card. None in a list from before they were in it.
     */
    val sounds: List<SoundFile> = emptyList(),
)

/** [name] is what the card calls it, "orch hit.wav". */
@Serializable
data class SoundFile(val name: String, val file: HostedFile)

/** [path] is from the list's own address, and stays under it: names of letters, digits, dots, dashes and underscores. */
@Serializable
data class HostedFile(val path: String, val size: Long, val sha256: String)

/**
 * The firmware and the app's side of each other, as one number: the core's functions and drawing words (clients/mirror/core)
 * and what the app needs of LCP. A change that an app from before can't play with or draw raises it.
 */
object AppInterface {
    const val OLDEST = 1
    const val NEWEST = 1
}
