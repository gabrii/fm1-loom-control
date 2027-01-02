package com.gabrii.spool8.update

import com.gabrii.spool8.assertEquals
import com.gabrii.spool8.assertFalse
import com.gabrii.spool8.assertNull
import com.gabrii.spool8.assertTrue
import com.gabrii.spool8.backup.BackupException
import com.gabrii.spool8.engine.ActiveFm1Transport
import com.gabrii.spool8.library.EntryKind
import com.gabrii.spool8.library.MemoryStore
import com.gabrii.spool8.library.NewEntry
import com.gabrii.spool8.link.Fm1Line
import com.gabrii.spool8.link.LineUse
import com.gabrii.spool8.mirror.MirrorEdition.SD_CARD
import com.gabrii.spool8.mirror.MirrorEdition.STANDARD
import com.gabrii.spool8.ui.update.stoppedAt
import com.gabrii.spool8.update.install.InstallException
import com.gabrii.spool8.update.install.InstallNotice
import com.gabrii.spool8.update.install.InstallProblem
import com.gabrii.spool8.update.install.InstallStep
import kotlin.test.Test
import kotlinx.serialization.json.Json

/** The whole way from an FM-1 that is plugged in to one with the newest SPOOL-8, and every way it can end before. */
class UpdaterTest {
    private fun spool8(runs: String = "FM-1_10004800") = UpdaterRig(runs).start(spool8 = true)
    private fun mvaves() = UpdaterRig("FM-1_015").start()

    private fun UpdaterRig.assertNothingWasSent(why: String = "") {
        assertEquals(why, emptyList<String>(), tools.installs)
        assertFalse(why, LineUse.ALONE in fm1.uses)
        assertFalse(why, fm1.isTaken.value)
    }

    // ---- what is there and what it can be given

    @Test
    fun eachFirmwareIsToldByNameAndWhatItCanBeGiven() {
        val spool8 = spool8().state
        assertEquals("SPOOL-8" to "0.48", spool8.fm1?.let { it.name to it.version })
        assertEquals("0.49", spool8.offer?.version)
        assertEquals("the one it has", listOf(STANDARD), spool8.editions)
        assertEquals(InstallNotice.KEEPS_ALL.text, spool8.notices[STANDARD])
        assertEquals(UpdateSign.NEWER, spool8.sign)
        assertNull(spool8.whyNot)

        val loom = UpdaterRig("FM-1_16004800").start().state
        assertEquals("LOOM-8", loom.fm1?.name)
        assertEquals(listOf(SD_CARD), loom.editions)
        assertEquals(UpdateSign.NO_SPOOL8, loom.sign)

        val stock = mvaves().state
        assertEquals("M-VAVE's firmware" to "V15", stock.fm1?.let { it.name to it.version })
        assertEquals("a first install", listOf(STANDARD, SD_CARD), stock.editions)
        assertEquals(InstallNotice.OTHER_FIRMWARE.text, stock.notices[SD_CARD])
        assertEquals(UpdateSign.NO_SPOOL8, stock.sign)
        assertFalse(stock.mustSayEdition)

        val other = UpdaterRig("FM-1_91061").start().state
        assertEquals("one that nobody knows", FirmwareMaker.OTHER, other.fm1?.maker)
        assertEquals("0.49", other.offer?.version)
        assertNull(other.whyNot)
    }

    @Test
    fun whatCantBeGivenSpool8SaysWhyAndTheInstallerIsNeverAsked() {
        for ((runs, why) in listOf(
            "FM-1_8000012" to InstallProblem.OPEN_FIRMWARE, "ota-FM1C_9a" to InstallProblem.OPEN_FIRMWARE,
            "ota-FM-1_015" to InstallProblem.FOREIGN_LOADER, "SMC-PAD_012" to InstallProblem.NOT_AN_FM1,
            "ota-SMC-PAD_012" to InstallProblem.NOT_AN_FM1,
        )) {
            val rig = UpdaterRig(runs).start()
            assertEquals(runs, why.text, rig.state.whyNot)
            assertTrue(runs, rig.state.notices.isEmpty() && !rig.state.mustSayEdition)
            rig.install()
            assertEquals(runs, why.text, rig.work?.error)
            rig.assertNothingWasSent(runs)
        }
    }

    @Test
    fun overBluetoothItIsOfferedAndATapAsksForTheCable() {
        for (tellsBuild in listOf(true, false)) {
            val rig = UpdaterRig()
            rig.tools.tellsBuild = tellsBuild
            rig.start(ActiveFm1Transport.BLUETOOTH, spool8 = true)
            assertEquals("0.48", rig.state.fm1?.version)
            assertTrue(rig.state.isConnected && !rig.state.isOnCable)
            assertEquals("0.49", rig.state.offer?.version)
            assertEquals(UpdateSign.NEWER, rig.state.sign)
            assertNull(rig.state.whyNot)
            assertTrue("the cable may be in another one", rig.state.notices.isEmpty())
            rig.install()
            assertEquals(InstallProblem.NEEDS_CABLE.text, rig.state.whyNot)
            assertNull(rig.work)
            rig.assertNothingWasSent()

            rig.plug()
            assertNull(rig.state.whyNot)
            assertEquals("with the cable it's asked again", listOf(STANDARD), rig.state.editions)
            assertEquals(InstallNotice.KEEPS_ALL.text, rig.state.notices[STANDARD])
            assertEquals(UpdateStep.DONE, rig.install().work?.step)
        }
    }

