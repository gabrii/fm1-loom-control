package com.gabrii.spool8.samples

import com.gabrii.spool8.card.CardEntry
import com.gabrii.spool8.card.CardException
import com.gabrii.spool8.card.CardFiles
import com.gabrii.spool8.card.CardPaths
import com.gabrii.spool8.card.CardProblem
import com.gabrii.spool8.card.CardTables
import com.gabrii.spool8.link.Fm1Line

/**
 * What a project plays that isn't in it: the numbers its tracks, its kits' keys and its steps pick. The samples stay on the
 * FM-1, shared by all its projects.
 */
data class ProjectSounds(
    /** The user's samples by their place, from 1. */
    val samples: Set<Int>,
    /** LOOM-8's own samples, from 0: [OWN_NAMES]. */
    val own: Set<Int>,
    /** The user's wavetables, from 1 (standard edition). */
    val wavetables: Set<Int>,
    /** The project's instruments, from 1 (LOOM-8 SD). */
    val instruments: Set<Int>,
    /** The kits' 909 cymbals, from 0: [CYMBAL_NAMES]. Files of their own on LOOM-8 SD only. */
    val cymbals: Set<Int>,
) {
    /** Nothing that somebody put on the FM-1: LOOM-8's own sounds at most. */
    val isOwnOnly: Boolean get() = samples.isEmpty() && wavetables.isEmpty() && instruments.isEmpty()

    /**
     * They with what [bank] has at their places. What it has nothing for is left out, as nobody can say what it was, but
     * LOOM-8's own are known by their names.
     */
    fun inBank(bank: List<BankSample>): List<ProjectSample> =
        samples.sorted().mapNotNull { place ->
            bank.find { it.place == place }?.let { ProjectSample(SoundKind.USER, place, it) }
        } +
            wavetables.sorted().mapNotNull { n ->
                bank.find { it.wavetable == n }?.let { ProjectSample(SoundKind.WAVETABLE, n, it) }
            } +
            own.sorted().map { n ->
                bank.ownNamed(OWN_NAMES[n])?.let { ProjectSample(SoundKind.OWN, n + 1, it) }
                    ?: ProjectSample(SoundKind.OWN, n + 1, OWN_NAMES[n])
            }

    /** They with the card's files that the project's [tables] have for them. */
    fun onCard(tables: CardTables): List<ProjectSample> =
        samples.sorted().mapNotNull { place ->
            tables.sample(place)?.let { ProjectSample(SoundKind.USER, place, nameOf(it.path), it.path, fileSize = it.size) }
        } +
            instruments.sorted().mapNotNull { n ->
                tables.instrument(n)?.let { ProjectSample(SoundKind.INSTRUMENT, n, nameOf(it), it) }
            } +
            own.sorted().map { ownFile(it + 1, OWN_NAMES[it], "wav") } +
            cymbals.sorted().map { ownFile(OWN_NAMES.size + it + 1, CYMBAL_NAMES[it], "csp") }

    private fun ownFile(place: Int, name: String, type: String) =
        ProjectSample(SoundKind.OWN, place, name, "${CardPaths.OWN_SAMPLES}/$name.$type")

    companion object {
        val OWN_NAMES = listOf(
            "kick", "snare", "hat", "clap", "sweep", "piano", "upright", "strings", "brass", "flute", "orch hit", "vinyl",
            "classic", "heat", "choke", "ecstasy", "bowl",
        )
        val CYMBAL_NAMES = listOf("9hh", "9ride", "9crash")

        /** Every number that a project's tables on the card have room for. */
        val ALL_ON_CARD = ProjectSounds((1..32).toSet(), emptySet(), emptySet(), (1..8).toSet(), emptySet())

        /**
         * Of a project as the firmware stores it, and as a `.loom8` file has it: [parts] are its settings, then its patterns
         * in up to six. Null when there is no project that LOOM-8 would load: an empty slot, or one of a newer format.
         */
        fun of(parts: List<ByteArray>): ProjectSounds? = StoredProject.of(parts)?.sounds()

        private fun nameOf(path: String) = path.substringAfterLast('/')
    }
}

enum class SoundKind {
    /** A sample of the user's. */
    USER,

    /** One of LOOM-8's own. */
    OWN,

    /** A wavetable of the user's. */
    WAVETABLE,

