package com.gabrii.spool8.ui.library

import com.gabrii.spool8.library.LibraryEntry
import com.gabrii.spool8.projects.ProjectSlot

/** What is picked on the projects page: places on the FM-1, and one of the projects here. */
internal data class Picks(val places: Set<Int> = emptySet(), val here: String? = null) {
    /** One place for the project that is to go there; without one, as many as are to be saved. */
    fun tapPlace(slot: Int): Picks = when {
        slot in places -> copy(places = places - slot)
        here != null -> copy(places = setOf(slot))
        else -> copy(places = places + slot)
    }

    fun tapHere(id: String): Picks =
        if (id == here) copy(here = null) else Picks(places.takeIf { it.size == 1 }.orEmpty(), id)

    /** Without what is gone meanwhile. */
    fun among(slots: List<ProjectSlot>?, entries: List<LibraryEntry>): Picks = Picks(
        places.filterTo(mutableSetOf()) { place -> slots.orEmpty().any { it.slot == place } },
        here?.takeIf { id -> entries.any { it.id == id } },
    )
}