    @Test
    fun withTwoFm1sNothingBegins() {
        val rig = spool8()
        rig.says.value = rig.says.value.copy(onCable = 2)
        rig.loop.run(5_000)
        assertEquals(InstallProblem.MORE_THAN_ONE.text, rig.state.whyNot)
        rig.install()
        assertEquals(InstallProblem.MORE_THAN_ONE.text, rig.work?.error)
        rig.assertNothingWasSent()
        rig.says.value = rig.says.value.copy(onCable = 1)
        rig.loop.run(5_000)
        assertNull(rig.state.whyNot)

        // (a browser shows them as one, and only the line counts them)
        val waiting = UpdaterRig("ota-FM-1_900")
        waiting.fm1.fm1s = 2
        waiting.start()
        assertEquals(InstallProblem.MORE_THAN_ONE.text, waiting.state.whyNot)
        waiting.install()
        waiting.assertNothingWasSent()
        waiting.fm1.fm1s = 1
        waiting.tap { check() }
        assertNull(waiting.state.whyNot)
    }

    @Test
    fun anFm1ThatSaysNothingIsAskedAgainAndThenLeft() {
        val rig = UpdaterRig(runs = null).start()
        assertTrue(rig.state.isConnected && rig.state.fm1 == null && !rig.state.isLooking)
        assertEquals(3, rig.tools.identified)
        rig.tools.runs = "FM-1_015"
        rig.tap { check() }
        assertEquals("M-VAVE's firmware", rig.state.fm1?.name)
        rig.unplug()
        assertTrue(!rig.state.isConnected && rig.state.fm1 == null && rig.state.sign == null)
        rig.install()
        rig.assertNothingWasSent()
    }

    @Test
    fun anFm1ThatIsBusyIsAskedWhenItsDone() {
        val rig = UpdaterRig()
        rig.fm1.isBusy = true
        rig.start(spool8 = true)
        assertTrue(rig.state.fm1 == null && rig.state.isLooking)
        rig.fm1.isBusy = false
        rig.loop.run(5_000)
        assertEquals("SPOOL-8", rig.state.fm1?.name)
        rig.fm1.isBusy = true
        rig.install()
        assertEquals(InstallProblem.BUSY.text, rig.work?.error)
        assertEquals(Updater.AS_IT_WAS, rig.work?.leaves)
        rig.assertNothingWasSent()
    }

    @Test
    fun withoutANetworkItSaysSoAndKnowsWhatItKnewBefore() {
        val rig = UpdaterRig()
        rig.site.isOffline = true
        rig.start(spool8 = true)
        assertEquals("The site can't be reached. Check that this device is online.", rig.state.error)
        assertEquals("SPOOL-8", rig.state.fm1?.name)
        assertTrue(rig.state.offer == null && !rig.state.isLooking && rig.state.sign == null)
        rig.site.isOffline = false
        rig.tap { check() }
        assertNull(rig.state.error)
        assertEquals("0.49", rig.state.offer?.version)

        val later = UpdaterRig(store = rig.store)
        later.site.isOffline = true
        later.start(spool8 = true)
        assertEquals("0.49", later.state.offer?.version)
        later.install()
        assertEquals("The site can't be reached. Check that this device is online.", later.work?.error)
        assertEquals(Updater.AS_IT_WAS, later.work?.leaves)
        later.assertNothingWasSent()
    }

    @Test
    fun aReleaseForANewerAppIsToldAndNotOffered() {
        val rig = UpdaterRig()
        rig.site.offer("0.60" to 60, interfaceNumber = AppInterface.NEWEST + 1)
        rig.start(spool8 = true)
        assertTrue(rig.state.needsNewerApp && rig.state.offer == null)
        rig.install()
        assertNull(rig.work)
        rig.assertNothingWasSent()
    }

    @Test
    fun itsOwnVersionIsntOfferedAgainBeforeItToldItsBuild() {
        val rig = UpdaterRig("FM-1_10004900")
        rig.says.value = SessionSays(usbName = "SPOOL-8 FM-1")
        rig.start()
        assertEquals("SPOOL-8", rig.state.fm1?.name)
        assertTrue(rig.state.offer == null && rig.state.sign == null)
        rig.site.offer("0.49-2" to 50, "0.49" to 49)
        rig.tap { check() }
        assertNull("it may be this one", rig.state.offer)
        rig.tools.isSpool8 = true
        rig.link()
        rig.loop.run(5_000)
        assertEquals(49, rig.state.fm1?.build)
        assertEquals("now it isn't", "0.49-2", rig.state.offer?.version)
    }

    @Test
    fun anEarlierSpool8WithoutABuildIsOfferedTheNewest() {
        val rig = UpdaterRig("FM-1_10004700")
        rig.tools.tellsBuild = false
        rig.start(spool8 = true)
        assertNull(rig.state.fm1?.build)
        assertEquals("0.49", rig.state.offer?.version)
        assertEquals(UpdateStep.DONE, rig.install().work?.step)
    }

    @Test
    fun loom8IsntToldBeforeItsSureThatItIsntSpool8() {
        val rig = UpdaterRig().start()
        rig.unplug()
        rig.tools.isSpool8 = true
        rig.fm1.transport.value = ActiveFm1Transport.USB
        rig.loop.run(3_000)
        assertTrue(rig.state.fm1 == null && rig.state.isLooking)
        rig.link()
        rig.loop.run(1_000)
        assertEquals("SPOOL-8", rig.state.fm1?.name)
    }

    @Test
    fun laterIsQuietUntilANewerOneOrTheNextStart() {
        val rig = spool8()
        rig.tap { later() }
        assertTrue(rig.state.isPutOff && rig.state.sign == null)
        assertEquals("the screen still has it", "0.49", rig.state.offer?.version)
        rig.tap { check() }
        assertNull(rig.state.sign)
        rig.site.offer("0.50" to 50)
        rig.tap { check() }
        assertEquals(UpdateSign.NEWER, rig.state.sign)
        assertEquals(UpdateSign.NEWER, UpdaterRig(store = rig.store).start(spool8 = true).state.sign)
    }

