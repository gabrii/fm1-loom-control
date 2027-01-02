package com.gabrii.spool8.mirror

import com.gabrii.spool8.library.FileStore
import com.gabrii.spool8.library.fileSum
import com.gabrii.spool8.net.FetchException
import com.gabrii.spool8.update.AppInterface
import com.gabrii.spool8.update.Fm1Firmware
import com.gabrii.spool8.update.HostedFile
import com.gabrii.spool8.update.ReleaseFeed
import com.gabrii.spool8.update.runningOn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The pages of firmware that the app wasn't built with. */
fun interface HostedCores {
    /**
     * Looks for the core of what an FM-1 runs, and tells [told] on the engine's thread: [MirrorStatus.FETCHING] when it has to come
     * over the network, and at the end either the core, which is then the caller's to close, or why there is none.
     */
    fun find(firmware: Fm1Firmware, edition: MirrorEdition, told: (MirrorStatus, MirrorCore?) -> Unit)
}

/**
 * From the releases on the site, and from those of them that are kept on this device. Nothing is opened but a file that the list
 * names, with the size and the SHA-256 it has there.
 */
class SiteCores internal constructor(
    private val feed: ReleaseFeed,
    files: FileStore,
    /** On the engine's thread, where the answers go. The work is done beside it. */
    private val scope: CoroutineScope,
    private val open: suspend (ByteArray) -> MirrorCore?,
) : HostedCores {
    constructor(feed: ReleaseFeed, files: FileStore, scope: CoroutineScope) : this(feed, files, scope, ::openMirrorCore)

    private val kept = KeptCores(files)

    override fun find(firmware: Fm1Firmware, edition: MirrorEdition, told: (MirrorStatus, MirrorCore?) -> Unit) {
        scope.launch {
            var why = MirrorStatus.FAILED
            val core = try {
                when (val found = fileFor(firmware, edition) { told(MirrorStatus.FETCHING, null) }) {
                    is Found.File -> open(found.bytes)
                    is Found.Nothing -> null.also { why = found.why }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            told(if (core != null) MirrorStatus.RUNNING else why, core)
        }
    }

    private suspend fun fileFor(firmware: Fm1Firmware, edition: MirrorEdition, onFetching: () -> Unit): Found {
        firmware.interfaceNumber?.let { notFor(it) }?.let { return it }
        var release = beside { feed.kept() }?.runningOn(firmware)
        if (release == null) {
            onFetching()
            val news = beside { feed.ask() }
            release = news.list?.runningOn(firmware)
            if (release == null) {
                return Found.Nothing(
                    when {
                        news.error != null -> MirrorStatus.NOT_FETCHED
                        news.isForNewerApps -> MirrorStatus.APP_TOO_OLD
                        else -> MirrorStatus.UNKNOWN_FIRMWARE
                    },
                )
            }
        }
        notFor(release.interfaceNumber)?.let { return it }
        val core = release.filesOf(edition).core
        beside { kept.read(core) }?.let { return Found.File(it) }
        onFetching()
        return try {
            Found.File(beside { feed.fetch(core) }.also { kept.write(core, it) })
        } catch (_: FetchException) {
            // (the list that was kept may be from before its files were replaced: the next try has the newest one)
            beside { feed.ask() }
            Found.Nothing(MirrorStatus.NOT_FETCHED)
        }
    }

    /** Why this app can't draw the pages of firmware with this [AppInterface], or null when it can. */
    private fun notFor(interfaceNumber: Int): Found? = when {
        interfaceNumber > AppInterface.NEWEST -> Found.Nothing(MirrorStatus.APP_TOO_OLD)
        interfaceNumber < AppInterface.OLDEST -> Found.Nothing(MirrorStatus.NOT_IN_FIRMWARE)
        else -> null
    }

    /** (a list is checked and read, and a file summed, where the feed is called) */
    private suspend fun <T> beside(work: suspend () -> T): T = withContext(Dispatchers.Default) { work() }

    private sealed interface Found {
        class File(val bytes: ByteArray) : Found
        class Nothing(val why: MirrorStatus) : Found
    }
}

/**
 * The last [MOST] cores that were fetched, for when there is no network. They are in the app's one [FileStore], by names that its
 * library doesn't take for a file of its own. Each is checked again as it's read: a damaged one is as good as none.
 */
internal class KeptCores(private val files: FileStore) {
    suspend fun read(file: HostedFile): ByteArray? {
        val name = names().firstOrNull { shaIn(it) == file.sha256 } ?: return null
        val bytes = quietly { files.read(name) }
        if (bytes != null && bytes.size.toLong() == file.size && fileSum(bytes) == file.sha256) return bytes
        quietly { files.remove(name) }
        return null
    }

    suspend fun write(file: HostedFile, bytes: ByteArray) {
        val before = names().filter { shaIn(it) != file.sha256 }
        val number = before.lastOrNull()?.let(::numberIn) ?: 0
        quietly { files.write("$START${number + 1}-${file.sha256}$END", bytes) }
        for (name in before.dropLast(MOST - 1)) quietly { files.remove(name) }
    }

    /** From the first fetched to the last. */
    private suspend fun names(): List<String> =
        quietly { files.names() }.orEmpty().filter { NAME.matches(it) }.sortedBy(::numberIn)

    private fun numberIn(name: String): Int = name.removePrefix(START).substringBefore('-').toInt()

    private fun shaIn(name: String): String = name.removeSuffix(END).substringAfterLast('-')

    /** (a full disk, or a browser that keeps nothing: then it's fetched each time) */
    private suspend fun <T> quietly(work: suspend () -> T): T? = try {
        work()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    companion object {
        const val MOST = 4
        private const val START = "mirror-core-"
        private const val END = ".wasm"
        private val NAME = Regex("mirror-core-\\d{1,9}-[0-9a-f]{64}\\.wasm")
    }
}
