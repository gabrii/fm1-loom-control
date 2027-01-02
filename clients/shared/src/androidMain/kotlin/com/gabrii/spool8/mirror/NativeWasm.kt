package com.gabrii.spool8.mirror

import androidx.annotation.Keep
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The C functions that run a release's core (clients/mirror/wasm/jni.c): each has the one that [open] gave, until [close]. */
@Keep
internal object NativeWasm {
    /** 0 for a file that is no core. */
    @JvmStatic external fun open(file: ByteArray): Long
    @JvmStatic external fun close(core: Long)
    @JvmStatic external fun reset(core: Long)
    @JvmStatic external fun feed(core: Long, msg: Int, body: ByteArray): Int
    @JvmStatic external fun frame(core: Long, ms: Int, list: ShortArray): Int
    @JvmStatic external fun ask(core: Long, out: ByteArray): Int
    @JvmStatic external fun waits(core: Long): Int
}

private class OpenedMirrorCore(private var core: Long) : MirrorCore {
    override val list = ShortArray(MirrorCore.LIST_MAX)
    private val asked = ByteArray(16)

    override fun reset() {
        if (core != 0L) NativeWasm.reset(core)
    }

    override fun feed(msg: Int, body: ByteArray): MirrorCore.Fed = fedOf(if (core == 0L) -1 else NativeWasm.feed(core, msg, body))
    override fun frame(nowMs: Long): Int = if (core == 0L) -1 else NativeWasm.frame(core, nowMs.toInt(), list)
    override fun ask(): ByteArray? = (if (core == 0L) 0 else NativeWasm.ask(core, asked)).let { if (it > 0) asked.copyOf(it) else null }
    override fun isWaiting(): Boolean = core != 0L && NativeWasm.waits(core) != 0

    override fun close() {
        if (core != 0L) NativeWasm.close(core)
        core = 0
    }
}

internal actual suspend fun openMirrorCore(file: ByteArray): MirrorCore? = withContext(Dispatchers.Default) {
    try {
        System.loadLibrary("wasmcore")
        NativeWasm.open(file).takeIf { it != 0L }?.let { OpenedMirrorCore(it) }
    } catch (_: UnsatisfiedLinkError) {
        null // (a processor it isn't built for)
    }
}
