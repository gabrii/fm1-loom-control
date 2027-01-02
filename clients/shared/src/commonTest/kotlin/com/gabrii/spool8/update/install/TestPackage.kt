package com.gabrii.spool8.update.install

import com.gabrii.spool8.link.crc32
import com.gabrii.spool8.link.le16
import com.gabrii.spool8.link.le32

/** A package as base/bsp/tools/fm1pkg.py makes one, small. What the FM-1 says it runs is in its flash.bin too ([FakeFm1]). */
internal class TestPackage(
    val identity: String,
    val flash: ByteArray = flashOf(identity),
    val loader: ByteArray = updateLoader("FELUCCA-LOADER-1"),
    resources: ByteArray? = null,
    /** Where the region goes in the flash: in its entry, for the update loader. */
    resourcesBase: Int = 0,
) {
    /** Each part's place in the image. */
    val flashAt = 0x400
    val loaderAt = flashAt + flash.size
    val resourcesAt = (loaderAt + loader.size + 63) / 64 * 64
    private val padded = resources?.let { r -> ByteArray((r.size + SECTOR - 1) / SECTOR * SECTOR) { if (it < r.size) r[it] else -1 } }

    val image: ByteArray = ByteArray(if (padded != null) resourcesAt + padded.size else loaderAt + loader.size).also { image ->
        flash.copyInto(image, flashAt)
        loader.copyInto(image, loaderAt)
        padded?.copyInto(image, resourcesAt)
        val parts = listOfNotNull(
            entry(0, flashAt, flash),
            entry(100, loaderAt, loader),
            padded?.let { entry(101, resourcesAt, it).also { e -> le32(resourcesBase.toLong()).copyInto(e, 0x14) } },
        )
        parts.forEachIndexed { i, e -> ciphered(e).copyInto(image, 0x40 + i * 0x50) }
        val list = crc16(image, 0x40, 0x40 + parts.size * 0x50)
        val header = ByteArray(0x40)
        le16(list).copyInto(header, 2)
        le32(image.size.toLong()).copyInto(header, 4)
        le16(parts.size).copyInto(header, 8)
        le16(crc16(header, 2)).copyInto(header)
        ciphered(header).copyInto(image)
    }

    val file: ByteArray = packed(identity, image)

    companion object {
        /** The image with the identity's letters among it, one after each of the first 20 blocks. */
        fun packed(identity: String, image: ByteArray): ByteArray {
            var file = ByteArray(0)
            for (i in 0 until 20) {
                val letter = if (i < identity.length) identity[i].code + i + 1 else 0x7D
                file += image.copyOfRange(i * 47, (i + 1) * 47) + letter.toByte()
            }
            return file + image.copyOfRange(20 * 47, image.size)
        }

        private fun entry(type: Int, at: Int, bytes: ByteArray): ByteArray = ByteArray(0x50).also {
            le16(type).copyInto(it)
            le16(crc16(bytes)).copyInto(it, 4)
            le32(at.toLong()).copyInto(it, 8)
            le32(bytes.size.toLong()).copyInto(it, 12)
        }

        fun ciphered(bytes: ByteArray): ByteArray {
            var key = 0xFFFF
            return ByteArray(bytes.size) { i ->
                val b = (bytes[i].toInt() xor key).toByte()
                key = (key shl 1) and 0xFFFF xor (if (key and 0x8000 != 0) 0x1021 else 0)
                b
            }
        }

        fun noise(size: Int, seed: Int): ByteArray {
            var x = seed * 7919 + 1
            return ByteArray(size) {
                x = x xor (x shl 13)
                x = x xor (x ushr 17)
                x = x xor (x shl 5)
                x.toByte()
            }
        }

        /** The boot area and then the app, of which every third sector is this firmware's own. */
        fun flashOf(identity: String, sectors: Int = SECTORS, build: Int? = null): ByteArray {
            val flash = noise(APP + sectors * SECTOR, 1)
            putBootloader(flash)
            for (i in 0 until sectors step 3) noise(SECTOR, identity.hashCode() + i).copyInto(flash, APP + i * SECTOR)
            // (its first 32 bytes are right, which the FM-1 reads with its own chip's key)
            le16(crc16(flash, APP + 2, APP + 32)).copyInto(flash, APP)
            // (as SPOOL-8's own image has it, enciphered: the same way back)
            build?.let { "SPOOL-8 build $it interface 1\u0000".encodeToByteArray() }?.let { text ->
                val line = ByteArray(64).also { text.copyInto(it, 3) }
                line.copyInto(flash, APP + 0x1240)
                appBytes(flash, 0x1240, line.size)!!.copyInto(flash, APP + 0x1240)
            }
            return flash.also { (identity + "\u0000").encodeToByteArray().copyInto(it, IDENTITY_AT) }
        }

        const val SECTORS = 8

        /** The bootloader, as chip/ota.c has to find it before it takes another maker's package. M-VAVE's has no [version]. */
        fun putBootloader(flash: ByteArray, version: String = "") {
            val program = ByteArray(0x400) { (it * 7).toByte() }
            if (version.isNotEmpty()) {
                program.fill(0, 0x40, 0x70)
                "AC79BLID".encodeToByteArray().copyInto(program, 0x40)
                "fm1".encodeToByteArray().copyInto(program, 0x48)
                version.encodeToByteArray().copyInto(program, 0x50)
            }
            val head = ByteArray(16)
            le16(1).copyInto(head)
            le16(program.size).copyInto(head, 2)
            le32(0x01C02000).copyInto(head, 4)
            le32(16).copyInto(head, 8)
            le16(crc16(program)).copyInto(head, 12)
            le16(crc16(head, 0, 14)).copyInto(head, 14)
            val top = ByteArray(32) { it.toByte() }
            le16(crc16(top, 2)).copyInto(top)
            val line = ByteArray(32)
            le16(crc16(head + program)).copyInto(line, 2)
            le32(0xA0).copyInto(line, 4)
            le32(16L + program.size).copyInto(line, 8)
            "uboot.boot".encodeToByteArray().copyInto(line, 16)
            le16(crc16(line, 2)).copyInto(line)
            ciphered(top).copyInto(flash)
            ciphered(line).copyInto(flash, 0x20)
            ciphered(head).copyInto(flash, 0xA0)
            ciphered(program).copyInto(flash, 0xB0)
        }

        const val IDENTITY_AT = 0x4020

        /** An ota.bin that felucca-bsp's chip/ota.c takes: its two heads and sums right, and whose it is where it looks. */
        fun updateLoader(mark: String, size: Int = 0x900): ByteArray {
            val body = noise(size, 3)
            val inner = ByteArray(32)
            le32(0x8000).copyInto(inner, 4)
            le32(0x01C0A800).copyInto(inner, 8)
            le16(crc16(inner, 2)).copyInto(inner)
            inner.copyInto(body)
            mark.encodeToByteArray().copyInto(body, 0x28)
            val head = ByteArray(32)
            le16(crc16(body)).copyInto(head, 2)
            le32(0x20).copyInto(head, 4)
            le32(body.size.toLong()).copyInto(head, 8)
            head[12] = 0x41
            le16(crc16(head, 2)).copyInto(head)
            return head + body
        }

        fun resourcesOf(seed: Int, size: Int = 1_500): ByteArray {
            val payload = noise(size, seed)
            val head = ByteArray(32)
            "RES1".encodeToByteArray().copyInto(head)
            le32(payload.size.toLong()).copyInto(head, 4)
            le32(crc32(payload)).copyInto(head, 8)
            le32(crc32(head, 0, 28)).copyInto(head, 28)
            return head + payload
        }
    }
}