    // ---- an install that goes well

    @Test
    fun anUpdateIsDownloadedThenSavedThenInstalled() {
        val rig = spool8()
        val steps = mutableListOf<UpdateStep>()
        rig.backup.onSave = {
            assertTrue("the download is there before", "0.49/standard.res" in rig.site.asked)
            assertEquals(emptyList<String>(), rig.tools.installs)
            steps += rig.work!!.step
        }
        rig.tools.at = {
            assertEquals("and the backup too", 1, rig.kept.size)
            assertEquals(UpdateSign.WORKING, rig.state.sign)
            assertEquals(it.text, rig.work?.detail)
            steps += rig.work!!.step
        }
        rig.install()
        assertEquals(UpdateStep.DONE, rig.work?.step)
        assertEquals(
            listOf(UpdateStep.SAVING, UpdateStep.INSTALLING, UpdateStep.INSTALLING, UpdateStep.INSTALLING, UpdateStep.RESTARTING, UpdateStep.PUTTING_BACK),
            steps,
        )
        assertEquals(listOf("FM-1_10004900"), rig.tools.installs)
        val entry = rig.kept.single()
        assertEquals(listOf(entry), rig.work?.backups)
        assertEquals(EntryKind.BACKUP, entry.what.kind)
        assertEquals("SPOOL-8 0.48", entry.what.name)
        assertEquals("SPOOL-8 0.49", entry.what.savedBefore)
        assertEquals(listOf("2 projects", "1 preset"), entry.what.contents)
        assertEquals("it has its sounds", emptyList<Set<String>>(), rig.sounds.put)
        assertTrue(rig.work!!.notes.isEmpty() && rig.work!!.error == null)
        assertFalse(rig.fm1.isTaken.value)
        assertEquals("0.49", rig.state.fm1?.version)
        assertNull("nothing left of it on the disk", rig.store.files[CutOffInstalls.FILE])
        rig.tap { dismiss() }
        assertTrue(rig.work == null && rig.state.sign == null)
    }

    @Test
    fun aFirstInstallAsksWhenNothingCanBeSavedAndBringsTheSounds() {
        val rig = mvaves().install(SD_CARD)
        assertEquals(UpdateStep.SAVING, rig.work?.step)
        assertEquals("The app can't save what M-VAVE's firmware keeps on the FM-1.", rig.work?.question?.why)
        assertEquals(InstallNotice.OTHER_FIRMWARE.text, rig.work?.question?.loses)
        rig.assertNothingWasSent("it waits for the answer")

        rig.tap { answer(false) }
        assertNull(rig.work)
        rig.assertNothingWasSent("no is no")

        rig.install(SD_CARD).tap { answer(true) }
        assertEquals(UpdateStep.DONE, rig.work?.step)
        assertEquals(listOf("FM-1_16004900"), rig.tools.installs)
        assertEquals(listOf(setOf("kick.wav", "orch hit.wav")), rig.sounds.put)
        assertTrue(rig.kept.isEmpty())
    }

    @Test
    fun theWholeFm1IsSavedWhereThatWorks() {
        val rig = UpdaterRig("FM-1_015")
        rig.whole = Whole()
        rig.start()
        assertEquals("said before it begins", listOf("It restarts for this."), rig.state.aboutFullBackup)
        rig.install()
        assertEquals(UpdateStep.DONE, rig.work?.step)
        val entry = rig.kept.single().what
        assertEquals(EntryKind.FULL_BACKUP, entry.kind)
        assertEquals("M-VAVE's firmware V15", entry.name)
        assertEquals("SPOOL-8 0.49", entry.savedBefore)

        val stock = UpdaterRig("FM-1_015")
        stock.whole = Whole(NoCopyException("It didn't restart."))
        stock.start().install()
        assertEquals("It didn't restart.", stock.work?.question?.why)

        val away = UpdaterRig("FM-1_015")
        away.whole = Whole(NoCopyException("It stopped. It isn't back."), leavesItAway = true)
        away.start().install()
        assertEquals("It stopped. It isn't back.", away.work?.error)
        assertEquals(emptyList<String>(), away.tools.installs)

        val own = UpdaterRig()
        own.whole = Whole()
        own.start(spool8 = true)
        assertEquals(emptyList<String>(), own.state.aboutFullBackup)
        own.install()
        assertEquals("an update is saved quickly", EntryKind.BACKUP, own.kept.single().what.kind)
    }

    private fun loom8(whole: Whole) = UpdaterRig("FM-1_10004800").apply {
        this.whole = whole
        start()
    }

    @Test
    fun whatLoom8KeepsIsSavedAndThenAllOfTheFm1() {
        val rig = loom8(Whole())
        rig.fm1.uses.clear()
        rig.install()
        assertEquals(UpdateStep.DONE, rig.work?.step)
        assertEquals(listOf(EntryKind.BACKUP, EntryKind.FULL_BACKUP), rig.work?.backups?.map { it.what.kind })
        assertEquals(rig.kept.toSet(), rig.work?.backups?.toSet())
        assertEquals(setOf("SPOOL-8 0.49"), rig.kept.map { it.what.savedBefore }.toSet())
        assertNull(rig.work?.notSaved)
        assertEquals("nobody gets in between the two", 2, rig.fm1.uses.count { it == LineUse.ALONE })
    }

