package com.gabrii.spool8.update.fullbackup

import com.gabrii.spool8.assertEquals
import com.gabrii.spool8.assertFalse
import com.gabrii.spool8.assertNull
import com.gabrii.spool8.assertTrue
import com.gabrii.spool8.library.EntryKind
import com.gabrii.spool8.library.NewEntry
import com.gabrii.spool8.mirror.MirrorEdition
import kotlin.test.Test
import kotlinx.serialization.json.Json

/** What a full backup says it holds. */
class FullBackupFileTest {
    private fun contents(texts: String, savesAt: Long = 0x93000, bootloader: String? = "") =
        FullBackupFile(TestFlash.of(texts, savesAt, bootloader)).contents

    @Test
    fun firmwaresAreCalledAsMFlasherCallsThem() {
        assertEquals(71, FIRMWARE_LABEL_CASES.size)
        for ((savesAt, called, texts) in FIRMWARE_LABEL_CASES) {
            val label = firmwareLabel(texts.encodeToByteArray(), savesAt)
            val name = label?.let { listOfNotNull(it.name, it.version, if (it.isStock) "(stock)" else null).joinToString(" ") }
            assertEquals(texts.replace('\u0000', '|'), called, name ?: "unknown")
        }
        // (a loader's name where no text ends still says that it isn't M-VAVE's own)
        for (more in listOf("ota-MiniFM_016", "x".repeat(97) + "ota-MiniFM_016\u0000")) {
            val label = firmwareLabel("FM-1_016\u0000$more".encodeToByteArray(), 0xBA000)
            assertEquals("FM-1_016", label?.name)
            assertEquals(false, label?.isStock)
        }
    }

    @Test
    fun spool8IsKnownByItsIdentityToo() {
        val card = contents("SPOOL-8\u0000FM-1_16004800\u0000STARTING SPOOL-8...\u0000SPOOL-8 SAFE MODE\u0000", bootloader = "2.4")
        assertEquals(FlashContents("SPOOL-8", "0.48", MirrorEdition.SD_CARD, isFirmwareWhole = true, "m-bootloader 2.4"), card)
        assertEquals("FM-1_918", contents("FM-1_918\u0000").firmware)
        assertEquals("FELUCCA" to "v1.8.2", contents("FM-1_918\u0000FELUCCA\u0000FELUCCA v1.8.2\u0000").let { it.firmware to it.version })
        assertEquals("M-VAVE's firmware" to "V15", contents("FM-1_015\u0000").let { it.firmware to it.version })
    }

    @Test
    fun theBootloader() {
        assertEquals("M-VAVE's bootloader", contents("FM-1_015\u0000").bootloader)
        assertEquals("m-bootloader 3.1-f71b87f", contents("FM-1_015\u0000", bootloader = "3.1-f71b87f").bootloader)
        assertEquals("An earlier m-bootloader", contents("FM-1_015\u0000", bootloader = "r7").bootloader)
        assertNull(contents("FM-1_015\u0000", bootloader = null).bootloader)
        // one damaged byte of it, anywhere
        for (at in listOf(1, 0x21, 0xA1, 0xB0, 0x300)) {
            val flash = TestFlash.of("FM-1_015\u0000", bootloader = "2.4").also { it[at] = (it[at].toInt() xor 1).toByte() }
            assertNull("$at", FullBackupFile(flash).contents.bootloader)
        }
    }

    @Test
    fun aDamagedFirmwareAndNone() {
        val flash = TestFlash.of("FM-1_918\u0000" + "x".repeat(9_000))
        assertTrue(FullBackupFile(flash).contents.isFirmwareWhole)
        flash.fill(-1, 0x5000, 0x6000)
        val cut = FullBackupFile(flash).contents
        assertFalse(cut.isFirmwareWhole)
        assertEquals("FM-1_918", cut.firmware)
        for (nothing in listOf(ByteArray(FLASH_SIZE) { -1 }, ByteArray(FLASH_SIZE), ByteArray(0), ByteArray(0x4010))) {
            assertEquals(FlashContents(null, null, null, isFirmwareWhole = false, null), FullBackupFile(nothing).contents)
        }
    }

    @Test
    fun inTheLibraryAndAsAFile() {
        val flash = TestFlash.of("FM-1_10004800\u0000STARTING SPOOL-8...\u0000SPOOL-8 SAFE MODE\u0000", bootloader = "2.4")
        val file = FullBackupFile(flash, "0102030405060708")
        val entry = file.entry("Before the install")
        assertEquals(EntryKind.FULL_BACKUP, entry.kind)
        assertEquals("SPOOL-8", entry.firmware)
        assertEquals("0.48", entry.version)
        assertEquals(MirrorEdition.STANDARD, entry.edition)
        assertEquals("m-bootloader 2.4", entry.bootloader)
        assertEquals("0102030405060708", entry.unitId?.hex)
        assertEquals(entry, Json.decodeFromString<NewEntry>(Json.encodeToString(entry)))
        assertEquals("fm1-20270102-113200-SPOOL-8-0.48.bin", file.fileName("20270102-113200"))
        assertEquals("fm1-20270102-113200.bin", FullBackupFile(ByteArray(FLASH_SIZE)).fileName("20270102-113200"))
        assertFalse("its number is in no text that may go to a log", "0102030405060708" in "$file $entry ${file.contents}")
        assertEquals(64, file.sha256.length)
    }
}
