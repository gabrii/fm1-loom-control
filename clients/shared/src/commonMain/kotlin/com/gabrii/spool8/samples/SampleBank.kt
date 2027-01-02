package com.gabrii.spool8.samples

import com.gabrii.spool8.link.Fm1Line

/** The user's sample bank on an FM-1 (standard edition), as the image that backups hold (section LSMP). */
interface SampleBank {
    suspend fun read(line: Fm1Line, onProgress: (Float) -> Unit): ByteArray
    suspend fun write(line: Fm1Line, image: ByteArray, onProgress: (Float) -> Unit)
    suspend fun names(line: Fm1Line): List<BankSample>

    /** Of an image, without an FM-1. Throws for one that is damaged. */
    fun namesIn(image: ByteArray): List<BankSample>
}

/** [place] is the user's place, from 1, or null for one of LOOM-8's own sounds. */
data class BankSample(val name: String, val place: Int?, val rate: Int, val frames: Int)
