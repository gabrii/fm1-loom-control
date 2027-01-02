package com.gabrii.spool8.projects

import com.gabrii.spool8.library.LibraryEntry
import com.gabrii.spool8.samples.MissingSample
import kotlinx.coroutines.flow.StateFlow

/** The FM-1's projects beside this device's, and what goes from one to the other. */
interface ProjectsModel {
    val state: StateFlow<ProjectsState>

    /** The screen is open, or not any more: the FM-1 is asked for its projects only while it is. */
    fun setShown(shown: Boolean)

    /** Asks the FM-1 for its projects again. */
    fun look()

    /** One after the other, when it's called for several. */
    fun saveHere(slot: Int)

    /**
     * The same, and then it goes from the FM-1: only once its copy here was read again and is the same. Not the open one, nor by
     * every firmware ([whyNotMoved]).
     */
    fun moveHere(slot: Int)

    /** Asks first ([ProjectsState.question]). */
    fun putOnFm1(id: String, slot: Int)
    fun answer(yes: Boolean)

    fun rename(id: String, name: String)
    fun remove(id: String)

    /** Out of the app as a file, and a file into it. */
    fun give(id: String)
    fun take()

    /** Which projects of [ProjectsState.offer] come in, by their slots: none closes it. */
    fun bring(slots: Set<Int>)

    /** The same once more, where [ProjectsState.canTryAgain]. */
    fun tryAgain()

    /** Closes what [ProjectsState.error] and [ProjectsState.note] say. */
    fun dismiss()
}

data class ProjectsState(
    /** Null until they are known, or with no FM-1 that can tell them. */
    val onFm1: List<ProjectSlot>? = null,
    /** Why they aren't, when they can't be. */
    val fm1Says: String? = null,
    /** Why there aren't more of them, when the FM-1 has more. */
    val fm1Lacks: String? = null,
    /** Why no project can go from this FM-1, when that is so. */
    val cannotMove: String? = null,
    /** The FM-1 is asked for them now. */
    val isLooking: Boolean = false,
    /** It can be asked for them again. */
    val canLook: Boolean = false,
    val here: List<LibraryEntry> = emptyList(),
    val question: ProjectQuestion? = null,
    val offer: ProjectOffer? = null,
    val work: CopyWork? = null,
    val error: String? = null,
    /** What went wrong may go well the next time, once the person has done what [error] says. */
    val canTryAgain: Boolean = false,
    /** What was done, and what else there is to know of it. */
    val note: String? = null,
)

/** Why what is in [slots] can't go from the FM-1, and what to do about it: null when it can. */
fun ProjectsState.whyNotMoved(slots: Set<Int>): String? =
    cannotMove ?: onFm1?.firstOrNull { it.isOpen && it.slot in slots }?.let { LinkProjects.isOpen(it.slot) }

/** Before a project goes into a place of the FM-1's. */
data class ProjectQuestion(
    val entry: LibraryEntry,
    val slot: Int,
    /** What is there now. It is saved on this device first. */
    val replaces: ProjectSummary?,
    /** Changes of the open project that aren't saved, and would be lost. */
    val losesChanges: Boolean = false,
    /** What the project plays and this FM-1 doesn't have, or not as the project knows it. Null when that can't be seen. */
    val missingSamples: List<MissingSample>? = emptyList(),
    /** The FM-1 asks too, on its screen. */
    val asksOnFm1: Boolean = false,
    /** It was asked before, and what was there has changed since. */
    val hasChanged: Boolean = false,
)

/** A whole backup that came in from outside: which of its projects are wanted? */
data class ProjectOffer(val name: String, val projects: List<ProjectSummary>)

data class CopyWork(
    val isToFm1: Boolean,
    val slot: Int,
    val progress: Float,
    /** Before the question: what is there is saved, and the project's samples are looked for. */
    val isPreparing: Boolean = false,
    /** The FM-1 waits for its SEL button. */
    val isAsking: Boolean = false,
    /** It goes from the FM-1 once it is here: [isRemoving] says that it is, and goes now. */
    val isMove: Boolean = false,
    val isRemoving: Boolean = false,
    /** Which one it is of those that were asked for together. */
    val number: Int = 1,
    val of: Int = 1,
)
