package com.gabrii.spool8.mirror

import androidx.annotation.Keep

/** The core's C functions (clients/mirror/jni.c). Each edition is a library of its own, and [core] says whose state is meant. */
@Keep
internal object NativeMirror {
    @JvmStatic external fun standard(): Long
    @JvmStatic external fun card(): Long
    @JvmStatic external fun build(core: Long): Int
    @JvmStatic external fun reset(core: Long)
    @JvmStatic external fun feed(core: Long, msg: Int, body: ByteArray): Int
    @JvmStatic external fun frame(core: Long, ms: Int, list: ShortArray): Int
    @JvmStatic external fun ask(core: Long, out: ByteArray): Int
    @JvmStatic external fun sample(core: Long, page: Int, theme: ByteArray): Int
    @JvmStatic external fun waits(core: Long): Int
}

private class JniMirrorCore(private val core: Long) : MirrorCore {
    override val build: Int = NativeMirror.build(core)
    override val list = ShortArray(MirrorCore.LIST_MAX)
    private val asked = ByteArray(16)

    override fun reset() = NativeMirror.reset(core)

    override fun feed(msg: Int, body: ByteArray): MirrorCore.Fed = fedOf(NativeMirror.feed(core, msg, body))
    override fun frame(nowMs: Long): Int = NativeMirror.frame(core, nowMs.toInt(), list)
    override fun ask(): ByteArray? = NativeMirror.ask(core, asked).let { if (it > 0) asked.copyOf(it) else null }
    override fun sample(page: Int, theme: ByteArray): Boolean = fedOf(NativeMirror.sample(core, page, theme)) == MirrorCore.Fed.RUNNING
    override fun isWaiting(): Boolean = NativeMirror.waits(core) != 0
}

internal actual fun loadMirrorCore(edition: MirrorEdition, then: (MirrorCore?) -> Unit) = then(
    try {
        when (edition) {
            MirrorEdition.STANDARD -> {
                System.loadLibrary("mirror_std")
                JniMirrorCore(NativeMirror.standard())
            }
            MirrorEdition.SD_CARD -> {
                System.loadLibrary("mirror_card")
                JniMirrorCore(NativeMirror.card())
            }
        }
    } catch (_: UnsatisfiedLinkError) {
        null // (a processor it isn't built for)
    },
)
