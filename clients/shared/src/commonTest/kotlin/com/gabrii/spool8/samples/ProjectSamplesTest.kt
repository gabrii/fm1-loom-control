package com.gabrii.spool8.samples

import com.gabrii.spool8.FlakyLine
import com.gabrii.spool8.assertEquals
import com.gabrii.spool8.assertNull
import com.gabrii.spool8.assertTrue
import com.gabrii.spool8.atOnce
import com.gabrii.spool8.card.CardPaths
import com.gabrii.spool8.card.CardTables
import com.gabrii.spool8.card.FakeCard
import com.gabrii.spool8.card.Fm1CardFiles
import com.gabrii.spool8.link.le32
import kotlin.test.Test

/** What tests/host/app_samples.c says of the same: each kind's numbers, one a bit. */
internal fun ProjectSounds.asBits(): String {
    fun bits(numbers: Iterable<Int>) = numbers.fold(0L) { all, n -> all or (1L shl n) }.toString(16)
    return listOf(bits(own + samples.map { it + 16 }), bits(cymbals), bits(instruments), bits(wavetables.map { it - 1 })).joinToString(" ")
}

class ProjectSamplesTest {
    private val bank = Fm1SampleBank().namesIn(SampleVectors.bank)

    @Test
    fun everyFormatPlaysWhatTheFirmwareSays() {
        for (p in SampleVectors.projects) {
            val stored = StoredProject.of(p.parts)
            assertEquals("format ${p.format}", p.plays.substringBeforeLast(' '), stored?.sounds(withIdle = true)?.asBits()?.substringBeforeLast(' '))
            val all = stored!!.sounds(withIdle = true)
            val heard = ProjectSounds.of(p.parts)!!
            assertTrue("format ${p.format}", all.samples.containsAll(heard.samples) && all.own.containsAll(heard.own))
        }
    }

    @Test
    fun noProject() {
        val settings = SampleVectors.projects.last().parts.first()
        assertNull(ProjectSounds.of(emptyList()))
        assertNull(ProjectSounds.of(listOf(ByteArray(0))))
        assertNull(ProjectSounds.of(listOf(ByteArray(4000))))
        assertNull("a newer format", ProjectSounds.of(listOf(settings.copyOf().also { it[4] = 41 })))
        assertNull("cut short", ProjectSounds.of(listOf(settings.copyOf(settings.size - 1))))
    }

    @Test
    fun patternsThatAreNotWholePlayNothing() {
        val parts = SampleVectors.projects.map { it.parts }.last { ProjectSounds.of(it) != ProjectSounds.of(it.take(1)) }
        val knobs = ProjectSounds.of(parts.take(1))
        assertEquals(knobs, ProjectSounds.of(listOf(parts[0], parts[1].copyOf(parts[1].size - 1))))
        assertEquals(knobs, ProjectSounds.of(listOf(parts[0], parts[1].copyOf().also { it[40] = (it[40] + 1).toByte() })))
    }

    private val sounds = ProjectSounds(samples = setOf(1, 3, 9), own = setOf(0, 5), wavetables = setOf(2), instruments = setOf(2), cymbals = setOf(1))

    @Test
    fun whatItPlaysInABank() {
        val needs = sounds.inBank(bank)
        assertEquals(
            listOf("USER 1 dusty snare", "USER 3 pad f3", "WAVETABLE 2 reed", "OWN 1 kick", "OWN 6 piano"),
            needs.map { "${it.kind} ${it.place} ${it.name}" },
        )
        assertEquals(emptyList<MissingSample>(), missingFrom(bank, needs.filter { it.name != "piano" }))
        assertEquals(listOf("piano GONE null"), missingFrom(bank, needs).map { it.said() })
    }

    private fun MissingSample.said() = "${sample.name} $why $place"

    @Test
    fun whatAnotherFm1Lacks() {
        val needs = sounds.inBank(bank).filter { it.kind != SoundKind.OWN }
        assertEquals(listOf("dusty snare GONE null", "pad f3 GONE null", "reed GONE null"), missingFrom(emptyList(), needs).map { it.said() })
        // (one place further on, and the same name with another sound)
        val moved = bank.map { s -> if (s.place == null) s else s.copy(place = s.place + 1) }
        assertEquals(listOf("dusty snare ELSEWHERE 2", "pad f3 ELSEWHERE 4"), missingFrom(moved, needs).map { it.said() })
        for (other in listOf<(BankSample) -> BankSample>(
            { it.copy(frames = it.frames + 1) }, { it.copy(rate = 4000) }, { it.copy(root = 1) }, { it.copy(checksum = 1) },
        )) {
            val changed = bank.map { if (it.place == 1) other(it) else it }
            assertEquals(listOf("dusty snare CHANGED null"), missingFrom(changed, needs).map { it.said() })
        }
        // (a file that says names alone, or a bank whose sounds weren't read)
        val names = needs.map { ProjectSample(it.kind, it.place, it.name) }
        assertEquals(emptyList<MissingSample>(), missingFrom(bank, names))
        assertEquals(emptyList<MissingSample>(), missingFrom(bank.map { it.copy(checksum = null) }, needs))
    }

    @Test
    fun whatItPlaysFromACard() {
        val long = "a name that is longer than the FM-1 has room for ".repeat(3).trim() + ".wav"
        val table = ByteArray(32 * 256)
        fun record(place: Int, path: String, size: Long) {
            path.encodeToByteArray().copyInto(table, (place - 1) * 256)
            le32(size).copyInto(table, (place - 1) * 256 + 244)
        }
        record(1, "/samples/dusty snare.wav", 1000)
        record(3, "/samples/pads/$long", 3)
        val instruments = ByteArray(8 * 232).also { "/samples/harp/harp.sfz".encodeToByteArray().copyInto(it, 232) }
        val card = FakeCard()
        card.put(CardPaths.samplesOf(0), table)
        card.put(CardPaths.instrumentsOf(0), instruments)
        card.put("/samples/Dusty Snare.WAV", ByteArray(1000))
        card.put("/samples/pads/$long", ByteArray(3))
        card.put("${CardPaths.OWN_SAMPLES}/kick.wav")
        val files = Fm1CardFiles()
        val line = FlakyLine(card::answer)

        val needs = atOnce { sounds.onCard(CardTables.read(line, files, 0)) }
        assertEquals(
            listOf(
                "USER 1 /samples/dusty snare.wav", "USER 3 /samples/pads/$long", "INSTRUMENT 2 /samples/harp/harp.sfz",
                "OWN 1 /FM1/FM-1_16/FACTORY/kick.wav", "OWN 6 /FM1/FM-1_16/FACTORY/piano.wav", "OWN 19 /FM1/FM-1_16/FACTORY/9ride.csp",
            ),
            needs.map { "${it.kind} ${it.place} ${it.path}" },
        )
        assertEquals(
            listOf("harp.sfz GONE null", "piano GONE null", "9ride GONE null"),
            atOnce { missingFrom(line, files, needs) }.map { it.said() },
        )
        card.put("/samples/Dusty Snare.WAV", ByteArray(1001))
        assertEquals("dusty snare.wav CHANGED null", atOnce { missingFrom(line, files, needs) }.first().said())
        assertTrue(atOnce { CardTables.read(line, files, 4) }.isEmpty)
    }
}
