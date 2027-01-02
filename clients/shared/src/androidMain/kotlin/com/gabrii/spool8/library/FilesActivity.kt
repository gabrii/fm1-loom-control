package com.gabrii.spool8.library

import android.app.Activity
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.LabeledIntent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
import java.io.File
import java.io.InputStream
import kotlin.concurrent.thread

/** Opens the system's screens for [AndroidFileExchange] and hears what came of them. There is nothing to see of it. */
internal class FilesActivity : Activity() {
    private val number get() = intent.getIntExtra(NUMBER, 0)
    private val file get() = File(AndroidFileExchange.givenFolder(this), intent.getStringExtra(FILE).orEmpty())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // (made again under an open screen of the system's: its answer comes here)
        if (savedInstanceState != null) return
        try {
            startActivityForResult(
                when (intent.action) {
                    GIVE -> shareSheet()
                    SAVE -> Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                        .setType(ANY_BYTES).putExtra(Intent.EXTRA_TITLE, file.name)
                    else -> Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("*/*") // (what a .loom8 file is differs from one app to the next)
                },
                0,
            )
        } catch (e: ActivityNotFoundException) {
            end { throw LibraryException("This device has no app to choose files with.", e) }
        }
    }

    private fun shareSheet(): Intent {
        val uri = FileProvider.getUriForFile(this, "$packageName.given", file)
        val send = Intent(Intent.ACTION_SEND).setType(ANY_BYTES).putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(file.name, uri)
        // (Android's own sheet has no place on the device to save to)
        val save = LabeledIntent(intent(this, SAVE, number, file.name), packageName, "Save to…", 0)
        val chosen = PendingIntent.getBroadcast(
            this, number, Intent(this, ChosenReceiver::class.java).putExtra(NUMBER, number),
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_ONE_SHOT,
        )
        return Intent.createChooser(send, null, chosen.intentSender).putExtra(Intent.EXTRA_INITIAL_INTENTS, arrayOf(save))
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        val uri = data?.data
        when {
            // The sheet only says that it's closed. What was chosen in it comes by itself, now or in a moment
            intent.action == GIVE -> {
                val number = number
                Handler(Looper.getMainLooper()).postDelayed({ if (number != saving) answer(number, Result.success(false)) }, 500)
                finish()
            }
            resultCode != RESULT_OK || uri == null -> end { if (intent.action == SAVE) false else null }
            intent.action == SAVE -> end { save(uri) }
            else -> end { read(uri) }
        }
    }

    /** Closed while it still works on the file: as if nothing was chosen. */
    override fun onDestroy() {
        if (isFinishing && intent.action != GIVE) answer(number, Result.success(if (intent.action == SAVE) false else null))
        super.onDestroy()
    }

    /** What is chosen can be read and written only for as long as this is open. */
    private fun end(work: () -> Any?) {
        thread {
            val result = runCatching(work)
            runOnUiThread {
                answer(number, result)
                finish()
            }
        }
    }

    private fun save(uri: Uri): Boolean {
        try {
            val out = contentResolver.openOutputStream(uri, "wt") ?: throw cannotGive()
            out.use { file.inputStream().use { from -> from.copyTo(it) } }
            return true
        } catch (e: Exception) { // (whatever another app's storage throws)
            runCatching { DocumentsContract.deleteDocument(contentResolver, uri) }
            throw if (e.isNoRoom()) noRoom(e) else cannotGive(e)
        }
    }

    private fun read(uri: Uri): TakenFile {
        try {
            var name = ""
            var size = 0L
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
                if (it.moveToFirst()) {
                    name = it.getString(0).orEmpty()
                    size = it.getLong(1)
                }
            }
            val from = contentResolver.openInputStream(uri) ?: throw cannotTake()
            return TakenFile(name, from.use { it.readAtMost(MOST_TAKEN, size) })
        } catch (e: LibraryException) {
            throw e
        } catch (e: OutOfMemoryError) {
            throw tooLarge()
        } catch (e: Exception) {
            throw cannotTake(e)
        }
    }

    internal companion object {
        const val GIVE = "give"
        const val SAVE = "save"
        const val TAKE = "take"
        const val NUMBER = "number"
        private const val FILE = "file"
        private const val ANY_BYTES = "application/octet-stream"

        /** The [NUMBER] of what goes on with "Save to…", which answers for itself. */
        @Volatile
        var saving = 0

        fun intent(context: Context, what: String, number: Int, fileName: String?): Intent =
            Intent(context, FilesActivity::class.java).setAction(what).putExtra(NUMBER, number).putExtra(FILE, fileName)

        fun answer(number: Int, result: Result<Any?>) {
            val answer = AndroidFileExchange.answers[number] ?: return
            result.onSuccess(answer::complete).onFailure(answer::completeExceptionally)
        }
    }
}

/** Hears what was chosen in the share sheet. */
internal class ChosenReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val number = intent.getIntExtra(FilesActivity.NUMBER, 0)
        val chosen = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_CHOSEN_COMPONENT, ComponentName::class.java)
        if (chosen?.className == FilesActivity::class.java.name) FilesActivity.saving = number
        else FilesActivity.answer(number, Result.success(true))
    }
}

/** All of it, [told] bytes as far as is known. Throws when it's more than [most]. */
internal fun InputStream.readAtMost(most: Long, told: Long): ByteArray {
    if (told > most) throw tooLarge()
    var bytes = ByteArray(if (told > 0) told.toInt() else 64 * 1024)
    var n = 0
    while (true) {
        if (n == bytes.size) {
            val next = read()
            if (next < 0) break
            if (n >= most) throw tooLarge()
            bytes = bytes.copyOf(minOf(n * 2L, most).toInt())
            bytes[n++] = next.toByte()
        }
        val got = read(bytes, n, bytes.size - n)
        if (got < 0) break
        n += got
    }
    return if (n == bytes.size) bytes else bytes.copyOf(n)
}
