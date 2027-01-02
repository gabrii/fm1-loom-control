package com.gabrii.spool8.backup

import com.gabrii.spool8.card.CardTables
import com.gabrii.spool8.link.crc32
import com.gabrii.spool8.link.le16
import com.gabrii.spool8.link.le32
import com.gabrii.spool8.link.u16
import com.gabrii.spool8.link.u32

/** What the firmware calls itself in everything that is said to the person. */
internal const val NAME = "SPOOL-8"

/**
 * A `.loom8` file, read and made without an FM-1: what the firmware keeps, in parts (base/device/backup.c has the format), and
 * after it the sections that LOOM-8 adds (app/web/backup). A port of the website's own (base/web/backup/index.html: parse,
 * split, join, only), which takes and refuses the same files with the same words.
 */
class Loom8File private constructor(
    /** What the FM-1 sends and takes: the file without its sections. */
    val image: ByteArray,
    /** Saved while the FM-1 played: what it hadn't saved yet isn't in it. */
    val wasPlaying: Boolean,
    val parts: List<Part>,
    val sections: List<Section>,
) {
    /** One thing the firmware saves. [data] is empty for nothing saved there. */
    class Part(
        val id: Int,
        val data: ByteArray,
        /** The FM-1 couldn't reach it (its card was out). Restoring leaves it as it is. */
        val isLeftOut: Boolean,
    )

    /** [tag] is four letters. */
    class Section(val tag: String, val data: ByteArray)

    fun section(tag: String): ByteArray? = sections.find { it.tag == tag }?.data

    val isMissingParts: Boolean get() = parts.any { it.isLeftOut }

    /** The project saved in [slot] (from 0), or null for none there: nothing saved, or left out. */
    fun project(slot: Int): Loom8Project? {
        val own = partsOf(slot)
        if (own.size < PROJECT_PARTS || own.any { it.isLeftOut } || own[0].data.size < Loom8Project.LEAST_SETTINGS) return null
        return Loom8Project(slot, own.map { it.data }, section(CARD_TABLES)?.let(CardTables::ofSection))
    }

    /** False for a project that is out of reach: nothing is known of it. */
    fun isProjectKnown(slot: Int): Boolean = partsOf(slot).none { it.isLeftOut }

    /** Those with something saved in them. */
    val projects: List<Loom8Project> get() = (0 until PROJECTS).mapNotNull(::project)

    private fun partsOf(slot: Int): List<Part> = parts.drop(FIRST_PROJECT + slot * PROJECT_PARTS).take(PROJECT_PARTS)

    /**
     * An image with the project of slot [from] alone, in slot [to]. Everything else is marked as left out, which a restore
     * leaves as it is.
     */
    fun imageOf(from: Int, to: Int = from): ByteArray = imageOf(
        to,
        partsOf(from).mapIndexed { i, part ->
            if (part.isLeftOut) null else if (i == 0) Loom8Project.settingsFor(part.data, from, to) else part.data
        },
        wasPlaying,
    )

    companion object {
        /** The projects that a backup holds. The SD edition has more, which stay on its card. */
        const val PROJECTS = 3

        /** A standard edition's samples: its bank, as [com.gabrii.spool8.samples.SampleBank] has it. */
        const val BANK = "LSMP"

        /** Made by the SD edition, whose samples are files on its card. */
        const val FROM_SD = "LSD1"

        /** One project by itself: which one it was, and what it plays. */
        const val ONE_PROJECT = "LPRJ"

        /** Which of the card's files one project of the SD edition plays. */
        const val CARD_TABLES = "LTAB"

        internal const val MAGIC = "LM8B"
        private const val VERSION = 2
        private const val OLDEST = 1

        /** The presets and kits, seven for each project, and since version 2 the user presets in two of their own. */
        private const val PARTS = 24
        private const val FIRST_PROJECT = 1
        private const val PROJECT_PARTS = 7

        private const val HEAD = 16
        private const val RECORD = 8
        private const val MOST_IN_A_PART = 3840
        private const val LEFT_OUT = 0xFFFF

        /** Throws [BackupException] for a file that isn't a backup, is damaged, or is another version's. */
        fun of(file: ByteArray): Loom8File {
            // (its sections first, as the website does: what is wrong with a file is said in the same words)
            val end = endOfImage(file)
            val sections = try {
                if (end < file.size) sectionsOf(file, end) else emptyList()
            } catch (e: BackupException) {
                throw if (isOurs(file)) e else NoBackupException(e.message.orEmpty())
            }
            return read(if (end < file.size) file.copyOf(end) else file, sections)
        }

        private fun isOurs(file: ByteArray) = file.size >= MAGIC.length && MAGIC.indices.all { file[it] == MAGIC[it].code.toByte() }

        fun join(image: ByteArray, sections: List<Section>): ByteArray {
            val out = ByteArray(image.size + sections.sumOf { 12 + it.data.size })
            var at = 0
            fun put(bytes: ByteArray) {
                bytes.copyInto(out, at)
                at += bytes.size
            }
            put(image)
            for (s in sections) {
                require(s.tag.length == 4)
                put(ByteArray(4) { s.tag[it].code.toByte() })
                put(le32(s.data.size.toLong()))
                put(s.data)
                put(le32(crc32(s.data)))
            }
            return out
        }

        /** An image of this version: [parts] in the firmware's order, null for one left out. */
        fun imageOf(parts: List<ByteArray?>, wasPlaying: Boolean = false): ByteArray {
            val out = ByteArray(HEAD + parts.sumOf { RECORD + (it?.size ?: 0) } + 4)
            var at = 0
            fun put(bytes: ByteArray) {
                bytes.copyInto(out, at)
                at += bytes.size
            }
            put(MAGIC.encodeToByteArray())
            put(le16(VERSION))
            put(le16(parts.size))
            put(le32(if (wasPlaying) 1 else 0))
            put(le32(crc32(out, 0, at)))
            parts.forEachIndexed { i, data ->
                put(le16(i + 1))
                put(le16(data?.size ?: LEFT_OUT))
                put(le32(if (data == null) 0 else crc32(data)))
                if (data != null) put(data)
            }
            put(le32(crc32(out, 0, at)))
            return out
        }

        /** The same with one project alone, in [slot]: [own] are its parts as they are, null for one left out. */
        internal fun imageOf(slot: Int, own: List<ByteArray?>, wasPlaying: Boolean): ByteArray {
            val at = FIRST_PROJECT + slot * PROJECT_PARTS
            return imageOf(List(PARTS) { own.getOrNull(it - at) }, wasPlaying)
        }

        private fun endOfImage(file: ByteArray): Int {
            var at = HEAD
            if (file.size >= HEAD) {
                var left = file.u16(6)
                while (left-- > 0 && at + RECORD <= file.size) {
                    val n = file.u16(at + 2)
                    at += RECORD + if (n == LEFT_OUT) 0 else n
                }
            }
            return at + 4
        }

        private fun sectionsOf(file: ByteArray, from: Int): List<Section> = buildList {
            var at = from
            while (at < file.size) {
                if (at + 8 > file.size) throw BackupException("This backup is damaged (a section after it is cut short).")
                val tag = (0 until 4).joinToString("") { (file[at + it].toInt() and 0xFF).toChar().toString() }
                val n = file.u32(at + 4)
                if (at + 8 + n + 4 > file.size) throw BackupException("This backup is damaged (its section $tag is cut short).")
                val end = at + 8 + n.toInt()
                if (file.u32(end) != crc32(file, at + 8, end)) {
                    throw BackupException("This backup is damaged (its section $tag: a byte changed).")
                }
                add(Section(tag, file.copyOfRange(at + 8, end)))
                at = end + 4
            }
        }

        private fun read(image: ByteArray, sections: List<Section>): Loom8File {
            if (image.size < HEAD + 4) throw NoBackupException("This file is too short to be a $NAME backup.")
            if (!isOurs(image)) throw NoBackupException("This file is not a $NAME backup.")
            val version = image.u16(4)
            val count = image.u16(6)
            if (image.u32(12) != crc32(image, 0, 12)) throw BackupException("This backup is damaged (its head).")
            if (version < OLDEST) {
                throw BackupException(
                    "This is a backup from an older $NAME (version $version). This $NAME can't restore it. Nothing was changed.",
                )
            }
            if (version > VERSION) {
                throw BackupException(
                    "This is a backup from a newer $NAME (version $version). Update this $NAME first, then restore it.",
                )
            }
            val parts = ArrayList<Part>()
            var at = HEAD
            if (image.size < HEAD + count * RECORD + 4) throw BackupException("This backup is cut short.")
            for (k in 1..count) {
                if (at + RECORD > image.size) throw BackupException("This backup is cut short.")
                val id = image.u16(at)
                val n = image.u16(at + 2)
                val sum = image.u32(at + 4)
                at += RECORD
                if (n == LEFT_OUT && sum == 0L) {
                    parts += Part(id, ByteArray(0), isLeftOut = true)
                    continue
                }
                if (n > MOST_IN_A_PART || at + n + 4 > image.size) throw BackupException("This backup is damaged (part $k).")
                if (crc32(image, at, at + n) != sum) throw BackupException("This backup is damaged (part $k: a byte changed).")
                parts += Part(id, image.copyOfRange(at, at + n), isLeftOut = false)
                at += n
            }
            if (at + 4 != image.size || image.u32(at) != crc32(image, 0, at)) {
                throw BackupException("This backup is damaged (the whole file's check).")
            }
            return Loom8File(image, image.u32(8) and 1L != 0L, parts, sections)
        }
    }
}
