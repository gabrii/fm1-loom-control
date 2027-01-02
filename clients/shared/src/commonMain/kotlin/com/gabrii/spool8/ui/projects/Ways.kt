package com.gabrii.spool8.ui.projects

import com.gabrii.spool8.hub.copyOf
import com.gabrii.spool8.library.LibraryEntry
import com.gabrii.spool8.projects.ProjectSlot
import com.gabrii.spool8.projects.ProjectsState
import com.gabrii.spool8.projects.listed
import com.gabrii.spool8.projects.whyNotMoved
import com.gabrii.spool8.ui.library.Picks

/** What can be done with [picks], to either side, and what the page says of it. [here]: "this phone". */
internal class Ways(private val state: ProjectsState, picks: Picks, private val here: String) {
    private val isFree = state.work == null && !state.isLooking
    private val places: List<ProjectSlot> = state.onFm1.orEmpty().filter { it.slot in picks.places }
    private val whyNotMoved: String? = state.whyNotMoved(picks.places)

    /** The place for [entry], when it's one. */
    private val place: ProjectSlot? = places.singleOrNull()
    val entry: LibraryEntry? = state.here.firstOrNull { it.id == picks.here }

    /** The places that come here, from the first to the last. */
    val slots: List<Int> = places.map { it.slot }.sorted()
    val canCopy: Boolean = isFree && places.isNotEmpty() && places.all { it.project != null }
    val canMove: Boolean = canCopy && whyNotMoved == null
    val canPut: Boolean = isFree && entry != null && place != null

    /** What is put on the FM-1 goes over something, or into a place that is empty. */
    val isReplace: Boolean = place == null || place.project != null

    /** For who can't see the picks. */
    val copySays: String get() = "Copy ${projects()} to $here"
    val moveSays: String get() = "Move ${projects()} to $here"
    val putSays: String
        get() = when {
            entry == null || place == null -> "Replace a project on the FM-1"
            isReplace -> "Replace project ${place.slot + 1} with \"${entry.what.name}\""
            else -> "Copy \"${entry.what.name}\" to place ${place.slot + 1} on the FM-1"
        }

    private fun projects(): String = when (slots.size) {
        0 -> "a project"
        1 -> "project ${slots.single() + 1}"
        else -> "projects ${listed(slots.map { "${it + 1}" }, most = slots.size)}"
    }

    /** What would happen, or why it can't. */
    val hint: String
        get() {
            val there = place?.project
            val number = place?.let { it.slot + 1 }
            return when {
                entry != null && state.onFm1 == null -> "To put it on the FM-1, connect one."
                entry != null && place == null -> "Now pick its place on the FM-1."
                entry != null && there == null -> "Copy puts it in place $number, which is empty."
                entry != null -> {
                    val isSaved = state.here.copyOf(there!!) != null
                    "Replace puts it in the place of project $number, which is saved here${if (isSaved) "" else " first"}."
                }
                places.any { it.project == null } && places.size > 1 -> "One of them is empty: pick only projects to copy or move them."
                place != null && there == null -> "Place $number is empty.${if (state.here.isEmpty()) "" else " Pick a project to put there."}"
                places.isNotEmpty() -> {
                    val copy = if (places.size == 1) "Copy it here" else "Copy the ${places.size} projects here"
                    when {
                        // (the FM-1 doesn't tell by itself that another one was opened)
                        whyNotMoved != null -> {
                            val it = if (places.size == 1) "it" else "them"
                            "You can copy $it, but not move $it. $whyNotMoved${if (state.cannotMove == null) " Then press Look again." else ""}"
                        }
                        places.size == 1 -> "$copy, or move it: that empties its place on the FM-1."
                        else -> "$copy, or move them: that empties their places on the FM-1."
                    }
                }
                state.onFm1.orEmpty().any { it.project != null } -> "Pick a project to copy it to the other side."
                state.onFm1 != null && state.here.isNotEmpty() -> "Pick a project here and a place on the FM-1 to copy it there."
                state.here.isNotEmpty() -> "Pick a project to download, rename or delete it."
                else -> "A project that you download from here can be added again with \"Add a file\"."
            }
        }
}
