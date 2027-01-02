package com.gabrii.spool8.backup

import com.gabrii.spool8.engine.ActiveFm1Transport
import com.gabrii.spool8.hub.BUSY_ELSEWHERE
import com.gabrii.spool8.hub.Fm1Now
import com.gabrii.spool8.hub.NO_FM1
import com.gabrii.spool8.hub.whyNot
import com.gabrii.spool8.library.EntryKind
import com.gabrii.spool8.library.LibraryEntry
import com.gabrii.spool8.library.NewEntry
import com.gabrii.spool8.mirror.MirrorEdition
import com.gabrii.spool8.projects.LinkBackup
import com.gabrii.spool8.update.FirmwareMaker
import com.gabrii.spool8.update.Fm1Firmware
import com.gabrii.spool8.update.InstallNeed
import com.gabrii.spool8.update.install.LoomIdentity
import kotlinx.coroutines.flow.StateFlow

/** The backups on this device: made, put back, renamed, shared and deleted. */
interface BackupsModel {
    val state: StateFlow<BackupsState>

    fun save()

    /**
     * Asks first ([BackupsState.question]), and then the FM-1 asks on its own screen, but for a full backup. The one that was cut
     * off ([BackupsState.unfinished]) goes on at once.
     */
    fun restore(id: String)
    fun answer(yes: Boolean)

    /** The person says that there is nothing left to do for an FM-1 that waited for [id]: it works ([UnfinishedRestore.isOver]). */
    fun forget(id: String)

    fun rename(id: String, name: String)

    /** Not while something needs it ([whyNotRemoved]). */
    fun remove(id: String)

    /** Out of the app as a file, and a file into it. */
    fun give(id: String)
    fun take()

    /** Closes what [BackupsState.error] and [BackupsState.note] say. */
    fun dismiss()
}

data class BackupsState(
    val entries: List<LibraryEntry> = emptyList(),
    /** Null when a backup can be made now, or why it can't. */
    val cannotSave: String? = null,
    val question: LibraryEntry? = null,
    /** What else the person should know of it before they answer: that it's another FM-1's, say. */
    val questionNotes: List<String> = emptyList(),
    val work: BackupWork? = null,
    val error: String? = null,
    /** What was done, and what else there is to know of it: what wasn't put back, say. */
    val note: String? = null,
    /** What the backups would go back to. */
    val fm1: Fm1Now = Fm1Now(),
    /** The app has what puts a full backup back. */
    val canRestoreFully: Boolean = true,
    /** It has no m-bootloader, or that can't be told. Known once a full backup was to go on it. */
    val needsBootloader: Boolean = false,
    /** Full backups that were cut off, also before the app was last closed: one for each FM-1 that waits for the rest. */
    val unfinished: List<UnfinishedRestore> = emptyList(),
    /** The backups, by their ids, that an install made which isn't over. */
    val installNeeds: Map<String, InstallNeed> = emptyMap(),
)

data class UnfinishedRestore(
    val entry: LibraryEntry,
    /** An FM-1 is on the cable, so it can go on. */
    val canGoOn: Boolean,
    /** An FM-1 is there and runs its firmware: it has all of it, unless it's another one. */
    val isOver: Boolean,
)

data class BackupWork(
    val isRestore: Boolean,
    val progress: Float,
    /** The FM-1 waits for its SEL button. */
    val isAsking: Boolean = false,
    /** Nothing goes to the FM-1 yet: whether it can take the backup is looked at. */
    val isLooking: Boolean = false,
    /** What goes back. */
    val entry: LibraryEntry? = null,
    /** Over Bluetooth: slow, and a link that goes is waited for. */
    val isFar: Boolean = false,
) {
    /** Cut off now, the FM-1 wouldn't start: nothing may lead away from the app. */
    val mustNotStop: Boolean get() = isRestore && !isLooking && entry?.what?.kind == EntryKind.FULL_BACKUP
}

/** Why [entry] can't be put back now, and what to do about it: null when it can. */
fun BackupsState.whyNotRestored(entry: LibraryEntry): String? = when {
    entry.what.kind != EntryKind.FULL_BACKUP ->
        fm1.whyNot(BACKUPS) ?: LinkBackup.NEEDS_CABLE.takeIf { fm1.transport == ActiveFm1Transport.BLUETOOTH } ?: entry.what.whyNotOn(fm1)
    !canRestoreFully -> NO_FULL_RESTORE
    needsBootloader -> NEEDS_BOOTLOADER
    fm1.isBusyElsewhere -> BUSY_ELSEWHERE
    fm1.transport == ActiveFm1Transport.NONE -> NO_FM1
    fm1.transport == ActiveFm1Transport.BLUETOOTH -> FULL_NEEDS_CABLE
    else -> null
}