    /** A .sfz file on the card, with the samples it names beside it. */
    INSTRUMENT,
}

/** One that a project plays. What isn't known of it is null, as in a file that only says names. */
data class ProjectSample(
    val kind: SoundKind,
    /** From 1, among its kind. */
    val place: Int,
    val name: String,
    /** On the card (LOOM-8 SD). */
    val path: String? = null,
    val rate: Int? = null,
    val frames: Int? = null,
    val root: Int? = null,
    val checksum: Long? = null,
    val fileSize: Long? = null,
) {
    constructor(kind: SoundKind, place: Int, it: BankSample) :
        this(kind, place, it.name, null, it.rate, it.frames, it.root, it.checksum)
}

/** What a project would miss on an FM-1. */
data class MissingSample(
    val sample: ProjectSample,
    val why: Why,
    /** With [Why.ELSEWHERE], where the FM-1 has it. */
    val place: Int? = null,
) {
    enum class Why {
        /** The FM-1 has none of that name. Another one may play in its place. */
        GONE,

        /** It has one of that name at another place, where the project doesn't look for it. */
        ELSEWHERE,

        /** It has one of that name there that isn't the same: another length, rate, root note or sound. */
        CHANGED,
    }
}

/** What [needs] has that an FM-1 (standard edition) with [bank] lacks. */
fun missingFrom(bank: List<BankSample>, needs: List<ProjectSample>): List<MissingSample> = needs.mapNotNull { need ->
    fun placeOf(s: BankSample) = when (need.kind) {
        SoundKind.USER -> s.place
        SoundKind.WAVETABLE -> s.wavetable
        else -> null
    }
    val there = if (need.kind == SoundKind.OWN) bank.ownNamed(need.name) else bank.find { placeOf(it) == need.place }
    val elsewhere = bank.find { placeOf(it) != null && it.name == need.name }
    when {
        there?.name == need.name ->
            if (there.isLike(need)) null else MissingSample(need, MissingSample.Why.CHANGED)
        elsewhere != null -> MissingSample(need, MissingSample.Why.ELSEWHERE, placeOf(elsewhere))
        else -> MissingSample(need, MissingSample.Why.GONE)
    }
}

/**
 * What [needs] has that the card in an FM-1 with LOOM-8 SD lacks. Lists the folders they are in, once each. A sample's file
 * that was moved or renamed is missing here, though LOOM-8 SD looks for it by its size and date and may find it.
 */
suspend fun missingFrom(line: Fm1Line, card: CardFiles, needs: List<ProjectSample>): List<MissingSample> {
    val folders = mutableMapOf<String, List<CardEntry>>()
    return needs.mapNotNull { need ->
        val path = need.path ?: return@mapNotNull MissingSample(need, MissingSample.Why.GONE)
        val folder = path.substringBeforeLast('/').ifEmpty { "/" }
        val entries = folders.getOrPut(folder) {
            try {
                card.list(line, folder)
            } catch (e: CardException) {
                if (e.problem == CardProblem.NOT_THERE) emptyList() else throw e
            }
        }
        // (as the card itself has it: capital letters are the same as small ones)
        val name = path.substringAfterLast('/')
        val there = entries.find { !it.isFolder && it.name.equals(name, ignoreCase = true) }
            // (a list cuts long names short)
            ?: if (name.encodeToByteArray().size > LISTED) card.stat(line, path)?.takeIf { !it.isFolder } else null
        when {
            there == null -> MissingSample(need, MissingSample.Why.GONE)
            need.fileSize != null && need.fileSize != there.size -> MissingSample(need, MissingSample.Why.CHANGED)
            else -> null
        }
    }
}

/** The most bytes of a name that the FM-1 has room for in a list. */
private const val LISTED = 119

/** LOOM-8's own sound of that name, as its knobs find it: among its own, or else the first one of the user's (sample.c). */
private fun List<BankSample>.ownNamed(name: String): BankSample? {
    val named = filter { it.wavetable == null && it.name == name }
    return named.find { it.place == null } ?: named.firstOrNull()
}

private fun BankSample.isLike(need: ProjectSample): Boolean {
    fun <T : Any> same(a: T?, b: T?) = a == null || b == null || a == b
    return same(frames, need.frames) && same(rate, need.rate) && same(root, need.root) && same(checksum, need.checksum)
}
