package com.gabrii.spool8.library

import kotlin.js.Promise

/** A download, and the browser's file chooser, which opens only right after a click or a key. */
internal class BrowserFileExchange : FileExchange {
    /** True always: a browser doesn't tell what becomes of a download. */
    override suspend fun give(name: String, bytes: ByteArray): Boolean {
        download(safeFileName(name), bytes.toJsInPieces())
        return true
    }

    override suspend fun take(): TakenFile? {
        val file = choose(".loom8,.bin,.thm").result() ?: return null
        if (file.size > MOST_TAKEN) throw tooLarge()
        return try {
            TakenFile(file.name, bytesInPiecesOf(bytesIn(file).result()))
        } catch (e: BrowserError) {
            throw cannotTake(e)
        }
    }
}

private external interface JsFile : JsAny {
    val name: String
    val size: Double
}

private fun download(name: String, bytes: JsAny): Unit = js(
    """{
        const url = URL.createObjectURL(new Blob([bytes], { type: "application/octet-stream" }));
        const link = document.createElement("a");
        link.href = url;
        link.download = name;
        link.click();
        setTimeout(() => URL.revokeObjectURL(url), 60000);
    }""",
)

private fun choose(endings: String): Promise<JsFile?> = js(
    """new Promise(done => {
        const chooser = document.createElement("input");
        chooser.type = "file";
        chooser.accept = endings;
        chooser.onchange = () => done(chooser.files[0] || null);
        chooser.oncancel = () => done(null);
        chooser.click();
    })""",
)

private fun bytesIn(file: JsFile): Promise<JsAny> = js("file.arrayBuffer().then(all => new Uint8Array(all))")
