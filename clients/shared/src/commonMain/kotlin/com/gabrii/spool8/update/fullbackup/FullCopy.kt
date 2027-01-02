package com.gabrii.spool8.update.fullbackup

import com.gabrii.spool8.engine.ActiveFm1Transport
import com.gabrii.spool8.link.Fm1Line
import com.gabrii.spool8.update.Copied
import com.gabrii.spool8.update.Fm1Firmware
import com.gabrii.spool8.update.NoCopyException
import com.gabrii.spool8.update.WholeCopy

/** The [FullBackup] as an install makes one first. */
class FullCopy(private val transport: () -> ActiveFm1Transport) : WholeCopy {
    override var away: String? = null
        private set

    override fun canCopy(fm1: Fm1Firmware): Boolean = FullBackup.whyNot(fm1, transport()) == null

    override fun noticesFor(fm1: Fm1Firmware): List<String> = FullBackupNotice.of(fm1).map { it.text }

    override suspend fun copy(line: Fm1Line, onProgress: (detail: String, progress: Float, canCancel: Boolean) -> Unit): Copied {
        away = null
        val backup = FullBackup { onProgress(it.step.text, it.progress, it.canCancel) }
        try {
            val file = backup.run(line)
            return Copied(file.bytes) { name -> file.entry(name) }
        } catch (e: FullBackupException) {
            throw NoCopyException(e.message.orEmpty())
        } finally {
            if (backup.isAway) away = FullBackup.AWAY
        }
    }
}