/** What is different over Bluetooth, for the person to know before they begin: null on a cable, or when nothing can be saved now. */
fun BackupsState.overBluetooth(): String? = when {
    cannotSave != null || fm1.transport != ActiveFm1Transport.BLUETOOTH -> null
    // (its samples stay on the card)
    fm1.firmware?.edition == MirrorEdition.SD_CARD -> RESTORES_NEED_CABLE
    else -> "$FAR_TAKES $RESTORES_NEED_CABLE"
}

/** What to do, or not, while it goes on. */
fun BackupsState.meanwhile(work: BackupWork): String = when {
    work.isLooking -> "Nothing changes on the FM-1 yet."
    work.isRestore -> "Keep the cable in and the FM-1 switched on."
    !work.isFar -> "Keep the cable in."
    fm1.transport == ActiveFm1Transport.NONE -> FAR_AWAY
    fm1.firmware?.edition == MirrorEdition.SD_CARD -> STAY_NEAR
    else -> "$FAR_TAKES $STAY_NEAR"
}

/** Why the entry [id] can't be deleted now: null when it can. */
fun BackupsState.whyNotRemoved(id: String): String? = when {
    unfinished.any { it.entry.id == id } -> "The FM-1 still needs this backup. Finish putting it back first."
    work?.entry?.id == id || question?.id == id -> "This backup is being put back now. Delete it when that is done."
    installNeeds[id] == InstallNeed.RUNS -> "An install needs this backup now. Delete it when that is done."
    installNeeds[id] == InstallNeed.WAITS -> "The FM-1 still needs this backup. Finish the install first."
    else -> null
}

private fun NewEntry.whyNotOn(fm1: Fm1Now): String? {
    val runs = fm1.firmware ?: return null
    return when {
        // (one that was recovered doesn't say)
        firmware.isNotEmpty() && firmware !in LOOMS -> "This backup was made with $firmware. ${runs.name} can't read it."
        // (LOOM-8 and SPOOL-8 count their versions apart: what it can read of LOOM-8's is asked of it, by [BackupKeeper.restore])
        firmware == LOOM8 && runs.maker == FirmwareMaker.SPOOL8 -> null
        version != null && runs.version != null && (LoomIdentity.compare(version, runs.version) ?: 0) > 0 ->
            "This backup was made with $firmware $version, and the FM-1 has ${runs.version}. Update it first: press FIRMWARE at the top."
        else -> null
    }
}

internal const val BACKUPS = "Backups"
internal const val NO_FULL_RESTORE =
    "This app can't put a full backup back yet. Download it: M-Flasher can, in a browser on a computer."
internal const val FULL_NEEDS_CABLE = "Putting back a full backup needs the USB cable. Connect the FM-1 with it."
private const val RESTORES_NEED_CABLE = "To put a backup back, connect the USB cable."
private const val FAR_TAKES = "Over Bluetooth, a backup with your samples takes one to two minutes."
private const val STAY_NEAR = "Keep the FM-1 near and switched on."
private const val FAR_AWAY = "Bluetooth lost the FM-1. The backup goes on when it's back: keep it near and switched on."
internal const val NEEDS_BOOTLOADER =
    "Putting back a full backup needs m-bootloader on the FM-1, so that it can always be finished. M-Flasher installs it."
internal const val FROM_ANOTHER = "This backup is from another FM-1. Yours keeps its own Bluetooth address, so pair your devices again."
private const val LOOM8 = "LOOM-8"
private val LOOMS = setOf(NAME, LOOM8)

/** Why the projects of [backup] can't go to an FM-1 with [runs], which doesn't read them yet. */
internal fun tooNew(backup: NewEntry, runs: Fm1Firmware): String {
    val whose = listOfNotNull(backup.firmware.takeIf { it in LOOMS }, backup.version).joinToString(" ").ifEmpty { "Its firmware" }
    return "$whose saves projects in a newer way than ${runs.name} ${runs.version.orEmpty()} reads. Nothing changed. Press FIRMWARE at the " +
        "top: a newer ${runs.name} may read them."
}
