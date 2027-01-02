package com.gabrii.spool8.theme

import com.gabrii.spool8.library.FileStore
import com.gabrii.spool8.library.LibraryException
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The themes on this device: the person's own, each in a small file, and those that come with the app. Of these the originals stay
 * as they are. Another one ([Themes.POUNAMU]) has a file once it was edited or removed, and that counts.
 */
class ThemeLibrary(
    private val files: FileStore,
    /** Milliseconds since 1970. */
    private val now: () -> Long,
) {
    private val list = MutableStateFlow<List<AppTheme>?>(null)

    /** The person's own first, the newest before the others, and the originals last. Null until they were read. */
    val themes: StateFlow<List<AppTheme>?> = list.asStateFlow()

    /** One change after the other. */
    private val changes = Mutex()

    /** Reads what is there. Once more, and it finds what another window of the browser saved meanwhile. */
    suspend fun open() = change(CANNOT_READ) { load() }

    /** Keeps [theme] as a new one, unless the very same is here: then it's that one. */
    suspend fun add(theme: FmTheme): AppTheme = change(CANNOT_SAVE) {
        val all = list.value ?: load()
        all.firstOrNull { it.theme == theme } ?: run {
            val stamp = maxOf(now(), all.maxOf { stampOf(it.id) } + 1) // (two at once, or the device's clock set back)
            val its = AppTheme("$stamp-${Random.nextInt(0x10000).toString(16).padStart(4, '0')}", theme)
            write(its.id, KeptTheme(ThemeCode.write(theme)))
            show(all + its)
            its
        }
    }

    /** The theme [id] is [theme] from now on. Not for an original. */
    suspend fun replace(id: String, theme: FmTheme): AppTheme = change(CANNOT_SAVE) {
        val all = list.value ?: load()
        val old = all.firstOrNull { it.id == id && Themes.original(id) == null } ?: throw LibraryException("This theme isn't here any more.")
        val its = AppTheme(id, theme, by = old.by)
        write(id, KeptTheme(ThemeCode.write(theme)))
        show(all - old + its)
        its
    }

    /** Nothing when it's gone already, or an original. */
    suspend fun remove(id: String) = change(CANNOT_SAVE) {
        val all = list.value ?: load()
        val old = all.firstOrNull { it.id == id && Themes.original(id) == null } ?: return@change
        if (Themes.shipped.any { it.id == id }) write(id, KeptTheme(code = null)) else files.remove(id + ENDING)
        show(all - old)
    }

    private suspend fun load(): List<AppTheme> {
        val found = files.names().filter { it.endsWith(ENDING) }.mapNotNull { name ->
            val id = name.removeSuffix(ENDING)
            // (one that can't be read stays where it is: a newer app may have written it)
            runCatching { files.read(name)?.let { JSON.decodeFromString<KeptTheme>(it.decodeToString()) } }
                .onFailure { if (it is CancellationException) throw it }
                .getOrNull()?.let { id to it }
        }.toMap()
        val own = found.filterKeys { id -> OWN_ID.matches(id) }.mapNotNull { (id, its) -> its.theme?.let { AppTheme(id, it) } }
        val shipped = (Themes.shipped - Themes.originals.toSet()).mapNotNull { its ->
            val kept = found[its.id] ?: return@mapNotNull its
            if (kept.code == null) null else AppTheme(its.id, kept.theme ?: its.theme, by = its.by)
        }
        return show(own + shipped)
    }

    private fun show(all: List<AppTheme>): List<AppTheme> {
        val (own, shipped) = all.partition { OWN_ID.matches(it.id) }
        val sorted = own.sortedByDescending { stampOf(it.id) } + shipped.filter { Themes.original(it.id) == null } + Themes.originals
        list.value = sorted
        return sorted
    }

    private suspend fun write(id: String, its: KeptTheme) = files.write(id + ENDING, JSON.encodeToString(its).encodeToByteArray())

    /** What has begun is finished, also when whoever asked for it is gone. */
    private suspend fun <T> change(ifNot: String, block: suspend () -> T): T = changes.withLock {
        withContext(NonCancellable) {
            try {
                block()
            } catch (e: LibraryException) {
                throw e
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) { // (the browser's own errors are no Exceptions)
                throw LibraryException(ifNot, e)
            }
        }
    }
}

/** What a theme's file has. Without a [code] it's one of the app's that the person removed. */
@Serializable
private class KeptTheme(val code: String? = null) {
    val theme: FmTheme? get() = code?.let { ThemeCode.read(it) as? ThemeCode.Read.Theme }?.theme
}

private val JSON = Json { ignoreUnknownKeys = true }

private const val ENDING = ".theme.json"
private val OWN_ID = Regex("""\d{1,18}-[0-9a-f]{4}""")

private fun stampOf(id: String): Long = id.substringBefore('-').toLongOrNull() ?: 0L

private const val CANNOT_READ = "The themes on this device can't be read now."
private const val CANNOT_SAVE = "That couldn't be saved on this device. Is there any room left?"
