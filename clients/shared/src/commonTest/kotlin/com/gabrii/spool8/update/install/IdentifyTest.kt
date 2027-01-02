package com.gabrii.spool8.update.install

import com.gabrii.spool8.FakeLoop
import com.gabrii.spool8.assertEquals
import com.gabrii.spool8.assertNull
import com.gabrii.spool8.engine.ActiveFm1Transport
import com.gabrii.spool8.link.LoopDispatcher
import com.gabrii.spool8.mirror.MirrorEdition
import com.gabrii.spool8.update.FirmwareMaker
import com.gabrii.spool8.update.Fm1Firmware
import kotlin.test.Test
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

class IdentifyTest {
    private val loop = FakeLoop()

    private fun identified(
        fm1: FakeFm1,
        speaksLcp: Boolean? = null,
        usbName: String? = null,
        over: ActiveFm1Transport = ActiveFm1Transport.USB,
    ): Fm1Firmware? {
        var found: Result<Fm1Firmware?>? = null
        val line = fm1.line(over)
        CoroutineScope(LoopDispatcher(loop)).launch { found = runCatching { identify(line, speaksLcp, usbName) } }
        loop.run(30_000)
        return found!!.getOrThrow()
    }

    private fun fm1(runs: String, reader: String? = null, tellsAll: Boolean = true) =
        FakeFm1(loop, runs).also { if (!tellsAll) it.tellsAllAfter = null }.also { it.readerName = reader }

    @Test
    fun spool8AndLoom8AreToldApartFromOutside() {
        val card = fm1("FM-1_16004800", "LOOM-8 0.48")
        val spool = Fm1Firmware(FirmwareMaker.SPOOL8, "SPOOL-8", "0.48", edition = MirrorEdition.SD_CARD, identity = "FM-1_16004800")
        val loom = spool.copy(maker = FirmwareMaker.FM1_BASE, name = "LOOM-8")
        assertEquals(spool, identified(card, speaksLcp = true))
        assertEquals(loom, identified(card, speaksLcp = false))
        assertEquals(spool, identified(card, usbName = "SPOOL-8 SD FM-1"))
        assertEquals(loom, identified(card, usbName = "LOOM-8 SD FM-1"))
        assertEquals("the answers say more than a name that a Mac kept", loom, identified(card, speaksLcp = false, usbName = "SPOOL-8 SD FM-1"))
        assertEquals(loom, identified(card))
        assertEquals(0, card.toFm1.count { it.size == 7 })
    }

    private fun identifiedByItself(fm1: FakeFm1, told: Fm1Firmware? = null, over: ActiveFm1Transport = ActiveFm1Transport.USB): Fm1Firmware? {
        var found: Result<Fm1Firmware?>? = null
        val line = fm1.line(over)
        CoroutineScope(LoopDispatcher(loop)).launch { found = runCatching { identify(line, told) } }
        loop.run(30_000)
        return found!!.getOrThrow()
    }

    private fun askedForItsVersion(fm1: FakeFm1) = fm1.toFm1.count { it.size == 8 && it[1] == 0x7D.toByte() }

    private val card = Fm1Firmware(
        FirmwareMaker.SPOOL8, "SPOOL-8", "0.48-1", build = 200, interfaceNumber = 1, edition = MirrorEdition.SD_CARD, identity = "FM-1_16004800",
    )

    @Test
    fun whatSpool8ToldTheSessionIsNotAskedAgain() {
        val fm1 = fm1("FM-1_16004800", "LOOM-8 SD 0.48-1")
        assertEquals(card, identifiedByItself(fm1, told = card.copy(identity = null)))
        assertEquals(0, askedForItsVersion(fm1))
        // (its first word, before it told the rest: the version in its identity is the better one)
        assertEquals(
            Fm1Firmware(FirmwareMaker.SPOOL8, "SPOOL-8", "0.48", edition = MirrorEdition.SD_CARD, identity = "FM-1_16004800"),
            identifiedByItself(fm1, told = Fm1Firmware(FirmwareMaker.SPOOL8, "SPOOL-8")),
        )
        // over Bluetooth it's all there is
        assertEquals(card.copy(identity = null), identifiedByItself(fm1, told = card.copy(identity = null), over = ActiveFm1Transport.BLUETOOTH))
    }

