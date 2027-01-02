package com.gabrii.spool8.ui.update

import com.gabrii.spool8.backup.Loom8Project
import com.gabrii.spool8.library.EntryKind
import com.gabrii.spool8.library.LibraryEntry
import com.gabrii.spool8.library.NewEntry
import com.gabrii.spool8.mirror.MirrorEdition
import com.gabrii.spool8.update.FirmwareMaker
import com.gabrii.spool8.update.Fm1Firmware
import com.gabrii.spool8.update.UpdateSign
import com.gabrii.spool8.update.UpdateState
import com.gabrii.spool8.update.UpdateStep
import com.gabrii.spool8.update.UpdateWork

// What the firmware screen says, in the site's words where it says the same (tools/installer_page/index.html).

internal val MirrorEdition.title: String get() = if (this == MirrorEdition.SD_CARD) "SPOOL-8 SD" else "SPOOL-8"

internal val MirrorEdition.isFor: String
    get() = when (this) {
        MirrorEdition.STANDARD -> "For an FM-1 on its own."
        MirrorEdition.SD_CARD -> "For an FM-1 with an m-card or a USB drive, of 32 GB or less and formatted FAT32."
    }

/** "SPOOL-8 SD 0.48" */
internal val Fm1Firmware.title: String
    get() = when {
        isUpdating -> "An install was cut off"
        maker == FirmwareMaker.OTHER -> "A firmware this app doesn't know"
        else -> listOfNotNull(name, if (edition == MirrorEdition.SD_CARD) "SD" else null, version).joinToString(" ")
    }

/** What that means for the person who has it. Null where [UpdateState.whyNot] says it all. */
internal fun UpdateState.explanation(): String? {
    val runs = fm1 ?: return null
    return when {
        runs.isOpen -> null
        runs.isUpdating && runs.maker == FirmwareMaker.MVAVE -> null
        runs.isUpdating -> "Your FM-1 isn't damaged, but it plays nothing until the install is finished."
        runs.maker == FirmwareMaker.MVAVE ->
            "Your FM-1 runs M-VAVE's firmware. SPOOL-8 replaces it; you can go back at any time."
        runs.maker == FirmwareMaker.FM1_BASE && runs.edition != null ->
            "LOOM-8 doesn't play with this app. SPOOL-8 does, and brings all of LOOM-8 with it. You can go back at any time."
        runs.maker == FirmwareMaker.FM1_BASE ->
            "${runs.name} doesn't play with this app. SPOOL-8 does, and replaces it. To go back, use ${runs.name}'s own installer."
        runs.maker == FirmwareMaker.OTHER ->
            "It says it's ${runs.identity ?: runs.name}. SPOOL-8 replaces it. To go back to it you need its own installer."
        offer != null -> "There is a newer SPOOL-8 for it."
        needsNewerApp -> "There is a newer SPOOL-8, but it needs a newer version of this app. Update the app first."
        error != null -> "It goes on working as it is."
        isLooking -> null
        else -> "It's the newest SPOOL-8."
    }
}

/** As [UpdateWork] goes through them. */
internal fun UpdateWork.titleOf(step: UpdateStep): String = when (step) {
    UpdateStep.DOWNLOADING -> "Download SPOOL-8 ${release.version}"
    UpdateStep.SAVING -> if (isWithoutBackup) "No backup" else "Save what's on the FM-1"
    UpdateStep.INSTALLING -> "Install it"
    UpdateStep.RESTARTING -> "Restart the FM-1"
    UpdateStep.PUTTING_BACK -> "Add its sounds"
    UpdateStep.DONE -> "Done"
}

/**
 * A step's whole row, for a screen reader: in a browser it reads a row's label, and none of the texts in it. Without the percents, which
 * would be said one by one.
 */
internal fun UpdateWork.spoken(of: UpdateStep): String {
    val mark = when {
        of == UpdateStep.SAVING && isWithoutBackup -> "Left out"
        of < step -> "Done"
        of == step -> "Now"
        else -> "Next"
    }
    return listOfNotNull("$mark: ${titleOf(of)}", detail.takeIf { of == step }).joinToString(". ")
}

/** Past the place for it there is none: the person said so, or an FM-1 whose install was cut off gives nothing. */
internal val UpdateWork.isWithoutBackup: Boolean get() = step > UpdateStep.SAVING && backups.isEmpty()

internal fun UpdateWork.stoppedAt(): String = when (step) {
    UpdateStep.DOWNLOADING -> "The install didn't begin"
    UpdateStep.SAVING -> if (backups.isEmpty()) "There is no backup yet" else "The backup stopped"
    UpdateStep.INSTALLING -> "The install stopped"
    UpdateStep.RESTARTING, UpdateStep.PUTTING_BACK, UpdateStep.DONE -> "The FM-1 didn't come back"
}

/** What is in a backup that an install made first, and what it's for. [all]: whatever it made. */
internal fun LibraryEntry.saves(all: List<LibraryEntry>): String = when (what.kind) {
    EntryKind.FULL_BACKUP -> "All of the FM-1's memory. It brings ${what.name} back."
    else -> listOfNotNull(
        what.contents.takeIf { it.isNotEmpty() }?.joinToString(", ", postfix = "."),
        when {
            (what.format ?: 0) <= Loom8Project.NEWEST_FORMAT -> "SPOOL-8 can take this back."
            all.any { it.what.kind == EntryKind.FULL_BACKUP } ->
                "SPOOL-8 can take this back once it reads the projects of ${what.made()}. Until then, the full backup brings everything back."
            else -> "SPOOL-8 can take this back once it reads the projects of ${what.made()}."
        },
    ).joinToString(" ")
}

private fun NewEntry.made(): String = listOfNotNull(firmware, version).joinToString(" ")

internal val UpdateSign.words: String
    get() = when (this) {
        UpdateSign.NEWER -> "There is a newer SPOOL-8 for your FM-1"
        UpdateSign.NO_SPOOL8 -> "Your FM-1 doesn't have SPOOL-8"
        UpdateSign.CUT_OFF -> "An install on your FM-1 was cut off"
        UpdateSign.WORKING -> "SPOOL-8 is being installed"
    }
