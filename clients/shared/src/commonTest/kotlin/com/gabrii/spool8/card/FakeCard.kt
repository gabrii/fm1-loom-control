package com.gabrii.spool8.card

import com.gabrii.spool8.link.Fm1Frame
import com.gabrii.spool8.link.crc32
import com.gabrii.spool8.link.le16
import com.gabrii.spool8.link.le32
import com.gabrii.spool8.link.u16
import com.gabrii.spool8.link.u32
import com.gabrii.spool8.link.u8

/** An FM-1's card as fm1-base's device/files.c answers for it: files by their path, null for a folder. */
internal class FakeCard {
    val files = linkedMapOf<String, ByteArray?>()
    var isIn = true

    /** An older firmware knows no streamed reads. */
    var streams = true

    fun put(path: String, bytes: ByteArray = ByteArray(0)) {
        folders(path.substringBeforeLast('/'))
        files[path] = bytes
    }

    fun folders(path: String) {
        path.split('/').drop(1).filter { it.isNotEmpty() }.fold("") { at, name -> "$at/$name".also { files.getOrPut(it) { null } } }
    }

    fun answer(message: ByteArray): List<ByteArray> {
        val frame = Fm1Frame.of(message) ?: return emptyList()
        if (frame.cmd !in 0x70..0x77 || frame.cmd == 0x77 && !streams) return emptyList()
        val extra = mutableListOf<ByteArray>()
        val body = if (!isIn) byteArrayOf(1) else answer(frame.cmd, frame.body, extra)
        return (extra.map { Fm1Frame(0x78, it) } + Fm1Frame(frame.cmd, body)).map { it.toSysEx() }
    }

    private fun isFolder(path: String) = path.isEmpty() || files.containsKey(path) && files[path] == null

    private fun answer(cmd: Int, b: ByteArray, extra: MutableList<ByteArray>): ByteArray {
        fun path(at: Int) = b.decodeToString(at, (at until b.size).first { b[it] == 0.toByte() })
        fun status(s: Int) = byteArrayOf(s.toByte())
        return when (cmd) {
            0x70 -> {
                val folder = path(2).trimEnd('/')
                if (!isFolder(folder)) return status(2)
                val all = files.entries.filter { it.key.substringBeforeLast('/') == folder }
                var out = ByteArray(0)
                for (i in b.u16(0) until all.size) {
                    val (p, bytes) = all[i]
                    val name = p.substringAfterLast('/').encodeToByteArray()
                    val isCut = out.isEmpty() && name.size > 119
                    val entry = byteArrayOf(((if (bytes == null) 1 else 0) + if (isCut) 2 else 0).toByte()) +
                        le32(bytes?.size?.toLong() ?: 0) + le32(DATE) + (if (isCut) name.copyOf(119) else name) + 0
                    if (3 + out.size + entry.size > 132) return status(0) + le16(i) + out
                    out += entry
                }
                status(0) + le16(0xFFFF) + out
            }
            0x71 -> {
                val p = path(0)
                if (p !in files) return status(2) // (the card itself too)
                val bytes = files[p]
                byteArrayOf(0, if (bytes == null) 1 else 0) + le32(bytes?.size?.toLong() ?: 0) + le32(DATE) +
                    le32(bytes?.let { crc32(it) } ?: 0)
            }
            0x72 -> {
                val bytes = files[path(4)] ?: return status(2)
                val at = b.u32(0).toInt()
                if (at > bytes.size) return status(5)
                status(0) + le32(b.u32(0)) + bytes.copyOfRange(at, minOf(at + 120, bytes.size))
            }
            0x73 -> {
                val p = b.decodeToString(5, 5 + b.u8(4))
                val at = b.u32(0)
                if (!isFolder(p.substringBeforeLast('/'))) return status(2)
                if (isFolder(p)) return status(6)
                if (at == 0L) files[p] = ByteArray(0)
                val bytes = files[p] ?: return status(2)
                if (at != bytes.size.toLong()) return status(5) + le32(bytes.size.toLong())
                files[p] = bytes + b.copyOfRange(5 + b.u8(4), b.size)
                status(0) + le32(files[p]!!.size.toLong())
            }
            0x74 -> {
                val p = path(0)
                if (p !in files) return status(2)
                if (files.keys.any { it.startsWith("$p/") }) return status(6)
                files.remove(p)
                status(0)
            }
            0x75 -> {
                val from = path(0)
                val to = path(from.encodeToByteArray().size + 1)
                if (from !in files) return status(if (files[to] != null) 0 else 2)
                if (isFolder(to)) return status(6)
                files[to] = files.remove(from)
                status(0)
            }
            0x76 -> {
                folders(path(0))
                status(0)
            }
            else -> {
                val bytes = files[path(8)] ?: return status(2)
                val at = b.u32(0).toInt()
                if (at % 512 != 0) return status(4)
                if (at > bytes.size) return status(5)
                val end = if (b.u32(4) == 0L) bytes.size else minOf(bytes.size, at + b.u32(4).toInt())
                for (s in at until end step 512) extra += le32(s.toLong()) + bytes.copyOfRange(s, minOf(s + 512, end))
                status(0) + le32((end - at).toLong()) + le32(bytes.size.toLong())
            }
        }
    }

    private companion object {
        const val DATE = 0x5C21_6000L
    }
}
