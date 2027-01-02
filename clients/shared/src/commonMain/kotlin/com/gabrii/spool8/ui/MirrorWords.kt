package com.gabrii.spool8.ui

import com.gabrii.spool8.engine.LinkStatus
import com.gabrii.spool8.mirror.MirrorFacts
import com.gabrii.spool8.mirror.MirrorStatus
import com.gabrii.spool8.ui.update.words
import com.gabrii.spool8.update.UpdateSign

/** What decides whether the FM-1's screen can be shown, and what stands in its place ([mirrorSays]) while it can't. */
internal data class MirrorCase(
    val status: MirrorStatus,
    val link: LinkStatus,
    /** A cable or Bluetooth has it, or is about to. */
    val isConnected: Boolean,
    /** The person stopped the bridge. */
    val isStopped: Boolean = false,
    /** An install or a copy has the FM-1 to itself. */
    val isBusy: Boolean = false,
    /** ([isBusy]) It is only asked what it waits for. */
    val isOnlyAsked: Boolean = false,
    /** What there is to install on it, put off or not. */
    val sign: UpdateSign? = null,
    /** The FM-1's last screen is still here. */
    val hasPicture: Boolean = false,
)

internal enum class MirrorAction { DEVICES, FIRMWARE, TRY_AGAIN, NEWER_APP }

/** One thing, and one to do about it where there is one. With no [body] it passes by itself. */
internal data class MirrorSays(
    val title: String,
    val body: String? = null,
    val action: MirrorAction? = null,
    /** On [action]'s button. */
    val button: String = "",
    /** It has to last this long to be said: most of what passes before a screen comes is over sooner. */
    val afterMs: Long = 0,
)

/** Null while there is a screen to show. */
internal fun mirrorSays(case: MirrorCase, platform: PlatformWords = platformWords): MirrorSays? = when {
    case.status == MirrorStatus.RUNNING -> null
    case.link == LinkStatus.LINKED || case.link == LinkStatus.SYNCING -> ofStatus(case, platform)
    else -> ofLink(case)
}

private fun ofLink(case: MirrorCase): MirrorSays {
    // (the last screen stays while the link comes back)
    val afterMs = if (case.hasPicture) LOST_MS else PASSING_MS
    return when {
        case.sign == UpdateSign.WORKING ->
            MirrorSays(case.sign.words, "The FM-1's screen comes back when that is done.", MirrorAction.FIRMWARE, "Show it")
        case.isBusy && case.isOnlyAsked -> MirrorSays(FM1_ASKED, afterMs = PASSING_MS)
        case.isBusy -> MirrorSays("Your FM-1 is busy", "Its screen comes back when that is done.")
        case.isStopped ->
            MirrorSays("The bridge is stopped", "Start it again to play with your FM-1 and see its screen here.", MirrorAction.DEVICES, "Devices", afterMs)
        case.sign == UpdateSign.CUT_OFF ->
            MirrorSays(case.sign.words, "It plays nothing until the install is finished.", MirrorAction.FIRMWARE, "Finish it")
        case.sign == UpdateSign.NO_SPOOL8 ->
            MirrorSays(case.sign.words, "With it, the FM-1 plays with this app and shows its screen here.", MirrorAction.FIRMWARE, "Get SPOOL-8")
        case.isConnected -> MirrorSays("Linking with your FM-1…", afterMs = afterMs)
        else -> MirrorSays("No FM-1 is connected", "Its screen shows here when one is.", MirrorAction.DEVICES, "Connect", afterMs)
    }
}

private fun ofStatus(case: MirrorCase, platform: PlatformWords): MirrorSays? = when (case.status) {
    MirrorStatus.RUNNING -> null
    MirrorStatus.OFF, MirrorStatus.WAITING -> if (case.hasPicture) null else MirrorSays("Waiting for the FM-1's screen…", afterMs = PASSING_MS)
    MirrorStatus.FETCHING -> MirrorSays("Getting your FM-1's screen…", afterMs = PASSING_MS)
    MirrorStatus.NOT_FETCHED -> MirrorSays(
        "The app couldn't get your FM-1's screen",
        "It comes from the internet, once for each version of SPOOL-8. Check that your ${platform.device} is online.",
        MirrorAction.TRY_AGAIN, "Try again",
    )
    MirrorStatus.NOT_IN_FIRMWARE -> MirrorSays(
        "Your FM-1's SPOOL-8 is too old for this", "Update it to see the FM-1's screen here.", MirrorAction.FIRMWARE, "Update SPOOL-8",
    )
    MirrorStatus.APP_TOO_OLD -> MirrorSays(
        "This app is too old to show your FM-1's screen", platform.newerApp, MirrorAction.NEWER_APP, platform.getNewerApp,
    )
    MirrorStatus.UNKNOWN_FIRMWARE -> "This app doesn't know your FM-1's SPOOL-8".let { title ->
        if (case.sign != UpdateSign.NEWER) {
            MirrorSays(title, "It isn't a released one, so its screen can't be shown here.")
        } else {
            MirrorSays(title, "It isn't a released one. Update it to see its screen here.", MirrorAction.FIRMWARE, "Update SPOOL-8")
        }
    }
    MirrorStatus.FAILED, MirrorStatus.NOT_IN_APP ->
        MirrorSays("The FM-1's screen didn't start", "Everything else in the app works without it.", MirrorAction.TRY_AGAIN, "Try again")
}

private const val PASSING_MS = 600L
private const val LOST_MS = 3000L

/** For the settings' foot: "FM-1's screen: 0.2 ms a frame, 19 of 20 within 0.4 ms, the app's own pages". Null while it isn't drawn. */
internal val MirrorFacts.line: String?
    get() {
        val pages = if (isHosted) "pages from the site" else "the app's own pages"
        val times = if (frames == 0) null else "${ms(meanUs)} a frame, 19 of 20 within ${ms(p95Us)}, $pages"
        val failures = if (failed == 0) null else "stopped ${if (failed == 1) "once" else "$failed times"}"
        return listOfNotNull(times, failures).takeIf { it.isNotEmpty() }?.joinToString(prefix = "FM-1's screen: ")
    }

private fun ms(us: Int): String = ((us + 50) / 100).let { "${it / 10}.${it % 10} ms" }
