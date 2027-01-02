package com.gabrii.spool8.update

import com.gabrii.spool8.library.FileStore
import com.gabrii.spool8.mirror.MirrorEdition
import com.gabrii.spool8.update.install.LoomIdentity
import kotlin.concurrent.Volatile
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal data class BegunInstall(val edition: MirrorEdition, val release: Release, val sounds: SoundsPlan) {
    /** What the FM-1 says it runs once it's finished. */
    val identity: String? get() = LoomIdentity.of(edition, release.version)
}

/**
 * The installs that were begun and didn't end, one of an edition, kept in [files]: an FM-1 that waits for the rest of one doesn't
 * say which, and the other edition's could leave it unable to start.
 */
internal class BegunInstalls(private val files: FileStore) {
    @Volatile
    private var installs: List<BegunInstall>? = null

    /** Once [all] has read them. */
    val known: List<BegunInstall> get() = installs.orEmpty()

    suspend fun all(): List<BegunInstall> = installs ?: load().also { installs = it }

    suspend fun add(install: BegunInstall) = keep(all().filter { it.edition != install.edition } + install)

    suspend fun remove(edition: MirrorEdition) {
        if (all().any { it.edition == edition }) keep(all().filter { it.edition != edition })
    }

    private suspend fun keep(new: List<BegunInstall>) {
        installs = new
        quietly { if (new.isEmpty()) files.remove(FILE) else files.write(FILE, Json.encodeToString(new).encodeToByteArray()) }
    }

    private suspend fun load(): List<BegunInstall> = quietly {
        files.read(FILE)?.let { LENIENT.decodeFromString<List<BegunInstall>>(it.decodeToString()) }
    }.orEmpty()

    /** (a full disk or a damaged file: the person is asked then, when it comes to that) */
    private suspend fun <T> quietly(work: suspend () -> T): T? = try {
        work()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    internal companion object {
        /** In the [FileStore], beside [ReleaseFeed.KEPT_FILE]. */
        const val FILE = "installs.begun"
        private val LENIENT = Json { ignoreUnknownKeys = true }
    }
}
