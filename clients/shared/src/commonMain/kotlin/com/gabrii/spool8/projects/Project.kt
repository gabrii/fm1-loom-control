package com.gabrii.spool8.projects

import com.gabrii.spool8.link.Fm1Line

/** A project, on the FM-1 or in a file: what can be told of it without opening it. */
data class ProjectSummary(
    /** Its place on the FM-1 it is or was on, from 0. */
    val slot: Int,
    val bpm: Float? = null,
    val scenes: Int? = null,
    val bytes: Int = 0,
    /** What tells two projects apart: the same for the same contents. 0 only for an empty slot. */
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
     * calls this has saved it: [expected] is that copy's [ProjectSummary.checksum], 0 for an empty slot. If the slot holds
     * something else by now, nothing is written ([ProjectProblem.CHANGED]). When the slot is the open one and has unsaved
     * changes, they are lost only with [loseChanges]; without it, nothing is written ([ProjectProblem.UNSAVED]).
     * [onAsked] is called when the FM-1 asks on its screen and waits for the person, as older firmware does for every write.
     */
    suspend fun write(
        line: Fm1Line,
        slot: Int,
        file: ByteArray,
        expected: Long,
        loseChanges: Boolean,
        onAsked: () -> Unit,
        onProgress: (Float) -> Unit,
    ): WrittenProject

    /**
     * Empties [slot], for whoever has saved what is in it: [expected] is that copy's [ProjectSummary.checksum]. If the slot holds
     * something else by now, it stays ([ProjectProblem.CHANGED]); if it's empty already, this is done. The open project can't be
     * removed ([ProjectProblem.NOT_ALLOWED]).
     */
    suspend fun clear(line: Fm1Line, slot: Int, expected: Long)
}

data class WrittenProject(
    /** The checksum that the slot has now: the FM-1 tidies an open project, so it may not be the file's. */
    val checksum: Long,
    /** What else the person should know, such as samples that this FM-1 doesn't have. */
    val note: String? = null,
)

/** What stopped it, where a screen can do more than show the message. */
enum class ProjectProblem { PLAYING, UNSAVED, CHANGED, ROOM, CARD, NEWER_FORMAT, NOT_A_PROJECT, NOT_ALLOWED, BUSY, LINK, OTHER }

/** [message] is for the person: what happened and what to do. */
class ProjectException(
    message: String,
    val problem: ProjectProblem = ProjectProblem.OTHER,
    cause: Throwable? = null,
) : Exception(message, cause)