    @Test
    fun oneOfTheTwoIsEnoughAndItSaysWhichOneThereIs() {
        val own = loom8(Whole(NoCopyException("This FM-1's firmware doesn't let an app copy its memory.")))
        own.install()
        assertEquals(UpdateStep.DONE, own.work?.step)
        assertEquals(EntryKind.BACKUP, own.work?.backups?.single()?.what?.kind)
        assertEquals("There is no full backup: LOOM-8 can only come back from its own installer.", own.work?.notSaved)

        val whole = loom8(Whole())
        whole.backup.onSave = { throw BackupException("The FM-1 stopped answering.") }
        whole.install()
        assertEquals(UpdateStep.DONE, whole.work?.step)
        assertEquals(EntryKind.FULL_BACKUP, whole.work?.backups?.single()?.what?.kind)
        assertEquals(Updater.ONLY_WHOLE, whole.work?.notSaved)

        val none = loom8(Whole(NoCopyException("It didn't restart.")))
        none.backup.onSave = { throw BackupException("The FM-1 stopped answering.") }
        none.install()
        assertEquals("It didn't restart.", none.work?.question?.why)
        assertNull(none.work?.notSaved)
        assertEquals(emptyList<String>(), none.tools.installs)
    }

    @Test
    fun anFm1ThatTheFullBackupLeavesInTheMiddleIsToldAlsoAfterACancel() {
        val done = loom8(Whole(leavesItAway = true))
        done.install()
        assertEquals("the copy is there, and the FM-1 isn't", Whole.AWAY, done.work?.error)
        assertEquals(2, done.work?.backups?.size)
        assertEquals(emptyList<String>(), done.tools.installs)

        val cancelled = loom8(Whole(leavesItAway = true))
        cancelled.loop.post { cancelled.updater.install(STANDARD) }
        while (cancelled.work?.detail != Whole.COPYING) cancelled.loop.run(50)
        cancelled.tap { cancel() }
        assertEquals(Whole.AWAY, cancelled.work?.error)
        assertNull(cancelled.work?.leaves)
        assertEquals("what was saved by then stays", EntryKind.BACKUP, cancelled.work?.backups?.single()?.what?.kind)

        val back = loom8(Whole())
        back.loop.post { back.updater.install(STANDARD) }
        while (back.work?.detail != Whole.COPYING) back.loop.run(50)
        back.tap { cancel() }
        assertNull("as it was: nothing to tell", back.work)
    }

    @Test
    fun aCopyOfWhatMayBeTheOnlyOneIsGivenOutWhileTheInstallGoesOn() {
        val rig = UpdaterRig("FM-1_015")
        rig.whole = Whole()
        rig.start()
        fun save() = rig.updater.saveCopy(rig.kept.single().id)
        rig.tap { saveCopy("none") }
        assertTrue("there is none yet", rig.exchange.given.isEmpty())
        rig.exchange.onGive = { rig.loop.sleep(5_000).let { true } }
        rig.tools.at = {
            if (it == InstallStep.CHECKING) {
                assertTrue(rig.work!!.isOnlyCopy && rig.work!!.copies.isEmpty())
                save()
                save()
            }
        }
        rig.install()
        assertEquals(UpdateStep.DONE, rig.work?.step)
        assertEquals(mapOf(rig.kept.single().id to Updater.COPY_SAVED), rig.work?.copies)
        assertEquals(setOf("M-VAVE's firmware V15.bin"), rig.exchange.given.keys)

        rig.exchange.onGive = { false }
        rig.tap { save() }
        assertTrue("the person closed it", rig.work!!.copies.isEmpty())
        rig.exchange.onGive = { error("no") }
        rig.tap { save() }
        assertEquals(listOf(Updater.NO_COPY), rig.work?.copies?.values?.toList())
        assertEquals("the install is no less done", UpdateStep.DONE, rig.work?.step)

        val own = spool8().install()
        assertFalse("an update loses nothing", own.work!!.isOnlyCopy)
    }

    private class Whole(val why: NoCopyException? = null, val leavesItAway: Boolean = false) : WholeCopy {
        override var away: String? = null
        override fun canCopy(fm1: Fm1Firmware) = true
        override fun noticesFor(fm1: Fm1Firmware) = listOf("It restarts for this.")
        override suspend fun copy(line: Fm1Line, onProgress: (String, Float, Boolean) -> Unit): Copied = try {
            onProgress(COPYING, 0.5f, true)
            line.pause(1_000)
            if (why != null) throw why
            Copied(ByteArray(100)) { NewEntry(EntryKind.FULL_BACKUP, it, "M-VAVE's firmware", "V15") }
        } finally {
            if (leavesItAway) away = AWAY
        }

        companion object {
            const val AWAY = "It isn't back."
            const val COPYING = "Copying the FM-1's memory"
        }
    }

    // ---- and every way it doesn't

    @Test
    fun aBackupThatFailsIsNeverSkippedInSilence() {
        val rig = spool8()
        rig.backup.onSave = { throw BackupException("The FM-1 stopped answering.") }
        rig.install()
        assertEquals(UpdateQuestion("The FM-1 stopped answering.", Updater.KEEPS_BUT), rig.work?.question)
        assertEquals(emptyList<String>(), rig.tools.installs)
        assertFalse("it plays on meanwhile", rig.fm1.isTaken.value)
        rig.tap { answer(true) }
        assertEquals(UpdateStep.DONE, rig.work?.step)
    }

    @Test
    fun aFullDiskEndsItBeforeAnythingIsInstalled() {
        val rig = spool8()
        rig.store.failsAfter = 1 // (the list of releases is kept already)
        rig.install()
        assertEquals(UpdateStep.SAVING, rig.work?.step)
        assertTrue(rig.work!!.error!!.startsWith("There is no room left on this device."))
        assertEquals(Updater.AS_IT_WAS, rig.work?.leaves)
        assertEquals(emptyList<String>(), rig.tools.installs)
        rig.install()
        assertEquals("with room again", UpdateStep.DONE, rig.work?.step)
    }

