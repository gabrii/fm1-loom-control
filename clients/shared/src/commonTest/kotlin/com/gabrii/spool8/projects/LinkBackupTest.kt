package com.gabrii.spool8.projects

import com.gabrii.spool8.assertEquals
import com.gabrii.spool8.assertNull
import com.gabrii.spool8.assertTrue
import com.gabrii.spool8.atOnce
import kotlin.test.Test
import kotlin.test.assertFailsWith

/** A whole backup put together from the projects' messages. */
class LinkBackupTest {
    private val presets = List(3) { part -> ByteArray(300 + 50 * part) { (it * (part + 3)).toByte() } }

    private fun fm1(isSd: Boolean) = ProjFm1(isSd).apply {
        save(0, ProjParts.simA)
        save(1, ProjParts.simB)
        shared = presets
        isUnsaved = true
    }

    /** As the firmware has them in a backup of its own: the presets, three projects, the user presets in two. */
    private fun objectsOf(fm1: ProjFm1) = listOf(presets[0]) + (0..2).flatMap { fm1.slots[it].take(7) } + presets.drop(1)

    private fun lists(objects: List<ByteArray?>) = objects.map { it?.toList() }

    @Test
    fun itHasAllThatTheFirmwaresOwnHas() {
        for (isSd in listOf(false, true)) {
            val fm1 = fm1(isSd).apply { isPlaying = true }
            val steps = mutableListOf<Float>()
            val backup = atOnce { LinkBackup.read(ProjLine(fm1)) { steps += it } }
            assertEquals(24, backup.objects.size)
            assertEquals(lists(objectsOf(fm1)), lists(backup.objects))
            assertEquals(listOf(isSd, true), listOf(backup.isFromSd, backup.wasPlaying))
            assertEquals(steps.sorted(), steps)
            assertEquals(1f, steps.last())
            assertEquals(if (isSd) 3 else 2, backup.lacks().size)
            assertTrue(backup.lacks().last().startsWith("Project 1 has changes"))
            assertEquals(if (isSd) 3 else 1, backup.lacks(hasSamples = true).size)
        }
    }

    @Test
    fun aProjectSavedMeanwhileIsReadAgain() {
        val fm1 = fm1(isSd = false)
        var gets = 0
        val line = ProjLine(fm1) {
            if (ProjFrame.of(it)?.op == ProjOp.GET.ordinal && ++gets == 30) fm1.save(0, ProjParts.tiny)
            listOf(ProjLine.Late(it))
        }
        val backup = atOnce { LinkBackup.read(line) {} }
        assertEquals(ProjParts.tiny[0].toList(), backup.objects[1]!!.toList())
        assertEquals(lists(objectsOf(fm1)), lists(backup.objects))
    }

    @Test
    fun withoutItsCardTheSdEditionsOthersAreLeftOut() {
        val fm1 = fm1(isSd = true).apply { isCardIn = false }
        val backup = atOnce { LinkBackup.read(ProjLine(fm1)) {} }
        assertEquals(fm1.slots[0][0].toList(), backup.objects[1]!!.toList())
        for (i in 8..21) assertNull("object $i", backup.objects[i])
        assertTrue(backup.lacks().first().startsWith("The card wasn't in the FM-1"))
    }

    @Test
    fun aLinkThatGoesIsGoneOnFrom() {
        val fm1 = fm1(isSd = false)
        val all = ProjLine(fm1).also { atOnce { LinkBackup.read(it) {} } }.sent
        for (cut in 1..all) {
            val line = ProjLine(fm1).apply { cutAt = cut }
            assertEquals(lists(objectsOf(fm1)), lists(atOnce { LinkBackup.read(line) {} }.objects))
            assertTrue("$cut: ${line.sent} of $all", line.sent < all + 30)
        }
        fm1.refuses[ProjOp.STAT] = 6
        assertEquals(ProjectProblem.BUSY, assertFailsWith<ProjectException> { atOnce { LinkBackup.read(ProjLine(fm1)) {} } }.problem)
    }
}
