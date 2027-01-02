package com.gabrii.spool8.projects

import com.gabrii.spool8.backup.Loom8File
import com.gabrii.spool8.link.LineUse

/** A way for projects to and from an FM-1: which one there is, its firmware says. */
class ProjectsLink(
    val projects: Fm1Projects,
    /** How many of the FM-1's projects it reaches, from the first on. */
    val places: Int,
    /** How [Fm1Projects.list] and [Fm1Projects.read] have the line, and [Fm1Projects.write]. */
    val reads: LineUse,
    val writes: LineUse,
    val needsCable: Boolean,
    /** The FM-1 asks on its screen before every write. */
    val asksOnFm1: Boolean,
    /** It says which project is open, and whether that has changes: else a write may always lose some. */
    val tellsChanges: Boolean,
    /** A list takes so long that it isn't asked for again each time the page opens. */
    val isSlow: Boolean,
) {
    companion object {
        /** Over the backup protocol, for a firmware that has nothing better. */
        fun of(projects: UsbProjects) = ProjectsLink(
            projects, Loom8File.PROJECTS, reads = LineUse.ALONE, writes = LineUse.ALONE,
            needsCable = true, asksOnFm1 = true, tellsChanges = false, isSlow = true,
        )
    }
}