    @Test
    fun aDownloadThatIsntWhatTheListMeansIsNeverInstalled() {
        val rig = spool8()
        rig.site.files.getValue("0.49/standard.fwsc")[3_000] = 77
        rig.install()
        assertEquals(UpdateStep.DOWNLOADING, rig.work?.step)
        assertEquals("The download isn't the file it should be. Try again in a few minutes.", rig.work?.error)
        rig.assertNothingWasSent()
        assertTrue(rig.kept.isEmpty())
    }

    @Test
    fun aListWithAnotherEditionsOrBuildsPackageIsNeverInstalled() {
        for (mix in listOf<(Release) -> Release>({ it.copy(standard = it.card) }, { it.copy(build = 50) })) {
            val rig = UpdaterRig()
            val release = rig.site.offer("0.49" to 49).single()
            val mixed = ReleaseList(ReleaseList.FORMAT, 99, listOf(mix(release)))
            rig.site.files["releases.json"] = Json.encodeToString(mixed).encodeToByteArray()
            rig.start(spool8 = true).install()
            assertEquals(InstallProblem.WRONG_PACKAGE.text, rig.work?.error)
            rig.assertNothingWasSent()
        }
    }

    @Test
    fun theOtherEditionIsNeverInstalled() {
        val rig = spool8().install(SD_CARD)
        assertEquals(Updater.OTHER_EDITION, rig.work?.error)
        rig.assertNothingWasSent()
    }

    @Test
    fun anotherFm1InItsPlaceIsNoticedBeforeTheInstall() {
        val rig = spool8()
        rig.backup.onSave = { rig.tools.runs = "FM-1_16004800" }
        rig.install()
        assertEquals(Updater.CHANGED, rig.work?.error)
        assertEquals(emptyList<String>(), rig.tools.installs)
        assertEquals("and the screen knows it", listOf(SD_CARD), rig.state.editions)
    }

    @Test
    fun aCableThatIsPulledAtAnyStepLeavesItSafeAndTheNextTapFinishesIt() {
        for (step in InstallStep.entries) {
            val rig = mvaves().install(SD_CARD)
            rig.tools.at = { if (it == step) rig.unplug() }
            rig.tap { answer(true) }
            val work = rig.work!!
            val isBegun = step == InstallStep.RESTARTING_TO_UPDATE || step == InstallStep.WRITING || step == InstallStep.RESTARTING
            assertEquals("$step", if (isBegun) InstallProblem.LOST.text else InstallProblem.LOST.unchanged, work.error)
            assertEquals("$step: or it says it itself", if (isBegun) Updater.WAITS else null, work.leaves)
            assertEquals("$step: the session has its FM-1 back", 0, rig.fm1.open)
            assertFalse("$step", rig.fm1.isTaken.value)

            rig.tools.at = {}
            rig.site.isOffline = true
            rig.plug()
            assertEquals("$step", isBegun, rig.state.fm1?.isUpdating)
            assertEquals("$step", isBegun, rig.state.sign == UpdateSign.CUT_OFF)
            if (!isBegun) continue
            assertEquals("$step: only the one that was begun", listOf(SD_CARD), rig.state.editions)
            assertTrue(rig.state.notices.isEmpty())
            rig.install(STANDARD)
            assertEquals("$step", 1, rig.tools.installs.size)
            rig.install(SD_CARD)
            assertEquals("$step: without a question or the site", UpdateStep.DONE, rig.work?.step)
            assertTrue("this app vouches for it", rig.tools.isChosen)
            assertEquals(listOf("FM-1_16004900", "FM-1_16004900"), rig.tools.installs)
            assertEquals("$step: a first install still", 1, rig.sounds.put.size)
        }
    }

    @Test
    fun aCableThatIsPulledWhileItSavesIsTold() {
        val rig = spool8()
        rig.backup.onSave = {
            rig.unplug()
            it.pause(1)
        }
        rig.install()
        assertEquals(Updater.LOST_SAVING, rig.work?.error)
        assertEquals(Updater.AS_IT_WAS, rig.work?.leaves)
        assertEquals(0, rig.fm1.open)
        rig.install()
        assertEquals("and with nothing there", InstallProblem.NOT_FOUND.text, rig.work?.error)
        rig.backup.onSave = {}
        rig.plug()
        rig.install()
        assertEquals(UpdateStep.DONE, rig.work?.step)
    }

    @Test
    fun whatWasBegunIsFinishedAfterTheAppWasClosed() {
        val rig = UpdaterRig("FM-1_16004800").start()
        rig.tools.at = { if (it == InstallStep.WRITING) rig.unplug() }
        rig.install(SD_CARD)
        assertEquals(Updater.WAITS, rig.work?.leaves)

        val next = UpdaterRig("ota-FM-1_900", rig.store)
        next.site.offer("0.50" to 50, "0.49" to 49)
        next.start()
        assertEquals(listOf(SD_CARD), next.state.editions)
        assertFalse(next.state.mustSayEdition)
        assertEquals("the very one, and not a newer one", "0.49", next.state.offer?.version)
        next.install(SD_CARD)
        assertEquals(listOf("FM-1_16004900"), next.tools.installs)
        assertEquals(UpdateStep.DONE, next.work?.step)
        assertEquals("nothing could be saved, and nothing was asked", 0, next.backup.saves)

        val gone = UpdaterRig("ota-FM-1_900", MemoryStore(rig.store.files))
        gone.site.offer("0.50" to 50)
        assertEquals("one that the site has no more isn't waited for", "0.50", gone.start().state.offer?.version)
    }

