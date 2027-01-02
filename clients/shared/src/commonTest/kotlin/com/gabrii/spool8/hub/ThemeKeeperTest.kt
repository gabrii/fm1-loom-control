package com.gabrii.spool8.hub

import com.gabrii.spool8.library.MemoryStore
import com.gabrii.spool8.library.TakenFile
import com.gabrii.spool8.library.inTurns
import com.gabrii.spool8.mirror.MirrorPicture
import com.gabrii.spool8.theme.AppTheme
import com.gabrii.spool8.theme.Fm1ThemeAccess
import com.gabrii.spool8.theme.Fm1Themes
import com.gabrii.spool8.theme.FmTheme
import com.gabrii.spool8.theme.ThemeCode
import com.gabrii.spool8.theme.ThemeFile
import com.gabrii.spool8.theme.ThemeLibrary
import com.gabrii.spool8.theme.Themes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.yield

private class FakeThemes : Fm1ThemeAccess {
    override val slots = MutableStateFlow(Fm1Themes(Fm1Themes.Status.READY, Themes.originals.map { it.theme }, shown = 2))
    override val display = MutableStateFlow<AppTheme?>(null)
    var draft: FmTheme? = null
    var looks = 0
    var fails = false

    override fun look() {
        looks++
    }

    override fun show(draft: FmTheme?) {
        this.draft = draft
    }

    override suspend fun keep(theme: FmTheme, slot: Int): Boolean {
        yield()
        if (!fails) slots.value = slots.value.let { now -> now.copy(slots = now.slots.toMutableList().also { it[slot] = theme }) }
        return !fails
    }

    override suspend fun sample(page: Int, theme: FmTheme): MirrorPicture? = null

    override fun setDisplay(theme: AppTheme?) {
        display.value = theme
    }
}

class ThemeKeeperTest {
    private val dusk = Themes.BLUEPRINT.theme.named("dusk")

    private class Rig(scope: CoroutineScope) {
        val fm1 = FakeThemes()
        val store = MemoryStore()
        val exchange = FakeExchange()
        val model = ThemeKeeper(scope, fm1, ThemeLibrary(store) { 1_798_900_000_000L }, exchange)
        val now get() = model.state.value
        val names get() = now.here.map { it.theme.name }

        suspend fun tap(what: ThemeKeeper.() -> Unit) {
            model.what()
            settle()
        }
    }

    private fun test(block: suspend Rig.() -> Unit) = inTurns {
        val scope = CoroutineScope(coroutineContext + kotlinx.coroutines.Job())
        Rig(scope).run {
            tap { setShown(true) }
            block()
        }
    }

    @Test
    fun whatIsWrittenOverIsSavedHereFirst() = test {
        fm1.slots.value = fm1.slots.value.copy(slots = listOf(Themes.TAPE_DECK.theme, dusk, Themes.BW.theme))
        settle()
        tap { putOnFm1("pounamu", 1) }
        assertEquals(Themes.POUNAMU.theme, fm1.slots.value.slots[1])
        assertEquals("dusk", names.first())
        assertEquals("\"pounamu\" is on the FM-1 now. \"dusk\", which was there, is saved here. To see it, pick it on the FM-1: Setup, THEME.", now.note)
        assertNull(now.work)
        // what is here already isn't saved again
        tap { putOnFm1("tape_deck", 2) }
        assertEquals("\"tape deck\" is on the FM-1 now.", now.note)
        assertEquals(5, names.size)
    }

    /** Without the room for the one that is there, it stays there. */
    @Test
    fun nothingIsWrittenOverThatCouldntBeSaved() = test {
        fm1.slots.value = fm1.slots.value.copy(slots = listOf(Themes.TAPE_DECK.theme, dusk, Themes.BW.theme))
        settle()
        store.failsAfter = 0
        tap { putOnFm1("pounamu", 1) }
        assertEquals(dusk, fm1.slots.value.slots[1])
        assertTrue(now.error != null)
        assertNull(now.work)
    }

    @Test
    fun whenTheFm1DoesntTakeItItIsSaid() = test {
        fm1.fails = true
        val looks = fm1.looks
        tap { putOnFm1("pounamu", 0) }
        assertEquals("\"pounamu\" didn't get to the FM-1. Keep it connected, and try again.", now.error)
        assertEquals(looks + 1, fm1.looks)
        assertNull(now.work)
    }

    @Test
    fun nothingGoesToAnFm1ThatCantTakeIt() = test {
        for (status in listOf(Fm1Themes.Status.OLD_FIRMWARE, Fm1Themes.Status.READING, Fm1Themes.Status.NO_FM1)) {
            fm1.slots.value = fm1.slots.value.copy(status = status)
            settle()
            tap { putOnFm1("pounamu", 0) }
            assertEquals(Themes.TAPE_DECK.theme, fm1.slots.value.slots[0])
        }
    }

    @Test
    fun aThemeOfTheFm1IsCopiedHereOnce() = test {
        fm1.slots.value = fm1.slots.value.copy(slots = listOf(dusk, Themes.BLUEPRINT.theme, Themes.BW.theme))
        settle()
        tap { saveHere(0) }
        assertEquals("\"dusk\" is saved here.", now.note)
        assertEquals(now.here.first().id, now.latest)
        tap { saveHere(0) }
        assertEquals("\"dusk\" is here already.", now.note)
        assertEquals(1, names.count { it == "dusk" })
    }

