@file:OptIn(ExperimentalForeignApi::class)

package com.gabrii.spool8.mirror

import com.gabrii.spool8.mirror.native.mir_card
import com.gabrii.spool8.mirror.native.mir_core_t
import com.gabrii.spool8.mirror.native.mir_std
import com.gabrii.spool8.mirror.native.wcore_ask
import com.gabrii.spool8.mirror.native.wcore_close
import com.gabrii.spool8.mirror.native.wcore_feed
import com.gabrii.spool8.mirror.native.wcore_frame
import com.gabrii.spool8.mirror.native.wcore_open
import com.gabrii.spool8.mirror.native.wcore_reset
import com.gabrii.spool8.mirror.native.wcore_t
import com.gabrii.spool8.mirror.native.wcore_waits
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ShortVar
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.get
import kotlinx.cinterop.invoke
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import platform.posix.memcpy

/** A release's core, in the interpreter that is linked into the app (clients/mirror/wasm/wcore.h). */
private class OpenedMirrorCore(private var core: CPointer<wcore_t>?) : MirrorCore {
    override val list = ShortArray(MirrorCore.LIST_MAX)

    override fun reset() {
        core?.let { wcore_reset(it) }
    }

    override fun feed(msg: Int, body: ByteArray): MirrorCore.Fed {
        val its = core ?: return MirrorCore.Fed.FAILED
        return if (body.isEmpty()) fedOf(wcore_feed(its, msg, null, 0))
        else body.usePinned { fedOf(wcore_feed(its, msg, it.addressOf(0).reinterpret(), body.size)) }
    }

    override fun frame(nowMs: Long): Int = memScoped {
        val its = core ?: return -1
        val words = alloc<CPointerVar<ShortVar>>()
        val n = wcore_frame(its, nowMs.toUInt(), words.ptr)
        if (n in 1..list.size) {
            list.usePinned { memcpy(it.addressOf(0), words.value, (n * 2).convert()) }
        }
        n
    }

    override fun ask(): ByteArray? = memScoped {
        val its = core ?: return null
        val out = allocArray<UByteVar>(16)
        val n = wcore_ask(its, out)
        if (n > 0) ByteArray(n) { out[it].toByte() } else null
    }

    override fun isWaiting(): Boolean = core?.let { wcore_waits(it) != 0 } ?: false

    override fun close() {
        wcore_close(core)
        core = null
    }
}

internal actual suspend fun openMirrorCore(file: ByteArray): MirrorCore? = withContext(Dispatchers.Default) {
    if (file.isEmpty()) null
    else file.usePinned { wcore_open(it.addressOf(0).reinterpret(), file.size.convert()) }?.let { OpenedMirrorCore(it) }
}

/** The core linked into the app: its table of functions (clients/mirror/core/api.h). */
private class LinkedMirrorCore(private val core: mir_core_t) : MirrorCore {
    override val build: Int = core.build
    override val list = ShortArray(MirrorCore.LIST_MAX)

    override fun reset() = core.reset!!()

    override fun feed(msg: Int, body: ByteArray): MirrorCore.Fed =
        if (body.isEmpty()) fedOf(core.feed!!(msg, null, 0))
        else body.usePinned { fedOf(core.feed!!(msg, it.addressOf(0).reinterpret(), body.size)) }

    override fun frame(nowMs: Long): Int {
        val words = core.frame!!(nowMs.toUInt())
        if (words in 1..list.size) {
            list.usePinned { memcpy(it.addressOf(0), core.list!!(), (words * 2).convert()) }
        }
        return words
    }

    override fun ask(): ByteArray? = memScoped {
        val out = allocArray<UByteVar>(16)
        val n = core.ask!!(out)
        if (n > 0) ByteArray(n) { out[it].toByte() } else null
    }

    override fun sample(page: Int, theme: ByteArray): Boolean =
        theme.copyOf(48).usePinned { fedOf(core.sample!!(page, it.addressOf(0).reinterpret())) } == MirrorCore.Fed.RUNNING

    override fun isWaiting(): Boolean = core.waits!!() != 0
}

internal actual fun loadMirrorCore(edition: MirrorEdition, then: (MirrorCore?) -> Unit) =
    then(LinkedMirrorCore(if (edition == MirrorEdition.SD_CARD) mir_card else mir_std))
