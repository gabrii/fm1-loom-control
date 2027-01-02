package com.gabrii.spool8.projects

import com.gabrii.spool8.library.LibraryEntry
import kotlinx.coroutines.flow.StateFlow

/** The FM-1's projects beside this device's, and what goes from one to the other. */
interface ProjectsModel {
    val state: StateFlow<ProjectsState>

    /** The screen is open, or not any more: the FM-1 is asked for its projects only while it is. */
    fun setShown(shown: Boolean)

    fun saveHere(slot: Int)

    /** Asks first ([ProjectsState.question]). */
    fun putOnFm1(id: String, slot: Int)
    fun answer(yes: Boolean)

    fun rename(id: String, name: String)
    fun remove(id: String)

    /** Out of the app as a file, and a file into it. */
    fun give(id: String)
    fun take()

    /** Closes what [ProjectsState.error] says. */
    fun dismiss()
}

data class ProjectsState(
    /** Null until they are known, or with no FM-1 that can tell them. */
    val onFm1: List<ProjectSlot>? = null,
    /** Why they aren't, when they can't be. */
    val fm1Says: String? = null,
    val here: List<LibraryEntry> = emptyList(),
    val question: ProjectQuestion? = null,
    val work: CopyWork? = null,
    val error: String? = null,
)

/** Before a project goes into a place of the FM-1's. */
data class ProjectQuestion(
    val entry: LibraryEntry,
    val slot: Int,
    /** What is there now. It is saved on this device first. */
    val replaces: ProjectSummary?,
    /** Changes of the open project that aren't saved, and would be lost. */
    val losesChanges: Boolean = false,
    /** What the project plays and this FM-1 doesn't have. */
    val missingSamples: List<String> = emptyList(),
)

data class CopyWork(val isToFm1: Boolean, val slot: Int, val progress: Float)