    @Test
    fun withoutThatItIsAskedOnTheCable() {
        val fm1 = fm1("FM-1_16004800", "LOOM-8 SD 0.48-1")
        fm1.ownWords = { FakeFm1.versionMessage("0.48-1", 200, isCard = true) }
        assertEquals(card, identifiedByItself(fm1))
        assertEquals(1, askedForItsVersion(fm1))
        // (the first answer can be lost)
        fm1.cable = { _, m -> m.takeIf { askedForItsVersion(fm1) > 2 || m.getOrNull(5) != 0x59.toByte() } }
        assertEquals(card, identifiedByItself(fm1))
    }

    @Test
    fun aSpool8FromBeforeItRefusesAndLoom8IsSilent() {
        val fm1 = fm1("FM-1_10004700", "LOOM-8 0.47")
        val spool = Fm1Firmware(FirmwareMaker.SPOOL8, "SPOOL-8", "0.47", edition = MirrorEdition.STANDARD, identity = "FM-1_10004700")
        fm1.ownWords = { FakeFm1.VERSION_REFUSED }
        assertEquals(spool, identifiedByItself(fm1))
        fm1.ownWords = null
        assertEquals(spool.copy(maker = FirmwareMaker.FM1_BASE, name = "LOOM-8"), identifiedByItself(fm1))
        assertEquals(1 + 2, askedForItsVersion(fm1))
        // and so is an update loader, whoever's
        fm1.loader = "ota-FM-1_900"
        fm1.ownWords = { FakeFm1.versionMessage("0.47", 47) }
        assertEquals(true, identifiedByItself(fm1)?.isUpdating)
    }

    @Test
    fun aDevelopmentBuildSaysItsVersionToAScreenReader() {
        val found = identified(fm1("FM-1_1000", "LOOM-8 0.48-dev"), speaksLcp = true)
        assertEquals(Fm1Firmware(FirmwareMaker.SPOOL8, "SPOOL-8", "0.48-dev", edition = MirrorEdition.STANDARD, identity = "FM-1_1000"), found)
    }

    @Test
    fun anotherOnFm1Base() {
        assertEquals(
            Fm1Firmware(FirmwareMaker.FM1_BASE, "X0X", "1.1", identity = "FM-1_7010100"),
            identified(fm1("FM-1_7010100", "X0X 1.1")),
        )
        assertEquals(Fm1Firmware(FirmwareMaker.FM1_BASE, "Polly", identity = "FM-1_300"), identified(fm1("FM-1_300", "Polly")))
    }

    @Test
    fun oneThatIsNot() {
        assertEquals(Fm1Firmware(FirmwareMaker.OTHER, "FM-1_601", identity = "FM-1_601"), identified(fm1("FM-1_6010000", tellsAll = false).also { it.cable = shortOnly }))
    }

    /** (an older build that answers the plain question alone, with three digits) */
    private val shortOnly = { _: Int, m: ByteArray ->
        if (FirmwareIdentity.of(m) != null) FakeFm1.identityMessage("FM-1_601") else m
    }

    @Test
    fun mvaves() {
        assertEquals(Fm1Firmware(FirmwareMaker.MVAVE, "M-VAVE's firmware", "V15", identity = "FM-1_015"), identified(fm1("FM-1_015", tellsAll = false)))
        for ((runs, version) in listOf("FM1_OFFICIAL_OPEN" to null, "FM1_COMMUNITY_12" to null, "FM-1_8000014" to "V14")) {
            assertEquals(
                Fm1Firmware(FirmwareMaker.MVAVE, "M-VAVE's Open firmware", version, identity = runs, isOpen = true),
                identified(fm1(runs, tellsAll = false)),
            )
        }
    }

