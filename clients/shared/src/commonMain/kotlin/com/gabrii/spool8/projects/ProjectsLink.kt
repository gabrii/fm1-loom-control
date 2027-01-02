package com.gabrii.spool8.projects

import com.gabrii.spool8.backup.Loom8File
import com.gabrii.spool8.link.Fm1Line
import com.gabrii.spool8.link.LineUse

/** A way for projects to and from an FM-1: which one there is, its firmware says. */
class ProjectsLink(
    val projects: Fm1Projects,
    /** How many of the SD edition's projects it reaches, from the first on. It always reaches the standard edition's three. */
    val placesOnSd: Int,
    /** How [Fm1Projects.list] and [Fm1Projects.read] have the line, and [Fm1Projects.write]. */
    val reads: LineUse,
    val writes: LineUse,
    /** The FM-1 asks on its screen before every write. */
    val asksOnFm1: Boolean,
    /** It says which project is open, and whether that has changes: else a write may always lose some. */
    val tellsChanges: Boolean,
    /** Why no project can be removed from the FM-1 this way ([Fm1Projects.clear]): null when one can. */
    val cannotMove: String?,
    /** A list takes so long that it isn't asked for again each time the page opens. */
    val isSlow: Boolean,
) {
    companion object {
        /** The places that SPOOL-8 SD has. */
        const val ON_SD = 16

        /** By the FM-1's own messages for projects, over USB and Bluetooth. */
        fun of(projects: LinkProjects) = ProjectsLink(
            projects, ON_SD, reads = LineUse.BESIDE, writes = LineUse.ALONE, asksOnFm1 = false, tellsChanges = true,
            cannotMove = null, isSlow = false,
        )

        /** Over the backup protocol, for a firmware that has nothing better. It needs the USB cable. */
        fun of(projects: UsbProjects) = ProjectsLink(
            projects, Loom8File.PROJECTS, reads = LineUse.ALONE, writes = LineUse.ALONE, asksOnFm1 = true, tellsChanges = false,
            cannotMove = UsbProjects.NOTHING_REMOVED, isSlow = true,
        )

        /**
         * The one that the FM-1 on [line] has, as [projectsOn]: null for an older firmware over Bluetooth. That one is found out by
         * its silence, which takes 1.4 s, so it's asked once for each link. [link] is the same one each time: it goes on with what
         * was cut off.
         */
        suspend fun on(line: Fm1Line, link: LinkProjects, older: UsbProjects): ProjectsLink? = when (projectsOn(line, link, older)) {
            link -> of(link)
            older -> of(older)
            else -> null
        }
    }
}
