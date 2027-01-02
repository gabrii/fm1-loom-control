package com.gabrii.spool8.update

import com.gabrii.spool8.library.FileStore
import com.gabrii.spool8.link.sha256Hex
import com.gabrii.spool8.mirror.MirrorEdition
import com.gabrii.spool8.net.FetchException
import com.gabrii.spool8.net.Fetcher
import com.gabrii.spool8.net.HttpFetcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** Where the releases are: the list, its signature and a folder for each. Only this, and never anything fetched, says where. */
internal expect fun releasesAddress(): String

/** The address for an app that isn't on the site itself. */
internal const val RELEASES_ON_THE_SITE = "https://gabrii.com/spool/releases/"

/**
 * SPOOL-8's releases, from the site. The list is checked before it is read: its signature, and that it isn't older than the
 * newest one seen. That one is kept in [files], for when there is no network.
 */
class ReleaseFeed(
    private val fetcher: Fetcher,
    private val files: FileStore,
    /** Another one is for tests. It ends in a slash. */
    private val at: String = releasesAddress(),
    private val keys: List<String> = RELEASE_KEYS,
) {
    private val oneAtATime = Mutex()
    private var newest: ReleaseList? = null
    private var isLoaded = false

    /** The newest list seen, without asking the site. Null when there was none yet. */
    suspend fun kept(): ReleaseList? = oneAtATime.withLock { load() }

    /** Asks the site. What goes wrong is in the answer, with the list kept from before. */
    suspend fun ask(): ReleaseNews = oneAtATime.withLock {
        val before = load()
        try {
            val bytes = fetcher.get(at + LIST_FILE) { if (it > ReleaseList.MAX_LIST) throw FetchException(null, NOT_OURS) }
            val signatures = if (keys.isEmpty()) emptyList() else signatures()
            when (val read = read(bytes, signatures)) {
                ReadList.Wrong -> ReleaseNews(before, error = NOT_OURS)
                is ReadList.ForNewerApps -> ReleaseNews(before, isForNewerApps = read.serial > (before?.serial ?: 0))
                is ReadList.Good -> {
                    // (an older one is no error: a server between here and the site may still have it)
                    if (read.list.serial > (before?.serial ?: 0)) {
                        newest = read.list
                        keep(bytes, signatures)
                    }
                    ReleaseNews(newest)
                }
            }
        } catch (e: FetchException) {
            ReleaseNews(before, error = e.message)
        }
    }

    /** None when the list isn't signed (yet). */
    private suspend fun signatures(): List<String> = try {
        fetcher.get(at + SIGNATURE_FILE) { if (it > MAX_SIGNATURES) throw FetchException(null, NOT_OURS) }
            .decodeToString().lines().filter { it.isNotBlank() }
    } catch (e: FetchException) {
        if (e.status == 404) emptyList() else throw e
    }

    /** What an install writes, both files whole and checked. [onPart] has how much came, from 0 to 1. */
    suspend fun fetch(release: Release, edition: MirrorEdition, onPart: (Float) -> Unit): InstallFiles {
        val (firmware, resources) = release.filesOf(edition)
        val all = (firmware.size + resources.size).toFloat()
        return InstallFiles(
            firmware = fetch(firmware) { onPart(it / all) },
            resources = fetch(resources) { onPart((firmware.size + it) / all) },
        )
    }

    /** One file of the list, [EditionFiles.core] say. Throws [FetchException], also when it isn't the file the list means. */
    suspend fun fetch(file: HostedFile, onPart: (Long) -> Unit = {}): ByteArray {
        if (!file.isSound()) throw FetchException(null, OTHER_FILE)
        val bytes = fetcher.get(at + file.path) {
            if (it > file.size) throw FetchException(null, OTHER_FILE)
            onPart(it)
        }
        if (bytes.size < file.size) throw FetchException(null, HttpFetcher.BROKE_OFF)
        if (sha256Hex(bytes) != file.sha256) throw FetchException(null, OTHER_FILE)
        return bytes
    }

    /** (checked again, as on its way here: the app may have other keys since) */
    private suspend fun load(): ReleaseList? {
        if (isLoaded) return newest
        val file = quietly { files.read(KEPT_FILE) }
        val end = file?.indexOf('\n'.code.toByte()) ?: -1
        if (file != null && end >= 0) {
            val signatures = file.copyOf(end).decodeToString().split(' ').filter { it.isNotEmpty() }
            newest = (read(file.copyOfRange(end + 1, file.size), signatures) as? ReadList.Good)?.list
        }
        isLoaded = true
        return newest
    }

    /** In one file with its signatures before it: both are written, or neither. */
    private suspend fun keep(bytes: ByteArray, signatures: List<String>) {
        quietly { files.write(KEPT_FILE, (signatures.joinToString(" ") + "\n").encodeToByteArray() + bytes) }
    }

    /** (a full disk or a damaged file: the list is then asked for again next time) */
    private suspend fun <T> quietly(work: suspend () -> T): T? = try {
        work()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private suspend fun read(bytes: ByteArray, signatures: List<String>): ReadList {
        if (keys.isNotEmpty() && !isSigned(bytes, signatures, keys)) return ReadList.Wrong
        return try {
            val text = bytes.decodeToString(throwOnInvalidSequence = true)
            val head = LENIENT.decodeFromString<ListHead>(text)
            if (head.format > ReleaseList.FORMAT) return ReadList.ForNewerApps(head.serial)
            val list = LENIENT.decodeFromString<ReleaseList>(text)
            if (list.isSound()) ReadList.Good(list) else ReadList.Wrong
        } catch (_: SerializationException) {
            ReadList.Wrong
        } catch (_: CharacterCodingException) {
            ReadList.Wrong
        }
    }

    private sealed interface ReadList {
        class Good(val list: ReleaseList) : ReadList
        class ForNewerApps(val serial: Int) : ReadList
        data object Wrong : ReadList
    }

    /** What a list of every format has. */
    @Serializable
    private class ListHead(val format: Int, val serial: Int)

    companion object {
        const val LIST_FILE = "releases.json"
        const val SIGNATURE_FILE = "releases.sig"

        /** The name of what is kept in the [FileStore], which others that use the same one leave alone. */
        const val KEPT_FILE = "releases.kept"

        private const val MAX_SIGNATURES = 10_000
        private const val NOT_OURS = "The list of releases on the site couldn't be checked. Try again in a few minutes."
        private const val OTHER_FILE = "The download isn't the file it should be. Try again in a few minutes."
        private val LENIENT = Json { ignoreUnknownKeys = true }
    }
}

/** A release's files for one edition. */
class InstallFiles(val firmware: ByteArray, val resources: ByteArray)

/** What the site said, or what is still known of it when it couldn't be asked: [error] then says why. */
data class ReleaseNews(
    /** Null only when no list was ever seen. */
    val list: ReleaseList?,
    /** The site's list is of a format from after this app: [list] is the last one that it could read. */
    val isForNewerApps: Boolean = false,
    val error: String? = null,
) {
    fun offerFor(fm1: Fm1Firmware): ReleaseOffer {
        val offer = list?.offerFor(fm1) ?: ReleaseOffer()
        return if (isForNewerApps) offer.copy(needsNewerApp = true) else offer
    }
}

/** What an FM-1 can be given. */
data class ReleaseOffer(
    /** Null when it has the newest one that this app can play on, or there is none. */
    val release: Release? = null,
    /** There is a newer one still, that only a newer app can play on. */
    val needsNewerApp: Boolean = false,
)

/**
 * By the build number, which is all that says which of two is newer; never one that is as old as the FM-1's or older. Another
 * firmware than SPOOL-8 is offered its first one. A SPOOL-8 that doesn't tell its build is from before there was a list
 * (0.47-4 and older), so everything in it is newer: it's offered the newest too.
 */
fun ReleaseList.offerFor(fm1: Fm1Firmware): ReleaseOffer {
    val has = if (fm1.maker == FirmwareMaker.SPOOL8) fm1.build ?: 0 else 0
    val newer = releases.filter { it.build > has }
    val release = newer.filter { it.interfaceNumber in AppInterface.OLDEST..AppInterface.NEWEST }.maxByOrNull { it.build }
    val later = newer.any { it.interfaceNumber > AppInterface.NEWEST && it.build > (release?.build ?: 0) }
    return ReleaseOffer(release, later)
}

/** The release that this FM-1 runs, for the core that draws its pages. Null for one that isn't in the list. */
fun ReleaseList.runningOn(fm1: Fm1Firmware): Release? =
    releases.firstOrNull { fm1.maker == FirmwareMaker.SPOOL8 && it.build == fm1.build }

/** Only what tools/release_list.py would write: no address in it leads out of the releases' own. */
private fun ReleaseList.isSound(): Boolean =
    serial > 0 && releases.all { it.build > 0 && it.standard.isSound() && it.card.isSound() } &&
        releases.distinctBy { it.build }.size == releases.size

private fun EditionFiles.isSound() = firmware.isSound() && resources.isSound() && core.isSound()

private fun HostedFile.isSound() =
    PLAIN_PATH.matches(path) && size in 1..ReleaseList.MAX_FILE && SHA_256.matches(sha256)

private val PLAIN_PATH = Regex("[A-Za-z0-9][A-Za-z0-9._-]*(?:/[A-Za-z0-9][A-Za-z0-9._-]*)*")
private val SHA_256 = Regex("[0-9a-f]{64}")
