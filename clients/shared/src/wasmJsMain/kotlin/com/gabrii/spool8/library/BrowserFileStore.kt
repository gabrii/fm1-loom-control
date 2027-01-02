package com.gabrii.spool8.library

import com.gabrii.spool8.web.errorName
import com.gabrii.spool8.web.errorText
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.js.Promise
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * The app's files in the browser's IndexedDB, for this site. There a write is all or nothing by itself, for two windows of the app
 * too. The browser may throw them away when the disk is nearly full and the site hasn't been used for long, unless it grants
 * to keep them; and the person does, with the site's data or a private window.
 */
internal class BrowserFileStore(private val name: String = "spool8.files") : FileStore {
    private var db: JsDb? = null
    private var asked = false

    override suspend fun names(): List<String> = onDb(::cannotRead) { namesIn(it) }.toList().map { it.toString() }

    override suspend fun read(name: String): ByteArray? = onDb(::cannotRead) { fileIn(it, name) }?.let { bytesInPiecesOf(it) }

    override suspend fun write(name: String, bytes: ByteArray) {
        val file = bytes.toJsInPieces()
        onDb(::cannotSave) { putIn(it, name, file) }
        if (!asked) askToKeep()
        asked = true
    }

    override suspend fun remove(name: String) {
        onDb(::cannotSave) { removeIn(it, name) }
    }

    private suspend fun <T : JsAny?> onDb(otherwise: (Throwable) -> LibraryException, work: (JsDb) -> Promise<T>): T = try {
        val open = db ?: openDb(name) { db = null }.result().also { db = it }
        work(open).result()
    } catch (e: BrowserError) {
        throw when (e.name) {
            "QuotaExceededError" -> noRoom(e)
            // (a browser that keeps nothing for the site, or for a private window)
            "SecurityError", "InvalidStateError", "NotSupportedError" ->
                LibraryException("The browser keeps no files for this page. Allow it to save data, or leave the private window.", e)
            else -> otherwise(e)
        }
    }
}

/** What a promise was broken with. */
internal class BrowserError(val name: String, text: String) : Exception("$name: $text")

internal suspend fun <T : JsAny?> Promise<T>.result(): T = suspendCancellableCoroutine { waiting ->
    then { value ->
        waiting.resume(value)
        null
    }.catch { error ->
        waiting.resumeWithException(BrowserError(errorName(error), errorText(error)))
        null
    }
}

private external interface JsDb : JsAny

// (gone when the person clears the site's data, or another window deletes it: then it's opened again)
private fun openDb(name: String, gone: () -> Unit): Promise<JsDb> = js(
    """new Promise((done, failed) => {
        const asked = indexedDB.open(name, 1);
        asked.onupgradeneeded = () => asked.result.createObjectStore("files");
        asked.onerror = () => failed(asked.error);
        asked.onsuccess = () => {
            const db = asked.result;
            db.onclose = () => gone();
            db.onversionchange = () => { db.close(); gone() };
            done(db);
        };
    })""",
)

private fun namesIn(db: JsDb): Promise<JsArray<JsString>> = js(
    """new Promise((done, failed) => {
        const asked = db.transaction("files").objectStore("files").getAllKeys();
        asked.onsuccess = () => done(asked.result);
        asked.onerror = () => failed(asked.error);
    })""",
)

private fun fileIn(db: JsDb, name: String): Promise<JsAny?> = js(
    """new Promise((done, failed) => {
        const asked = db.transaction("files").objectStore("files").get(name);
        asked.onsuccess = () => done(asked.result || null);
        asked.onerror = () => failed(asked.error);
    })""",
)

// (done when the transaction is, on the disk: a full one only fails then)
private fun putIn(db: JsDb, name: String, file: JsAny): Promise<JsAny?> = js(
    """new Promise((done, failed) => {
        const all = db.transaction("files", "readwrite", { durability: "strict" });
        all.oncomplete = () => done(null);
        all.onabort = () => failed(all.error);
        all.objectStore("files").put(file, name);
    })""",
)

private fun removeIn(db: JsDb, name: String): Promise<JsAny?> = js(
    """new Promise((done, failed) => {
        const all = db.transaction("files", "readwrite", { durability: "strict" });
        all.oncomplete = () => done(null);
        all.onabort = () => failed(all.error);
        all.objectStore("files").delete(name);
    })""",
)

/** Chrome and Edge decide by themselves. Firefox would ask the person, so there it isn't asked. */
private fun askToKeep(): Unit = js(
    "{ if (navigator.userAgentData && navigator.storage && navigator.storage.persist) navigator.storage.persist().catch(() => {}) }",
)
