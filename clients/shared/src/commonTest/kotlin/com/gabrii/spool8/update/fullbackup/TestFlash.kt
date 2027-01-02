package com.gabrii.spool8.update.fullbackup

import com.gabrii.spool8.link.le16
import com.gabrii.spool8.link.le32
import com.gabrii.spool8.update.install.TestPackage
import com.gabrii.spool8.update.install.crc16
import com.gabrii.spool8.update.install.deciphered

/** A whole flash as M-Flasher's tests make one (web/test/formats.test.mjs, firmwareImage), with a bootloader in it as well. */
internal object TestFlash {
    private const val KEY = 0x980F

    /** [bootloader] is m-bootloader's version, "" for M-VAVE's, null for none. [app] starts at 0x4100, and "VM" is at [savesAt]. */
    fun of(app: ByteArray, savesAt: Long = 0x93000, bootloader: String? = ""): ByteArray {
        val flash = ByteArray(FLASH_SIZE) { -1 }
        line(0, "app.bin", 0x100, app.size.toLong(), 0x82, crc16(app), KEY).copyInto(flash, 0x4000)
        line(1, "VM", savesAt, 0x1000, 0x92, 0xFFFF, KEY).copyInto(flash, 0x4020)
        for (at in app.indices step 32) {
            val plain = app.copyOfRange(at, minOf(at + 32, app.size))
            deciphered(plain, 0, plain.size, KEY xor ((0x100 + at) ushr 2)).copyInto(flash, 0x4100 + at)
        }
        if (bootloader != null) TestPackage.putBootloader(flash, bootloader)
        return flash
    }

    fun of(texts: String, savesAt: Long = 0x93000, bootloader: String? = ""): ByteArray =
        of(texts.encodeToByteArray(), savesAt, bootloader)

    private fun line(n: Int, name: String, at: Long, size: Long, attribute: Int, sum: Int, key: Int): ByteArray {
        val line = ByteArray(32)
        le16(sum).copyInto(line, 2)
        le32(at).copyInto(line, 4)
        le32(size).copyInto(line, 8)
        line[12] = attribute.toByte()
        name.encodeToByteArray().copyInto(line, 16)
        le16(crc16(line, 2)).copyInto(line)
        return deciphered(line, 0, 32, if (key == KEY) key xor (n * 8) else key)
    }
}
