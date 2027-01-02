package com.gabrii.spool8.update

import com.gabrii.spool8.link.Fm1Line
import com.gabrii.spool8.mirror.MirrorEdition
import com.gabrii.spool8.update.install.FirmwarePackage
import com.gabrii.spool8.update.install.FirmwareResources
import com.gabrii.spool8.update.install.InstallProgress
import com.gabrii.spool8.update.install.Installed
import com.gabrii.spool8.update.install.Installer
import com.gabrii.spool8.update.install.identify as identifyFm1

/** What [Updater] has done to an FM-1 by the installer. Tests have their own. */
internal open class InstallTools {
    open suspend fun identify(line: Fm1Line, says: SessionSays): Fm1Firmware? = identifyFm1(line, says.firmware, says.usbName)

    /**
     * Of which edition the install is that an FM-1 in its update mode waits for the rest of. Null when it doesn't say. [line] is
     * for this work alone.
     */
    open suspend fun editionBegun(line: Fm1Line): MirrorEdition? = null

    open suspend fun install(
        line: Fm1Line,
        firmware: FirmwarePackage,
        resources: FirmwareResources,
        onProgress: (InstallProgress) -> Unit,
    ): Installed = Installer(firmware, resources, onProgress = onProgress).run(line)
}
