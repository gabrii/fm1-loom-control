package com.gabrii.spool8.update.install

import com.gabrii.spool8.library.FileStore
import com.gabrii.spool8.link.Fm1Line
import com.gabrii.spool8.mirror.MirrorEdition
import com.gabrii.spool8.update.fullbackup.HELPER_IDENTITY
import com.gabrii.spool8.update.fullbackup.askHelper
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** The install that an FM-1 in its update mode waits for, as this app began it. */
@Serializable
data class BegunInstall(
    /** "FM-1_10004800". */
    val identity: String,
    val edition: MirrorEdition? = null,
    /** "0.48". */
    val version: String? = null,
    /** Only a firmware that ends there too can finish it: [FirmwarePackage.appEnd]. */
    val appEnd: Int,
    val sha256: String,
)

/** Keeps the [BegunInstall] while there is one, also when the app is closed: one, of the FM-1 that was last given an install. */
interface BegunInstalls {
    suspend fun read(): BegunInstall?

    /** Null once the new firmware runs. */
    suspend fun write(begun: BegunInstall?)
}

/** In a file beside the library's own, which that doesn't list. */
class BegunInstallFile(private val files: FileStore) : BegunInstalls {
    override suspend fun read(): BegunInstall? = try {
        files.read(NAME)?.let { JSON.decodeFromString<BegunInstall>(it.decodeToString()) }
    } catch (_: IllegalArgumentException) { // (a SerializationException is one)
        null
    }

    override suspend fun write(begun: BegunInstall?) =
        if (begun == null) files.remove(NAME) else files.write(NAME, JSON.encodeToString(begun).encodeToByteArray())

    private companion object {
        const val NAME = "begun-install.json"
        val JSON = Json { ignoreUnknownKeys = true }
    }
}

/**
 * What can finish the install that was cut off on an FM-1, for the app to offer that and nothing else.
 *
 * @property appEnd null when neither the FM-1 nor this app can tell: then the person has to say which it was ([Installer]).
 * @property begun as this app began it, if it did and the FM-1 still waits for it.
 * @property isSure the FM-1 said so itself. What only this app remembers may be another FM-1's, or finished since.
 */
class WaitingInstall(val appEnd: Int?, val begun: BegunInstall?, val isSure: Boolean = appEnd != null) {
    /** SPOOL-8's or LOOM-8's. Null for another firmware's, and when it can't be told. */
    val edition: MirrorEdition? get() = appEnd?.let(::editionEndingAt)
}

/**
 * Asks the FM-1 what it waits for, when [identify] found it in its update mode. Null when it's in none, or only waited to hear
 * that it's done: it restarts into its firmware then. It takes about two seconds, or ten with an older loader, and nothing is
 * written. [line] is for this work alone ([com.gabrii.spool8.link.LineUse.ALONE]).
 */
suspend fun findWaitingInstall(line: Fm1Line, begun: BegunInstalls? = null, canSendLong: Boolean = sendsLongSysEx): WaitingInstall? {
    val who = line.askIdentity(tries = 2)?.takeIf { it.isLoader } ?: return null
    // (a full backup that was cut off is no install, and its helper leaves by itself)
    if (who.text == HELPER_IDENTITY && line.askHelper() != null) return null
    return waitingInstall(line, who, begun, canSendLong)
}

internal suspend fun waitingInstall(line: Fm1Line, who: FirmwareIdentity, begun: BegunInstalls?, canSendLong: Boolean): WaitingInstall? {
    // (M-VAVE's loader came with a firmware of M-VAVE's: if this app remembers another, that isn't what this FM-1 waits for)
    val mine = quietly { begun?.read() }?.takeIf { !who.isMvavesLoader || FirmwareIdentity.named(it.identity)?.isMvaves == true }
    // (M-VAVE's own is not asked: nobody knows what it does with a package like these)
    val probe = LoaderProbe(line, canSendLong)
    val end = if (who.isMvavesLoader) null else probe.end()
    if (probe.hasFinished) {
        quietly { begun?.write(null) }
        return null
    }
    return WaitingInstall(end ?: mine?.appEnd, mine?.takeIf { end == null || it.appEnd == end }, isSure = end != null)
}

/** The device may be full, or its files out of reach: what the FM-1 itself says is enough then. */
internal suspend fun <T> quietly(work: suspend () -> T?): T? = try {
    work()
} catch (e: CancellationException) {
    throw e
} catch (_: Throwable) { // (the browser's own errors are no Exceptions)
    null
}