    @Test
    fun whatAnInstallSavedIsNeededUntilItIsDone() {
        val rig = loom8(Whole())
        val seen = mutableSetOf<UpdateStep>()
        rig.tools.at = {
            seen += rig.work!!.step
            assertEquals("$it", rig.kept.associate { e -> e.id to InstallNeed.RUNS }, rig.state.needs)
        }
        rig.install()
        assertEquals(UpdateStep.DONE, rig.work?.step)
        assertEquals(setOf(UpdateStep.INSTALLING, UpdateStep.RESTARTING, UpdateStep.PUTTING_BACK), seen)
        assertEquals("both of them", 2, rig.kept.size)
        assertEquals(0, rig.state.needs.size)
    }

    @Test
    fun whatACutOffInstallSavedIsNeededWhileTheFm1Waits() {
        val rig = spool8()
        rig.tools.at = { if (it == InstallStep.WRITING) rig.unplug() }
        rig.install()
        val saved = rig.kept.single().id
        val waits = mapOf(saved to InstallNeed.WAITS)
        assertEquals(Updater.WAITS, rig.work?.leaves)
        assertEquals(waits, rig.state.needs)
        rig.tap { dismiss() }
        assertEquals("nobody is there to ask", waits, rig.state.needs)

        // the app was closed: no work says it any more
        assertEquals("with no FM-1 there", waits, UpdaterRig(store = rig.store).start(ActiveFm1Transport.NONE).state.needs)
        val next = UpdaterRig("ota-FM-1_900", rig.store).start()
        assertNull(next.work)
        assertEquals(waits, next.state.needs)
        next.tools.at = { if (it == InstallStep.RESTARTING_TO_UPDATE) next.unplug() }
        next.install()
        assertEquals("cut off once more", waits, next.state.needs)
        next.tools.at = {}
        next.plug()
        next.install()
        assertEquals(UpdateStep.DONE, next.work?.step)
        assertEquals(0, next.state.needs.size)
    }

    @Test
    fun whatIsGivenUpNeedsNoBackup() {
        // before anything was written: cancelled, or failed
        val cancelled = spool8()
        cancelled.loop.post { cancelled.updater.install(STANDARD) }
        while (cancelled.work?.let { it.step == UpdateStep.INSTALLING && it.canCancel } != true) cancelled.loop.run(50)
        assertEquals(listOf(InstallNeed.RUNS), cancelled.state.needs.values.toList())
        cancelled.tap { cancel() }
        assertEquals(1, cancelled.kept.size)
        assertEquals(0, cancelled.state.needs.size)
        val failed = spool8()
        failed.tools.at = { if (it == InstallStep.CHECKING) failed.unplug() }
        failed.install()
        assertEquals(InstallProblem.LOST.unchanged, failed.work?.error)
        assertEquals(1, failed.kept.size)
        assertEquals(0, failed.state.needs.size)

        // cut off, and then there is one that works: the person can say that it's over
        val rig = spool8()
        rig.tools.at = { if (it == InstallStep.WRITING) rig.unplug() }
        rig.install()
        val saved = rig.kept.single().id
        rig.tools.runs = "FM-1_10004800"
        rig.plug()
        assertEquals("the install still says that it waits", mapOf(saved to InstallNeed.WAITS), rig.state.needs)
        rig.tap { dismiss() }
        assertEquals(mapOf(saved to InstallNeed.MAY_BE_OVER), rig.state.needs)
        rig.unplug()
        assertEquals(mapOf(saved to InstallNeed.WAITS), rig.state.needs)
    }

    @Test
    fun whatSomebodyElseBeganIsAskedForUnlessTheFm1Knows() {
        val rig = UpdaterRig("ota-FM-1_900").start()
        assertTrue(rig.state.mustSayEdition)
        assertEquals(listOf(STANDARD, SD_CARD), rig.state.editions)
        assertEquals(UpdateSign.CUT_OFF, rig.state.sign)
        rig.tools.waitsFor = CARD_ENDS
        rig.tap { check() }
        assertFalse(rig.state.mustSayEdition)
        assertEquals(listOf(SD_CARD), rig.state.editions)
        rig.install(STANDARD)
        assertEquals(Updater.OTHER_EDITION, rig.work?.error)
        assertEquals(emptyList<String>(), rig.tools.installs)
        rig.install(STANDARD)
        assertEquals("the same button goes on with the right one", UpdateStep.DONE, rig.work?.step)
        assertEquals(listOf("FM-1_16004900"), rig.tools.installs)
        assertFalse("the FM-1 said it", rig.tools.isChosen)

        val asked = UpdaterRig("ota-FM-1_900").start().install(SD_CARD)
        assertEquals(UpdateStep.DONE, asked.work?.step)
        assertTrue("the person did", asked.tools.isChosen)
    }

    /** The look itself answers that question, so the FM-1 has a firmware after it. */
    @Test
    fun anInstallThatWaitedOnlyForItsLastQuestionIsFinishedByTheLook() {
        val rig = UpdaterRig("FM-1_10004800").start(spool8 = true)
        rig.tools.at = { if (it == InstallStep.RESTARTING) rig.unplug() }
        rig.install()
        assertEquals(InstallProblem.LOST.text, rig.work?.error)
        rig.tools.at = {}
        rig.tools.finishesAs = "FM-1_10004900"
        rig.plug()
        assertEquals("0.49", rig.state.fm1?.version)
        assertEquals(UpdateStep.DONE, rig.work?.step)
        assertNull(rig.work?.error)
        assertEquals("nothing is left to remember", setOf(ReleaseFeed.KEPT_FILE), rig.store.files.keys.filterNot { it[0].isDigit() }.toSet())

        // somebody else's, which this app knows nothing of
        val other = UpdaterRig("ota-FM-1_900")
        other.tools.finishesAs = "FM-1_10004800"
        other.start()
        assertEquals("SPOOL-8" to "0.48", other.state.fm1?.let { it.name to it.version })
        assertEquals(UpdateSign.NEWER, other.state.sign)
        assertFalse(other.state.mustSayEdition)
    }

