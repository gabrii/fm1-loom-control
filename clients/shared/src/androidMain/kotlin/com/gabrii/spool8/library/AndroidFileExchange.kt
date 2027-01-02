package com.gabrii.spool8.library

import android.content.Context
import android.content.Intent
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Android's share sheet, with "Save to…" in it, and its file chooser. Neither needs a permission: the app only gets to the file
 * that is chosen. They are opened by [FilesActivity], so the app has to be on the screen, and nothing has to be told here when
 * its own activity comes and goes.
 */
class AndroidFileExchange(context: Context) : FileExchange {
    private val context = context.applicationContext

    override suspend fun give(name: String, bytes: ByteArray): Boolean {
        val file = File(givenFolder(context), safeFileName(name))
        withContext(Dispatchers.IO) {
            try {
                // (the one before stayed for the app that it was given to, which may read it late)
                givenFolder(context).deleteRecursively()
                givenFolder(context).mkdirs()
                file.writeBytes(bytes)
            } catch (e: IOException) {
                throw if (e.isNoRoom()) noRoom(e) else cannotSave(e)
            }
        }
        return ask(FilesActivity.GIVE, file.name) as Boolean
    }

    override suspend fun take(): TakenFile? = ask(FilesActivity.TAKE) as TakenFile?

    private suspend fun ask(what: String, fileName: String? = null): Any? {
        val number = last.incrementAndGet()
        val answer = CompletableDeferred<Any?>()
        answers[number] = answer
        try {
            context.startActivity(
                FilesActivity.intent(context, what, number, fileName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            return answer.await()
        } finally {
            answers.remove(number)
        }
    }

    internal companion object {
        /** What is waited for, by its number. Nothing waits any more when Android ended the app under an open chooser. */
        val answers = ConcurrentHashMap<Int, CompletableDeferred<Any?>>()
        private val last = AtomicInteger()

        fun givenFolder(context: Context) = File(context.cacheDir, "given")
    }
}
