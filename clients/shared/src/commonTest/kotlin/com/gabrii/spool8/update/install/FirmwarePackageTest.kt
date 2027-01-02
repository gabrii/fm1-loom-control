package com.gabrii.spool8.update.install

import com.gabrii.spool8.assertArrayEquals
import com.gabrii.spool8.assertEquals
import com.gabrii.spool8.assertFalse
import com.gabrii.spool8.assertNull
import com.gabrii.spool8.assertTrue
import com.gabrii.spool8.link.sha256Hex
import com.gabrii.spool8.mirror.MirrorEdition
import kotlin.test.Test

class FirmwarePackageTest {
    private val made = TestPackage("FM-1_16004801", resources = TestPackage.resourcesOf(5))

    private fun problemOf(file: ByteArray): InstallProblem? =
        (runCatching { FirmwarePackage.of(file) }.exceptionOrNull() as InstallException?)?.problem

    @Test
    fun aPackageIsReadWhole() {
        val read = FirmwarePackage.of(made.file)
        assertEquals("FM-1_16004801", read.identity)
        assertArrayEquals(made.image, read.image)
        assertEquals(sha256Hex(made.file), read.sha256)
        assertEquals(MirrorEdition.SD_CARD, read.edition)
        assertEquals("0.48.1", read.version)
        assertTrue(read.hasOurLoader)
        assertFalse(read.isMvaves)
        assertEquals(0x800 + made.loader.size, read.bytesToStage)
        assertEquals(0x420 + 2 * made.flash.size - 0x4000, read.bytesToWrite)
    }

    @Test
    fun aDamagedByteIsFoundWhereverItIs() {
        for (at in listOf(0, 0x3F, 0x44, 0x40 + 0x50, made.flashAt, made.flashAt + made.flash.size - 1, made.loaderAt, made.loaderAt + 0x40)) {
            val image = made.image.copyOf()
            image[at] = (image[at].toInt() xor 0x10).toByte()
            assertEquals("at $at", InstallProblem.DAMAGED_PACKAGE, problemOf(TestPackage.packed(made.identity, image)))
        }
        for (size in listOf(0, 959, 1_000, made.file.size - SECTOR - 1)) {
            assertEquals("cut at $size", InstallProblem.DAMAGED_PACKAGE, problemOf(made.file.copyOf(size)))
        }
    }

    @Test
    fun whatNoFm1ShouldGetIsRefused() {
        // no update loader of ours, and not M-VAVE's: m-bootloader's installer is one
        for (identity in listOf("FM-1_10004800", "FM-1_099")) {
            assertEquals(InstallProblem.WRONG_PACKAGE, problemOf(TestPackage(identity, loader = TestPackage.updateLoader("another")).file))
        }
        // M-VAVE's V15 and V16 are known to the byte
        for (identity in listOf("FM-1_015", "FM-1_016")) {
            assertEquals(InstallProblem.DAMAGED_PACKAGE, problemOf(TestPackage(identity, loader = TestPackage.updateLoader("M-VAVE")).file))
        }
        val later = FirmwarePackage.of(TestPackage("FM-1_017", loader = TestPackage.updateLoader("M-VAVE")).file)
        assertTrue(later.isMvaves)
        assertNull(later.edition)
        assertFalse(later.hasOurLoader)
    }

    @Test
    fun resourcesAreCheckedToo() {
        val file = TestPackage.resourcesOf(5)
        assertArrayEquals(file.copyOfRange(32, file.size), FirmwareResources.of(file).payload)
        // (the package has them in whole sectors)
        assertArrayEquals(file, FirmwareResources.of(file + ByteArray(40) { -1 }).file)
        for (at in listOf(0, 5, 9, 29, 32, file.size - 1)) {
            val damaged = file.copyOf().also { it[at] = (it[at].toInt() xor 1).toByte() }
            assertTrue("at $at", runCatching { FirmwareResources.of(damaged) }.exceptionOrNull() is InstallException)
        }
        assertTrue(runCatching { FirmwareResources.of(file.copyOf(31)) }.isFailure)
        assertTrue(runCatching { FirmwareResources.of(file.copyOf(file.size - 1)) }.isFailure)
    }

    @Test
    fun theSums() {
        assertEquals(0x31C3, crc16("123456789".encodeToByteArray()))
        // base/web/fm1ota.js: sectorTable over d[i] = (i * 31) ^ (i >> 8)
        val d = ByteArray(2 * SECTOR) { ((it * 31) xor (it shr 8)).toByte() }
        assertEquals("6204a25f925f5cc59b283583", sectorTable(d, 0, 2).joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') })
    }

    @Test
    fun theVersionInAnIdentity() {
        assertEquals("FM-1_10004800", LoomIdentity.of(MirrorEdition.STANDARD, "0.48"))
        assertEquals("FM-1_16004201", LoomIdentity.of(MirrorEdition.SD_CARD, "0.42.1"))
        assertEquals("FM-1_10004300", LoomIdentity.of(MirrorEdition.STANDARD, "0.43-rc1"))
        assertNull(LoomIdentity.of(MirrorEdition.STANDARD, "latest"))
        assertEquals("0.42.1", LoomIdentity.of("FM-1_16004201")?.version)
        assertEquals("1.5", LoomIdentity.of("FM-1_10010500")?.version)
        assertNull(LoomIdentity.of("FM-1_1000")?.version)
        assertNull(LoomIdentity.of("FM-1_6010000"))
        assertNull(LoomIdentity.of("ota-FM-1_900"))
        assertTrue(LoomIdentity.compare("0.48", "0.5")!! > 0)
        assertTrue(LoomIdentity.compare("0.48", "0.48.1")!! < 0)
        assertEquals(0, LoomIdentity.compare("0.48-2", "0.48"))
        assertNull(LoomIdentity.compare("0.48", "?"))
    }
}
