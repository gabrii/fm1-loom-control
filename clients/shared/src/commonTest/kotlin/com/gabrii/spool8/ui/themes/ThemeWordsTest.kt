package com.gabrii.spool8.ui.themes

import com.gabrii.spool8.theme.AppTheme
import com.gabrii.spool8.theme.Fm1Themes
import com.gabrii.spool8.theme.ThemeCode
import com.gabrii.spool8.theme.Themes
import com.gabrii.spool8.theme.ThemesState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ThemeWordsTest {
    private val dusk = AppTheme("dusk", Themes.BLUEPRINT.theme.named("dusk"))
    private val slots = listOf(Themes.TAPE_DECK.theme, dusk.theme, Themes.BW.theme)
    private val linked = ThemesState(Fm1Themes(Fm1Themes.Status.READY, slots, shown = 1), here = listOf(dusk) + Themes.shipped)

    private fun picksOf(state: ThemesState, slot: Int?, its: AppTheme?) = ThemePicks(state, slot, its, here = "this phone")

    @Test
    fun theRowsSayWhereAThemeIsShown() {
        assertEquals(listOf(null, "On its screen and in this app", null), slots.indices.map { linked.aboutSlot(it) })
        assertNull(linked.aboutHere(dusk))
        assertEquals("Original", linked.aboutHere(Themes.BW))

        val own = linked.copy(inApp = "dusk")
        assertEquals(listOf(null, "On its screen", null), slots.indices.map { own.aboutSlot(it) })
        assertEquals("In this app", own.aboutHere(dusk))
        assertEquals("Original · In this app", linked.copy(inApp = Themes.BW.id).aboutHere(Themes.BW))
    }

    @Test
    fun aScreenReaderHearsNameOriginalAndWhereItIsShown() {
        val spoken = listOf("tape deck, original", "dusk, on the FM-1's screen, in this app", "b/w, original")
        assertEquals(spoken, slots.indices.map { linked.spokenSlot(it) })
        assertEquals("dusk, on the FM-1's screen", linked.spokenHere(dusk))
        assertEquals("b/w, original, in this app", linked.copy(inApp = Themes.BW.id).spokenHere(Themes.BW))
    }

    @Test
    fun theAppIsGivenThePickedThemeOrFollowsTheFm1Again() {
        fun picks(state: ThemesState, its: AppTheme?) = picksOf(state, null, its).let { it.forApp?.id to it.canFollow }
        assertEquals(null to false, picks(linked, null))
        assertEquals("dusk" to false, picks(linked, dusk))
        val own = linked.copy(inApp = "dusk")
        assertEquals(null to true, picks(own, null))
        assertEquals(null to true, picks(own, dusk))
        assertEquals(Themes.BW.id to false, picks(own, Themes.BW))
        assertTrue("dusk" in picksOf(own, null, null).hint)
        assertTrue("follows the FM-1" in picksOf(linked, null, null).hint)
    }

    @Test
    fun withoutAnFm1ThatTakesThemThereAreNoWaysAndAReason() {
        for ((status, word) in listOf(Fm1Themes.Status.NO_FM1 to "connect", Fm1Themes.Status.OLD_FIRMWARE to "firmware")) {
            val picks = picksOf(linked.copy(fm1 = Fm1Themes(status)), null, dusk)
            assertFalse(picks.hasWays || picks.canPut || picks.canSave, "$status")
            assertTrue(word in picks.hint, picks.hint)
        }
        assertTrue(picksOf(linked, 0, dusk).run { hasWays && canPut })
    }

    @Test
    fun aTextThatIsNoThemeGetsOneSentence() {
        val code = ThemeCode.write(dusk.theme)
        assertNull(ThemeCode.read(code).whyNot())
        val said = listOf("hello", code.dropLast(9), code.replace("theme1", "theme2"), code.drop(3), code.replaceRange(30, 31, "!"))
            .map { assertNotNull(ThemeCode.read(it).whyNot()) }
        assertTrue("end" in said[1], said[1])
        assertTrue("newer" in said[2], said[2])
        assertEquals(said[0], said[3])
        assertTrue("changed" in said[4], said[4])
        for (its in said) assertEquals(1, its.count { it == '.' }, its)
    }
}
