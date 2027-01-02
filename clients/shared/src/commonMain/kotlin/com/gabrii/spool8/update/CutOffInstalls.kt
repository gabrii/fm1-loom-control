package com.gabrii.spool8.update

import com.gabrii.spool8.library.FileStore
import com.gabrii.spool8.mirror.MirrorEdition
import com.gabrii.spool8.update.install.BegunInstall
import com.gabrii.spool8.update.install.BegunInstallFile
import com.gabrii.spool8.update.install.BegunInstalls
import com.gabrii.spool8.update.install.LoomIdentity
import kotlin.concurrent.Volatile
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal data class CutOffInstall(
    val edition: MirrorEdition,
    val release: Release,
    val sounds: SoundsPlan,
    /** What was saved first, by its ids in the library. */
    val backups: List<String> = emptyList(),
) {
    /** [fm1] says that it has it, finished. */
    fun runsOn(fm1: Fm1Firmware?): Boolean = fm1?.identity != null && fm1.identity == LoomIdentity.of(edition, release.version) &&
        (fm1.build == null || fm1.build == release.build)
}

/**
 * The installs that were begun and didn't end, one of an edition, kept in [files]: an FM-1 that waits for the rest of one may
 * not say which, and the other edition's could leave it unable to start.
 */
internal class CutOffInstalls(private val files: FileStore) {
    private val last = BegunInstallFile(files)

    @Volatile
    private var installs: List<CutOffInstall>? = null

    /** Once [all] has read them. */
    val known: List<CutOffInstall> get() = installs.orEmpty()

    suspend fun all(): List<CutOffInstall> = installs ?: load().also { installs = it }

    suspend fun add(install: CutOffInstall) = keep(all().filter { it.edition != install.edition } + install)

    /** The installer's own note goes too, unless it's the other edition's. */
    suspend fun remove(edition: MirrorEdition) {
        if (all().any { it.edition == edition }) keep(all().filter { it.edition != edition })
        quietly { if (last.read()?.edition == edition) last.write(null) }
    }

    /**
     * For the installer, which knows when the FM-1 begins to wait for [install], and when it doesn't any more. It checks that by
     * itself too, with a file of its own.
     */
    fun of(install: CutOffInstall): BegunInstalls = object : BegunInstalls {
        override suspend fun read(): BegunInstall? = last.read()
        override suspend fun write(begun: BegunInstall?) {
            if (begun != null) add(install) else remove(install.edition)
            last.write(begun)
        }
    }

    /** The person said which one it is: the last that was begun may be another FM-1's. */
    suspend fun forgetLast() {
        quietly { last.write(null) }
    }

    private suspend fun keep(new: List<CutOffInstall>) {
        installs = new
        quietly { if (new.isEmpty()) files.remove(FILE) else files.write(FILE, Json.encodeToString(new).encodeToByteArray()) }
    }

    private suspend fun load(): List<CutOffInstall> = quietly {
        files.read(FILE)?.let { LENIENT.decodeFromString<List<CutOffInstall>>(it.decodeToString()) }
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
        const val FILE = "installs.cut-off"
        private val LENIENT = Json { ignoreUnknownKeys = true }
    }
}
