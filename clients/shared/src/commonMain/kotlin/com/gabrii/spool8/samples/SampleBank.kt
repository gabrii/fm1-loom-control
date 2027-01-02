package com.gabrii.spool8.samples

import com.gabrii.spool8.link.Fm1Line

/**
 * The user's sample bank on an FM-1 (standard edition), as the image that backups hold (section LSMP). LOOM-8 SD has none:
 * its samples are files on the card.
 */
interface SampleBank {
    suspend fun read(line: Fm1Line, onProgress: (Float) -> Unit): ByteArray

    /**
     * Replaces the whole bank, unless the FM-1 has just this one already. LOOM-8 plays on meanwhile, but without a single
     * sample, its own too, from the first moment on.
     *
     * The FM-1 erases the old bank as this begins and takes the new one as its very last step: cut off between the two it has
     * no samples at all, and never half of them. Writing the same [image] again puts that right, so whoever calls this keeps
     * it until this returns. What was begun isn't cancelled. Throws [SamplesException], which says whether it came to that.
     */
    suspend fun write(line: Fm1Line, image: ByteArray, onProgress: (Float) -> Unit)

    suspend fun names(line: Fm1Line): List<BankSample>

    /** Of an image, without an FM-1. Throws for one that is damaged. */
    fun namesIn(image: ByteArray): List<BankSample>
}

/**
 * [place] is the user's place, from 1, or null for one of LOOM-8's own sounds, and for a wavetable of the user's, which
 * no sample knob has: [wavetable] is its place among them, from 1.
 */
data class BankSample(
    val name: String,
    val place: Int?,
    val rate: Int,
    val frames: Int,
    val wavetable: Int? = null,
    /** The MIDI note it plays at its own pitch. Null where it isn't known. */
    val root: Int? = null,
    /** CRC-32 of its sound as the bank stores it. Null unless the whole image was there to sum. */
    val checksum: Long? = null,
)

/** What went wrong with the samples, for the person to read. */
class SamplesException(
    message: String,
    /** The FM-1's bank was being written: it has no samples until it is written again. */
    val isBankEmpty: Boolean = false,
    cause: Throwable? = null,
) : Exception(message, cause)