    @Test
    fun aLoaderThatWaits() {
        for ((name, maker) in listOf("ota-FM-1_900" to FirmwareMaker.FM1_BASE, "ota-FM-1_015" to FirmwareMaker.MVAVE, "ota-FM1C_1a2b" to FirmwareMaker.MVAVE)) {
            val found = identified(fm1("FM-1_10004700").also { it.loader = name })!!
            assertEquals(name, found.identity)
            assertEquals(maker, found.maker)
            assertEquals(true, found.isUpdating)
        }
    }

    @Test
    fun nobody() {
        val silent = fm1("FM-1_10004800").also { it.cable = { _, _ -> null } }
        assertNull(identified(silent))
        assertNull(identified(silent, usbName = "SPOOL-8 FM-1"))
    }

    @Test
    fun overBluetoothOnlyItsNameIsKnown() {
        // (an FM-1 that the computer has on Bluetooth answers a screen reader there, and no installer)
        val fm1 = fm1("FM-1_10004800", "LOOM-8 0.48")
        assertNull(identified(fm1, over = ActiveFm1Transport.BLUETOOTH))
        assertEquals(0, fm1.toFm1.count { it.contentEquals(FakeFm1.HS) })
        assertEquals(Fm1Firmware(FirmwareMaker.SPOOL8, "SPOOL-8"), identified(fm1, speaksLcp = true, over = ActiveFm1Transport.BLUETOOTH))
        assertEquals(Fm1Firmware(FirmwareMaker.FM1_BASE, "LOOM-8", "0.48"), firmwareOf(null, "LOOM-8 0.48", isSpool8 = false))
        assertEquals(Fm1Firmware(FirmwareMaker.SPOOL8, "SPOOL-8", "0.48"), firmwareOf(null, "LOOM-8 0.48", isSpool8 = true))
    }

    /** To the question of the page for samples, which has been answered there since the projects have messages of their own. */
    @Test
    fun overBluetoothItTellsItsEditionToo() {
        val fm1 = fm1("FM-1_10004800", "LOOM-8 0.48").apply { loomName = "LOOM-8 SD 0.48-2" }
        val spool = Fm1Firmware(FirmwareMaker.SPOOL8, "SPOOL-8", "0.48-2", edition = MirrorEdition.SD_CARD)
        assertEquals(spool, identified(fm1, speaksLcp = true, over = ActiveFm1Transport.BLUETOOTH))
        fm1.loomName = "LOOM-8 0.48"
        val loom = Fm1Firmware(FirmwareMaker.FM1_BASE, "LOOM-8", "0.48", edition = MirrorEdition.STANDARD)
        assertEquals(loom, identified(fm1, over = ActiveFm1Transport.BLUETOOTH))
        fm1.loomName = "LOOM-8 DEV"
        assertEquals(loom.copy(version = null), identified(fm1, over = ActiveFm1Transport.BLUETOOTH))
        fm1.loomName = "LOOM-8 of somebody"
        assertEquals(Fm1Firmware(FirmwareMaker.SPOOL8, "SPOOL-8"), identified(fm1, speaksLcp = true, over = ActiveFm1Transport.BLUETOOTH))
    }

    @Test
    fun theAnswersOfEveryMaker() {
        assertEquals("FM-1_10004800", FirmwareIdentity.of(FakeFm1.identityMessage("FM-1_10004800"))?.text)
        // (M-VAVE's may have no length and no sum: base/tests' own fakes send none)
        val bare = byteArrayOf(0xF0.toByte()) + com.gabrii.spool8.link.pack7(byteArrayOf(0, 0x59, 0x11, 0, 0, 0) + "FM-1_015".encodeToByteArray().copyOf(28)) + 0xF7.toByte()
        assertEquals("FM-1_015", FirmwareIdentity.of(bare)?.text)
        assertNull(FirmwareIdentity.of(FakeFm1.HS))
        assertNull(FirmwareIdentity.of(byteArrayOf(0xF0.toByte(), 0x7D, 0x53, 0x52, 1, 1, 0xF7.toByte())))
        assertNull(FirmwareIdentity.named("FM-1"))
        assertNull(FirmwareIdentity.named("FM-1_80x"))
    }

