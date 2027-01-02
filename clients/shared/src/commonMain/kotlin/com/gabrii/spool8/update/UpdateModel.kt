package com.gabrii.spool8.update

import com.gabrii.spool8.library.LibraryEntry
import com.gabrii.spool8.mirror.MirrorEdition
import kotlinx.coroutines.flow.StateFlow

/** Installing SPOOL-8 and keeping it up to date: what its screen shows, and what can be tapped there. */
interface UpdateModel {
    val state: StateFlow<UpdateState>

    /** Looks at the FM-1 and at the site again. */
    fun check()

    /**
     * All of it: the download, a backup into the library, the install, and what the restart lost put back. After one that failed
     * it goes on from where that was.
     */
    fun install(edition: MirrorEdition)

    /** To [UpdateWork.question]. No ends the work, with the FM-1 as it was. */
    fun answer(yes: Boolean)

    /** Gives the one of [UpdateWork.backups] with this [id] out of the app, while all else goes on. */
    fun saveCopy(id: String)

    /** Ends the work, where that leaves the FM-1 as it was ([UpdateWork.canCancel]). */
    fun cancel()

    /** Not now: this release isn't offered again until the app is next opened. */
    fun later()

    /** Closes what a finished or failed install says. */
    fun dismiss()
}

data class UpdateState(
    /** Null with no FM-1 linked, or one that doesn't say what it runs yet. */
    val fm1: Fm1Firmware? = null,
    /** One is linked, by cable or Bluetooth, whether it says what it runs or not. */
    val isConnected: Boolean = false,
    /** An install needs the cable. */
    val isOnCable: Boolean = false,
    /** The FM-1 or the site is being asked. */
    val isLooking: Boolean = false,
    /** What the FM-1 can be given: its first SPOOL-8, or a newer one that this app can play on. */
    val offer: Release? = null,
    /** The person said [UpdateModel.later] to it. */
    val isPutOff: Boolean = false,
    /** There is a newer one that only a newer app can play on. */
    val needsNewerApp: Boolean = false,
    /** The editions it may be given: the one it has, or both for a first install. */
    val editions: List<MirrorEdition> = MirrorEdition.entries,
    /**
     * An install was cut off, and nobody knows of which edition: only the person can tell, and must. The other one could leave
     * the FM-1 unable to start.
     */
    val mustSayEdition: Boolean = false,
    /** What the install does with what is saved on the FM-1. None on Bluetooth: the cable may be in another one. */
    val notices: Map<MirrorEdition, String> = emptyMap(),
    /**
     * What the person should read before [UpdateModel.install]: a first one begins with a full backup, which the FM-1 restarts for.
     * None when it doesn't.
     */
    val aboutFullBackup: List<String> = emptyList(),
    /** Why this FM-1 can't be given SPOOL-8 as it is now, and what to do. Null when it can, or on Bluetooth until it's wanted. */
    val whyNot: String? = null,
    /** The site couldn't be asked, and why. */
    val error: String? = null,
    val work: UpdateWork? = null,
    /** What installs saved that were cut off, also before the app was last closed, by its ids in the library. */
    val cutOffBackups: Set<String> = emptySet(),
) {
    /** The backups, by their ids, that an install made which isn't over. */
    val needs: Map<String, InstallNeed>
        get() {
            val isRunning = work?.isRunning == true
            val need = when {
                isRunning -> InstallNeed.RUNS
                // (while the install says that it failed, or the FM-1 is asked, [fm1] may be from before)
                work == null && !isLooking && fm1?.isUpdating == false -> InstallNeed.MAY_BE_OVER
                else -> InstallNeed.WAITS
            }
            val ofThis = if (isRunning) work?.backups.orEmpty().map { it.id } else emptyList()
            return (cutOffBackups + ofThis).associateWith { need }
        }

    /** What the dashboard says of it, without getting in anybody's way. */
    val sign: UpdateSign?
        get() = when {
            work?.isRunning == true -> UpdateSign.WORKING
            fm1 == null -> null
            fm1.isUpdating -> UpdateSign.CUT_OFF
            isPutOff -> null
            fm1.maker != FirmwareMaker.SPOOL8 -> UpdateSign.NO_SPOOL8
            offer != null -> UpdateSign.NEWER
            else -> null
        }
}

/** What an install that made a backup still needs it for. */
enum class InstallNeed {
    RUNS,

    /** It was cut off, and the FM-1 waits for the rest. */
    WAITS,

    /** It was cut off, and the FM-1 that is connected works: only the person knows whether it's that one. */
    MAY_BE_OVER,
}

enum class UpdateSign { NEWER, NO_SPOOL8, CUT_OFF, WORKING }

data class UpdateWork(
    val step: UpdateStep,
    val release: Release,
    val edition: MirrorEdition,
    /** From 0 to 1, or null when it can't be told. */
    val progress: Float? = null,
    /** What of [step] it's at, "Restarting the FM-1 in update mode". */
    val detail: String? = null,
    val canCancel: Boolean = false,
    /** It waits for [UpdateModel.answer]. */
    val question: UpdateQuestion? = null,
    /** It ended here. [step] says where, and this what to do. */
    val error: String? = null,
    /** With [error]: how that leaves the FM-1. */
    val leaves: String? = null,
    /** What was saved first: what its firmware gives, all of its memory, or both. */
    val backups: List<LibraryEntry> = emptyList(),
    /** Only one of the two could be: what that means. */
    val notSaved: String? = null,
    /** What came of [UpdateModel.saveCopy], by the backup's id. */
    val copies: Map<String, String> = emptyMap(),
    /** With [UpdateStep.DONE]: what else there is to do or to know. */
    val notes: List<String> = emptyList(),
    /** With [UpdateStep.DONE]: a part isn't there, and another install adds it. */
    val isPartMissing: Boolean = false,
) {
    val isRunning: Boolean get() = error == null && step != UpdateStep.DONE

    /** After a first install nothing else may have what was on the FM-1, and the app's own files go with the app. */
    val isOnlyCopy: Boolean get() = backups.any { it.what.firmware != "SPOOL-8" }
}

/** Nothing on the FM-1 could be saved: whether to install all the same. */
data class UpdateQuestion(
    /** Why it couldn't. */
    val why: String,
    /** What the install does with it. */
    val loses: String,
)

/** In their order. The FM-1 isn't touched before the download is there and checked. */
enum class UpdateStep { DOWNLOADING, SAVING, INSTALLING, RESTARTING, PUTTING_BACK, DONE }
