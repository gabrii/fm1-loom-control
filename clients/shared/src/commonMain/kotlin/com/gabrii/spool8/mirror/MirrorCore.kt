package com.gabrii.spool8.mirror

/**
 * The FM-1's own pages (clients/mirror): they draw from the values the FM-1 sends, as a list of shapes and texts
 * ([MirrorPicture]) instead of pixels. There is one for each edition of the firmware, and it has one FM-1's state: it's used
 * from one thread, the engine's. The app has those of its own version built in ([loadMirrorCore]), and can open any other
 * release's ([openMirrorCore]).
 */
interface MirrorCore {
    /** The build number of the firmware that it's of. Null for one that was opened: who did knows. */
    val build: Int? get() = null

    /** Forgets everything: the FM-1's next MSG_MIRROR_INFO starts it, and one while it runs only sets its clock. */
    fun reset()

    /** A message of the mirror's: its number, and what follows it. */
    fun feed(msg: Int, body: ByteArray): Fed

    /** Draws what changed: how many of [list]'s words are this frame's. Less than 0: it has failed, and does nothing any more. */
    fun frame(nowMs: Long): Int
    val list: ShortArray

    /** What to ask the FM-1 for next (the arguments of a CMD_WATCH), until it's null. */
    fun ask(): ByteArray?

    /** Parts of the screen that still wait for their values? */
    fun isWaiting(): Boolean

    /**
     * The next [frame] is all of page [page] (0 to [SAMPLES] - 1) with a made-up song on it, in the theme of these 48 bytes
     * ([com.gabrii.spool8.theme.FmTheme.toBytes]): there need be no FM-1. [reset] ends it. False for a release's, which can't.
     */
    fun sample(page: Int, theme: ByteArray): Boolean = false

    /** Gives back what it took. It isn't used after this. */
    fun close() = Unit

    enum class Fed { WAITING, RUNNING, OTHER_FIRMWARE, FAILED }

    companion object {
        /** The most words a frame can have (core/gfx_list.h GL_MAX). */
        const val LIST_MAX = 24576

        /** The pages that there is a made-up song on (core/api.h MIR_SAMPLES): the steps, the mix, a sound. */
        const val SAMPLES = 3
    }
}

/** What the C functions give back (core/api.h). */
internal fun fedOf(state: Int): MirrorCore.Fed = MirrorCore.Fed.entries.getOrElse(state) { MirrorCore.Fed.FAILED }

/** The edition of the firmware an FM-1 runs: their pages are not the same. */
enum class MirrorEdition { STANDARD, SD_CARD }

/**
 * Gives [then] the app's own core for [edition], or null where this build of the app has none. A browser fetches it first, so
 * [then] may be called later (on the same thread).
 */
internal expect fun loadMirrorCore(edition: MirrorEdition, then: (MirrorCore?) -> Unit)

/**
 * A release's core out of its .wasm file, or null when that isn't one. Only ever for a file that the list of releases names, with
 * the SHA-256 it has there ([SiteCores]). It's opened beside the engine's loop.
 */
internal expect suspend fun openMirrorCore(file: ByteArray): MirrorCore?