    @Test
    fun whatAnInstallDoesWithWhatIsSaved() {
        val standard = Fm1Firmware(FirmwareMaker.SPOOL8, "SPOOL-8", "0.48", edition = MirrorEdition.STANDARD)
        val card = standard.copy(maker = FirmwareMaker.FM1_BASE, name = "LOOM-8", edition = MirrorEdition.SD_CARD)
        fun notice(now: Fm1Firmware, edition: MirrorEdition, version: String = "0.48") = InstallNotice.of(now, edition, version)
        assertEquals(InstallNotice.KEEPS_ALL, notice(standard, MirrorEdition.STANDARD))
        assertEquals(InstallNotice.KEEPS_ALL, notice(card, MirrorEdition.SD_CARD, "0.48-2"))
        assertEquals(InstallNotice.KEEPS_ALL, notice(standard.copy(version = null), MirrorEdition.STANDARD))
        assertEquals(InstallNotice.OLDER, notice(standard, MirrorEdition.STANDARD, "0.47"))
        assertEquals(InstallNotice.ERASES_STANDARD, notice(standard, MirrorEdition.SD_CARD))
        assertEquals(InstallNotice.ERASES_CARD, notice(card, MirrorEdition.STANDARD, "0.49"))
        assertEquals(InstallNotice.OTHER_FIRMWARE, notice(Fm1Firmware(FirmwareMaker.FM1_BASE, "X0X", "1.1"), MirrorEdition.STANDARD))
        assertEquals(InstallNotice.OTHER_FIRMWARE, notice(Fm1Firmware(FirmwareMaker.MVAVE, "M-VAVE's firmware", "V15"), MirrorEdition.STANDARD))
        // (by the builds, when both are known: the versions may differ only after their dash)
        fun notice(has: Int?, build: Int?) =
            InstallNotice.of(standard.copy(version = "0.48-2", build = has), MirrorEdition.STANDARD, "0.48-1", build = build)
        assertEquals(InstallNotice.OLDER, notice(50, 49))
        for ((has, build) in listOf(49 to 49, 49 to 50, null to 49, 50 to null)) assertEquals(InstallNotice.KEEPS_ALL, notice(has, build))
        // (over Bluetooth nothing says which edition it is, and so what is lost)
        for (edition in MirrorEdition.entries) assertNull(notice(standard.copy(edition = null), edition))

        val loader = Fm1Firmware(FirmwareMaker.FM1_BASE, "ota-FM-1_900", isUpdating = true)
        fun finishes(edition: MirrorEdition, end: Int?) = InstallNotice.of(loader, edition, "0.48", WaitingInstall(end, null))
        assertEquals(InstallNotice.MAY_NOT_FINISH, notice(loader, MirrorEdition.STANDARD))
        assertEquals(InstallNotice.MAY_NOT_FINISH, finishes(MirrorEdition.STANDARD, null))
        assertEquals(InstallNotice.FINISHES, finishes(MirrorEdition.STANDARD, 0x97000))
        assertEquals(InstallNotice.FINISHES, finishes(MirrorEdition.SD_CARD, 0xAD000))
        assertEquals(InstallNotice.CANT_FINISH, finishes(MirrorEdition.SD_CARD, 0x97000))
        assertEquals(InstallNotice.CANT_FINISH, finishes(MirrorEdition.STANDARD, 0xAD000))
        assertEquals("an older LOOM-8's, or M-VAVE's", InstallNotice.CANT_FINISH, finishes(MirrorEdition.STANDARD, 0x93000))
    }

    @Test
    fun anotherDevicesLoaderIsNoInstallOfOurs() {
        val found = identified(fm1("FM-1_10004700").also { it.loader = "ota-SMC-PAD_012" })!!
        assertEquals(Fm1Firmware(FirmwareMaker.OTHER, "ota-SMC-PAD_012", identity = "ota-SMC-PAD_012"), found)
    }
}
