package com.gabrii.spool8.mirror

import com.gabrii.spool8.library.BrowserError
import com.gabrii.spool8.library.result
import com.gabrii.spool8.web.errorText
import com.gabrii.spool8.web.logWarning
import com.gabrii.spool8.web.toJs
import kotlin.js.Promise

/**
 * A core as a WebAssembly file (clients/mirror/core/api.h's functions, its memory): the app's own, one of two beside the app's
 * files, or a release's. Where it falls over it gives -1 from then on, as in the interpreter that the other platforms have.
 */
private external interface CoreExports : JsAny

private class WasmMirrorCore(private val core: CoreExports, private val isOwn: Boolean) : MirrorCore {
    override val build: Int? = if (isOwn) called(core, "mir_build", 0, 0, 0) else null
    override val list = ShortArray(MirrorCore.LIST_MAX)
    private val io = called(core, "mir_io", 0, 0, 0)
    private var hasFailed = io < 0

    private fun call(name: String, a: Int = 0, b: Int = 0, c: Int = 0): Int {
        val answer = if (hasFailed) -1 else called(core, name, a, b, c)
        if (answer < 0) hasFailed = true
        return answer
    }

    override fun reset() {
        call("mir_reset")
    }

    override fun feed(msg: Int, body: ByteArray): MirrorCore.Fed {
        if (hasFailed) return MirrorCore.Fed.FAILED
        val n = body.size.coerceAtMost(IO_BYTES)
        putBytes(core, io, body.toJs(), n)
        return fedOf(call("mir_feed", msg, io, n))
    }

    override fun frame(nowMs: Long): Int {
        val words = call("mir_frame", nowMs.toInt())
        if (words > list.size) hasFailed = true
        if (hasFailed) return -1
        if (words > 0) {
            // (as one text: a call into JavaScript for each word would cost more than drawing them)
            val text = wordsAt(core, call("mir_list"), words)
            if (text.length != words) hasFailed = true
            if (hasFailed) return -1
            for (i in 0 until words) list[i] = text[i].code.toShort()
        }
        return words
    }

    override fun ask(): ByteArray? {
        val n = call("mir_ask", io).coerceAtMost(IO_BYTES)
        return if (n > 0) ByteArray(n) { byteAt(core, io + it).toByte() } else null
    }

    override fun sample(page: Int, theme: ByteArray): Boolean {
        if (!isOwn || hasFailed) return false
        putBytes(core, io, theme.toJs(), theme.size.coerceAtMost(IO_BYTES))
        return fedOf(call("mir_sample", page, io)) == MirrorCore.Fed.RUNNING
    }

    override fun isWaiting(): Boolean = call("mir_waits") > 0

    /** (its memory goes with this object) */
    override fun close() {
        hasFailed = true
    }

    private companion object {
        const val IO_BYTES = 256
    }
}

/**
 * What a function of the core gives, or -1 when it falls over. A frame that the core leaves halfway (core/guard.h) ends in a trap
 * here: it's told so, and goes on.
 */
private fun called(core: CoreExports, name: String, a: Int, b: Int, c: Int): Int = js(
    """{
        try { return core[name](a, b, c) | 0; } catch (e) {
            if (name !== "mir_frame" || !(e instanceof WebAssembly.RuntimeError)) return -1;
            try { return core.mir_left(); } catch (e) { return -1; }
        }
    }""",
)

private fun putBytes(core: CoreExports, at: Int, bytes: JsAny, n: Int): Unit =
    js("new Uint8Array(core.memory.buffer, at, n).set(bytes.subarray(0, n))")

private fun byteAt(core: CoreExports, at: Int): Int = js("new Uint8Array(core.memory.buffer, at, 1)[0]")

private fun wordsAt(core: CoreExports, at: Int, n: Int): String = js(
    """{
        if (at < 0 || at % 2 || at + n * 2 > core.memory.buffer.byteLength) return "";
        const words = new Uint16Array(core.memory.buffer, at, n);
        let text = "";
        for (let i = 0; i < n; i += 8192) text += String.fromCharCode.apply(null, words.subarray(i, Math.min(n, i + 8192)));
        return text;
    }""",
)

/** Broken off for a file that is no core, or lacks one of its functions. */
private fun openCore(file: JsAny): Promise<CoreExports> = js(
    """WebAssembly.instantiate(file, {}).then(m => {
        const core = m.instance.exports;
        for (const name of ["mir_reset", "mir_feed", "mir_frame", "mir_list", "mir_ask", "mir_io", "mir_left", "mir_waits"])
            if (typeof core[name] !== "function") throw new Error("no " + name);
        if (!(core.memory instanceof WebAssembly.Memory)) throw new Error("no memory");
        return core;
    })""",
)

private fun fetchCore(file: String): Promise<CoreExports> = js(
    """fetch(file).then(r => { if (!r.ok) throw new Error(file + ": " + r.status); return r.arrayBuffer(); })
        .then(b => WebAssembly.instantiate(b, {})).then(m => m.instance.exports)""",
)

internal actual suspend fun openMirrorCore(file: ByteArray): MirrorCore? = try {
    WasmMirrorCore(openCore(file.toJs()).result(), isOwn = false)
} catch (e: BrowserError) {
    logWarning("A release's pages can't be opened: " + e.message)
    null
}

internal actual fun loadMirrorCore(edition: MirrorEdition, then: (MirrorCore?) -> Unit) {
    fetchCore(if (edition == MirrorEdition.SD_CARD) "mirror_card.wasm" else "mirror_std.wasm").then(
        onFulfilled = {
            then(WasmMirrorCore(it, isOwn = true))
            null
        },
        onRejected = {
            logWarning("The screen mirror didn't load: " + errorText(it))
            then(null)
            null
        },
    )
}