    @Test
    fun editingAnOriginalMakesACopy() = test {
        tap { edit("bw") }
        assertEquals("b/w", now.edit?.copyOf)
        assertEquals("b/w 2", now.edit?.draft?.name)
        assertEquals(false, now.edit?.isChanged)
        val mine = now.edit!!.draft.with(FmTheme.BG, Themes.BLUEPRINT.theme.bg)
        tap { draft(mine) }
        assertEquals(mine, fm1.draft, "the FM-1 shows it meanwhile")
        tap { saveEdit() }
        assertNull(now.edit)
        assertNull(fm1.draft)
        assertEquals(mine, now.here.first().theme)
        assertEquals(Themes.BW, now.here.last())
        // and the next one is another name
        tap { edit("bw") }
        assertEquals("b/w 3", now.edit?.draft?.name)
    }

    @Test
    fun editingAnyOtherChangesIt() = test {
        tap { edit("pounamu") }
        assertNull(now.edit?.copyOf)
        tap { draft(now.edit!!.draft.named("jade")) }
        tap { saveEdit() }
        assertEquals(listOf("jade", "tape deck", "blueprint", "b/w"), names)
    }

    /** By its copy here, if there is one. */
    @Test
    fun whatIsOnTheFm1CanBeEditedToo() = test {
        fm1.slots.value = fm1.slots.value.copy(slots = listOf(dusk, Themes.POUNAMU.theme, Themes.BW.theme))
        settle()
        tap { editSlot(0) }
        assertEquals("dusk", now.edit?.copyOf)
        assertEquals("dusk", now.edit?.draft?.name)
        tap { cancelEdit() }
        tap { editSlot(1) }
        assertEquals("pounamu", now.edit?.id)
        tap { cancelEdit() }
        assertEquals(listOf("pounamu", "tape deck", "blueprint", "b/w"), names, "nothing was saved")
    }

    /** The page is left with the editor open: the FM-1 has its own colors, and the draft is there when the person comes back. */
    @Test
    fun aDraftWaitsForItsPage() = test {
        tap { edit("pounamu") }
        val mine = Themes.POUNAMU.theme.named("jade")
        tap { draft(mine) }
        tap { setShown(false) }
        assertNull(fm1.draft)
        assertEquals(mine, now.edit?.draft)
        tap { setShown(true) }
        assertEquals(mine, fm1.draft)
    }

    @Test
    fun aDraftThatCantBeSavedStaysOpen() = test {
        tap { edit("pounamu") }
        tap { draft(Themes.POUNAMU.theme.named("jade")) }
        store.failsAfter = 0
        tap { saveEdit() }
        assertEquals("jade", now.edit?.draft?.name)
        assertTrue(now.error != null)
    }

    /** "Display Theme" in the settings: the app is colored by the theme as it is now, and by the FM-1 once it's gone. */
    @Test
    fun theAppsOwnThemeFollowsTheLibrary() = test {
        fm1.setDisplay(Themes.POUNAMU)
        settle()
        tap { edit("pounamu") }
        val jade = Themes.POUNAMU.theme.named("jade")
        tap { draft(jade) }
        assertEquals(Themes.POUNAMU, fm1.display.value)
        tap { saveEdit() }
        assertEquals(jade, fm1.display.value?.theme)
        tap { remove("pounamu") }
        assertNull(fm1.display.value)
        fm1.setDisplay(Themes.BW)
        settle()
        assertEquals(Themes.BW, fm1.display.value)
    }

    @Test
    fun filesComeAndGo() = test {
        tap { give("bw") }
        assertEquals(listOf("b_w.thm"), exchange.given)
        exchange.toTake = TakenFile("my_dusk.thm", ThemeFile.write(dusk))
        tap { take() }
        assertEquals("my dusk", names.first())
        exchange.toTake = TakenFile("mail.txt", ThemeCode.write(dusk).encodeToByteArray())
        tap { take() }
        assertEquals("dusk", names.first())
        exchange.toTake = TakenFile("song.loom8", ByteArray(50_000))
        tap { take() }
        assertEquals("There is no theme in this file.", now.error)
        exchange.toTake = null
        tap { dismiss() }
        tap { take() }
        assertNull(now.error)
    }

    @Test
    fun aNameIsFreeAndFits() {
        assertEquals("dusk", freeName("dusk", listOf("dawn")))
        assertEquals("dusk 2", freeName("dusk", listOf("dusk")))
        assertEquals("dusk 4", freeName("dusk 2", listOf("dusk", "dusk 2", "dusk 3")))
        assertEquals("tape dec 2", freeName("tape deck", listOf("tape deck")))
        assertEquals("80 2", freeName("80", listOf("80")))
    }

    @Test
    fun theAppIsShownInTheThemeThatIsPickedForIt() = test {
        assertNull(now.inApp)
        tap { useInApp("pounamu") }
        assertEquals(Themes.POUNAMU, fm1.display.value)
        assertEquals("pounamu", now.inApp)
        tap { useInApp("none of them") }
        assertEquals("pounamu", now.inApp)
        tap { useInApp(null) }
        assertNull(now.inApp)
        assertNull(fm1.display.value)
    }
}