    @Test
    fun andWhenThatComesAfterTheTapItSaysSoAndDoesntGoOnWithAnother() {
        val rig = UpdaterRig("ota-FM-1_900").apply { tools.waitsFor = STANDARD_ENDS }.start()
        rig.tools.finishesAs = "FM-1_10004800"
        rig.install()
        assertEquals(InstallProblem.ANOTHER_FINISHED.unchanged, rig.work?.error)
        assertNull(rig.work?.leaves)
        assertEquals("The install didn't begin", rig.work?.stoppedAt())
        assertEquals(emptyList<String>(), rig.tools.installs)
        assertEquals("0.48", rig.state.fm1?.version)
        rig.install()
        assertEquals("the next tap is for this one", UpdateStep.DONE, rig.work?.step)
        assertEquals(listOf("FM-1_10004900"), rig.tools.installs)
        assertEquals("and saves what is there now", 1, rig.backup.saves)

        // the installer may be the one that finds it
        val late = UpdaterRig("ota-FM-1_900").apply { tools.waitsFor = STANDARD_ENDS }.start()
        late.tools.at = {
            if (it == InstallStep.RESTARTING) {
                late.tools.runs = "FM-1_10004800"
                throw InstallException(InstallProblem.ANOTHER_FINISHED)
            }
        }
        late.install()
        assertEquals(InstallProblem.ANOTHER_FINISHED.unchanged, late.work?.error)
        assertNull(late.work?.leaves)
        assertEquals("and not that it didn't come back", "The install didn't begin", late.work?.stoppedAt())
    }

    /** It waits for nothing either, but stays: the installer sends it away, or writes its firmware with it. */
    @Test
    fun theHelperOfAFullBackupIsNoInstallThatFinished() {
        val rig = UpdaterRig("ota-FM-1_900").apply { tools.isHelper = true }.start()
        assertEquals(true, rig.state.fm1?.isUpdating)
        rig.install(SD_CARD)
        assertEquals(UpdateStep.DONE, rig.work?.step)
        assertEquals(listOf("FM-1_16004900"), rig.tools.installs)
    }

    /** One that waits for the rest of an SD install was plugged in while this one restarted. */
    @Test
    fun anotherFm1InItsPlaceGetsNothingUntilTheRightOneIsBack() {
        for (isAnUpdating in listOf(true, false)) {
            val rig = spool8()
            rig.tools.at = {
                if (it == InstallStep.RESTARTING_TO_UPDATE) {
                    rig.tools.runs = if (isAnUpdating) "ota-FM-1_900" else "FM-1_16004800"
                    rig.tools.waitsFor = CARD_ENDS
                    throw InstallException(InstallProblem.ANOTHER_FM1, isInUpdateMode = true)
                }
            }
            rig.install()
            rig.tools.at = {}
            repeat(3) {
                assertEquals(InstallProblem.ANOTHER_FM1.text, rig.work?.error)
                assertEquals(Updater.WAITS, rig.work?.leaves)
                assertEquals("nothing more was sent", 1, rig.tools.installs.size)
                rig.install()
            }
            rig.unplug()
            rig.tools.runs = "ota-FM-1_900"
            rig.tools.waitsFor = STANDARD_ENDS
            rig.plug()
            rig.install()
            assertEquals("${rig.work?.error}", UpdateStep.DONE, rig.work?.step)
            assertEquals(listOf("FM-1_10004900", "FM-1_10004900"), rig.tools.installs)
        }

        // the person wants this one after all
        val rig = spool8()
        rig.tools.at = { if (it == InstallStep.RESTARTING_TO_UPDATE) throw InstallException(InstallProblem.ANOTHER_FM1, isInUpdateMode = true) }
        rig.install()
        rig.tools.at = {}
        rig.tools.waitsFor = CARD_ENDS
        rig.tap { dismiss() }.tap { check() }.install(SD_CARD)
        assertEquals("${rig.work?.error}", UpdateStep.DONE, rig.work?.step)
        assertEquals("FM-1_16004900", rig.tools.installs.last())
    }

    @Test
    fun whatIsntSpool8sToFinishIsLeftAlone() {
        val rig = UpdaterRig("ota-FM-1_900")
        rig.tools.waitsFor = 0x93000
        rig.start()
        assertEquals(InstallProblem.OTHER_CUT_OFF.text, rig.state.whyNot)
        assertFalse(rig.state.mustSayEdition)
        for (edition in listOf(STANDARD, SD_CARD)) {
            rig.install(edition)
            assertEquals(InstallProblem.OTHER_CUT_OFF.text, rig.work?.error)
        }
        assertEquals(emptyList<String>(), rig.tools.installs)
        rig.unplug()
        rig.tools.waitsFor = STANDARD_ENDS
        rig.plug()
        assertNull("another one", rig.state.whyNot)
    }

    @Test
    fun ofTwoThatWereBegunNobodyKnowsWhichThisIs() {
        val store = MemoryStore()
        for ((runs, edition) in listOf("FM-1_10004800" to STANDARD, "FM-1_16004800" to SD_CARD)) {
            val rig = UpdaterRig(runs, store).start()
            rig.tools.at = { if (it == InstallStep.WRITING) rig.unplug() }
            rig.install(edition)
        }
        val chosen = UpdaterRig("ota-FM-1_900", MemoryStore(LinkedHashMap(store.files))).start()
        assertTrue(chosen.state.mustSayEdition)
        chosen.install(STANDARD)
        assertEquals("the person's word, and not the last one's", UpdateStep.DONE, chosen.work?.step)

        val rig = UpdaterRig("ota-FM-1_900", store).start()
        assertTrue(rig.state.mustSayEdition)
        rig.tools.waitsFor = STANDARD_ENDS
        rig.tap { check() }
        assertEquals("the FM-1's own word counts", listOf(STANDARD), rig.state.editions)
    }

