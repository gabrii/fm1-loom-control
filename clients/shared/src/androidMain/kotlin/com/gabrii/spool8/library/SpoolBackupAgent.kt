package com.gabrii.spool8.library

import android.app.backup.BackupAgent
import android.app.backup.BackupDataInput
import android.app.backup.BackupDataOutput
import android.app.backup.FullBackupDataOutput
import android.os.ParcelFileDescriptor
import java.io.File

/**
 * What of the app goes into Android's own backup, in the person's Google account or straight to a new phone. An app has 25 MB in the
 * account, and one with more isn't backed up at all any more, its settings neither. So it's the settings, then the projects, then as
 * many of the newest backups as there is room for, which is everything where a phone takes more.
 */
class SpoolBackupAgent : BackupAgent() {
    override fun onFullBackup(data: FullBackupDataOutput) {
        val settings = File(dataDir, "shared_prefs").listFiles().orEmpty().toList()
        val library = libraryFolder(this).listFiles().orEmpty().associateBy { it.name }
        val room = (data.quota.takeIf { it > 0 } ?: USUAL_ROOM) - SPARE - settings.sumOf { inBackup(it.length()) }
        val chosen = filesForBackup(library.mapValues { it.value.length() }, room)
        for (file in settings + chosen.mapNotNull(library::get)) fullBackupFile(file, data)
    }

    // (for the backups of Android's from before it took files, which this app has none of)
    override fun onBackup(old: ParcelFileDescriptor?, data: BackupDataOutput?, new: ParcelFileDescriptor?) = Unit
    override fun onRestore(data: BackupDataInput?, version: Int, new: ParcelFileDescriptor?) = Unit
}

/**
 * Which files of the library go into a backup that has [room] bytes, of all there are with their [sizes]: whole entries only, the
 * projects first, which are small, and the newest first of each.
 */
internal fun filesForBackup(sizes: Map<String, Long>, room: Long): List<String> {
    val entries = sizes.keys.filter { libraryId(it) != null }.groupBy { libraryId(it)!! }.toList()
        .filter { (_, files) -> files.size == 2 && files.any { it.endsWith(ENTRY_ENDING) } }
        .sortedByDescending { (id, _) -> stampOf(id) }
    val (projects, backups) = entries.map { it.second }.partition { files -> files.any { it.endsWith(EntryKind.PROJECT.ending) } }
    var left = room
    return (projects + backups).filter { files ->
        val size = files.sumOf { inBackup(sizes.getValue(it)) }
        (size <= left).also { if (it) left -= size }
    }.flatten()
}

/** A file's size in the backup, with what is written around it. */
private fun inBackup(size: Long): Long = size + 2048

private const val USUAL_ROOM = 25L * 1024 * 1024
private const val SPARE = 1024L * 1024
