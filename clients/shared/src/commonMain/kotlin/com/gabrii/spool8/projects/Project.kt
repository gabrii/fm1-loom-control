package com.gabrii.spool8.projects

import com.gabrii.spool8.link.Fm1Line

/** A project, on the FM-1 or in a file: what can be told of it without opening it. */
data class ProjectSummary(
    /** Its place on the FM-1 it is or was on, from 0. */
    val slot: Int,
    val bpm: Float? = null,
    val scenes: Int? = null,
    val bytes: Int = 0,
    /** What tells two projects apart: the same for the same contents. */
    val checksum: Long = 0,
    /** What it plays from the FM-1's samples. They stay on the FM-1: a project only names them. */
    val samples: List<String> = emptyList(),
)

data class ProjectSlot(
    val slot: Int,
    /** Null for an empty one. */
    val project: ProjectSummary?,
    val isOpen: Boolean = false,
    /** The open one has changes that aren't saved yet. */
    val isChanged: Boolean = false,
)

/** The FM-1's projects, one by one. A project goes as a `.loom8` file with that project alone in it. */
interface Fm1Projects {
    suspend fun list(line: Fm1Line): List<ProjectSlot>

    suspend fun read(line: Fm1Line, slot: Int, onProgress: (Float) -> Unit): ByteArray

    /**
     * Writes [file]'s project into [slot]: all of it or, when it breaks off, nothing. What was there is gone after, so whoever
     * calls this has saved it. Throws [ProjectException] with what to tell the person.
     */
    suspend fun write(line: Fm1Line, slot: Int, file: ByteArray, onProgress: (Float) -> Unit)
}

class ProjectException(message: String, cause: Throwable? = null) : Exception(message, cause)