    @Test
    fun anInstallThatDidntBeginIsntRemembered() {
        val rig = spool8()
        rig.tools.at = { if (it == InstallStep.CHECKING) throw InstallException(InstallProblem.REFUSED) }
        rig.install()
        assertEquals(InstallProblem.REFUSED.text, rig.work?.error)
        assertNull("it says itself that nothing was changed", rig.work?.leaves)
        assertNull(rig.store.files[CutOffInstalls.FILE])
    }

    @Test
    fun itsOnlyDoneWhenTheFm1SaysSoItself() {
        val rig = spool8()
        rig.tools.comesBackAs = "FM-1_10004800"
        rig.install()
        assertEquals("the build that it had", InstallProblem.OTHER_IDENTITY.text, rig.work?.error)
        assertNull(rig.store.files[CutOffInstalls.FILE])
    }

    @Test
    fun oneThatDoesntComeBackIsDoneOnceItDoes() {
        val rig = spool8()
        rig.tools.comesBackAs = "ota-FM-1_900"
        rig.install()
        assertEquals(InstallProblem.NO_RETURN.text, rig.work?.error)
        assertEquals(Updater.WAITS, rig.work?.leaves)
        assertTrue("it still waits", rig.store.files[CutOffInstalls.FILE] != null)
        rig.tap { check() }
        assertTrue(rig.work?.error != null)
        rig.unplug()
        rig.tools.runs = "FM-1_10004900"
        rig.plug()
        assertEquals("switched off and on it's there", UpdateStep.DONE, rig.work?.step)
        assertTrue(rig.work!!.error == null && rig.work!!.notes.isEmpty())
        assertNull(rig.store.files[CutOffInstalls.FILE])

        val first = mvaves()
        first.tools.comesBackAs = "ota-FM-1_900"
        first.install().tap { answer(true) }
        first.tools.runs = "FM-1_10004900"
        first.tap { check() }
        assertEquals("its sounds are still missing", listOf(FactorySounds.ADD_TO_BANK), first.work?.notes)
    }

    @Test
    fun oneThatIsSlowToTellItsVersionIsAskedAgain() {
        val rig = UpdaterRig("FM-1_100")
        rig.says.value = SessionSays(usbName = "SPOOL-8 FM-1")
        rig.fm1.onUse = { if (rig.tools.identified == 2) rig.tools.runs = "FM-1_10004900" }
        rig.start()
        assertEquals("0.49", rig.state.fm1?.version)
        assertNull(rig.state.offer)
    }

    @Test
    fun aPartThatIsMissingIsAddedByAnotherInstall() {
        val rig = spool8()
        rig.tools.missing = InstallException(InstallProblem.STOPPED, message = "Without the wavetables.")
        rig.install()
        assertEquals(UpdateStep.DONE, rig.work?.step)
        assertEquals(listOf("Without the wavetables."), rig.work?.notes)
        assertTrue(rig.work!!.isPartMissing && rig.state.offer == null)
        rig.tools.missing = null
        rig.install()
        assertEquals(2, rig.tools.installs.size)
        assertFalse(rig.work!!.isPartMissing)
    }

    // ---- cancelling

    @Test
    fun itCanBeCancelledUntilTheFm1RestartsForIt() {
        val downloading = spool8()
        downloading.site.onGet = {
            assertEquals(UpdateStep.DOWNLOADING to true, downloading.work?.let { it.step to it.canCancel })
            downloading.updater.cancel()
        }
        downloading.install()
        assertNull(downloading.work)
        assertEquals("the list, and the first file of it", 2, downloading.site.asked.size)
        downloading.assertNothingWasSent()

        for (at in listOf(UpdateStep.SAVING, UpdateStep.INSTALLING)) {
            val rig = spool8()
            rig.loop.post { rig.updater.install(STANDARD) }
            while (rig.work?.let { it.step == at && it.canCancel } != true) rig.loop.run(50)
            assertTrue("$at", rig.fm1.isTaken.value)
            rig.tap { cancel() }
            assertNull("$at", rig.work)
            assertEquals("$at", 0, rig.fm1.open)
            assertFalse("$at", rig.fm1.isTaken.value)
            assertEquals("$at", "FM-1_10004800", rig.tools.runs)
            assertNull("$at", rig.store.files[CutOffInstalls.FILE])
            rig.install()
            assertEquals("$at: and begun again", UpdateStep.DONE, rig.work?.step)
        }
    }

    @Test
    fun afterThatItGoesOnToTheEnd() {
        val rig = spool8()
        rig.tools.at = { step ->
            if (step == InstallStep.WRITING) {
                assertFalse(rig.work!!.canCancel)
                rig.updater.cancel()
                rig.updater.dismiss()
                rig.updater.install(STANDARD)
            }
        }
        rig.install()
        assertEquals(UpdateStep.DONE, rig.work?.step)
        assertEquals(1, rig.tools.installs.size)
    }

    @Test
    fun aCancelThatComesAMomentTooLateIsntOne() {
        val rig = spool8()
        rig.tools.at = { step -> if (step == InstallStep.RESTARTING_TO_UPDATE) rig.tools.job!!.cancel() }
        rig.install()
        assertEquals(UpdateStep.DONE, rig.work?.step)
        assertEquals("FM-1_10004900", rig.tools.runs)
    }
}
