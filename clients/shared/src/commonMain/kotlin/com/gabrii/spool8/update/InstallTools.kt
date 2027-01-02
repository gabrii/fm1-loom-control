package com.gabrii.spool8.update

import com.gabrii.spool8.link.Fm1Line
import com.gabrii.spool8.update.install.BegunInstalls
import com.gabrii.spool8.update.install.FirmwarePackage
import com.gabrii.spool8.update.install.FirmwareResources
import com.gabrii.spool8.update.install.InstallProgress
import com.gabrii.spool8.update.install.Installed
import com.gabrii.spool8.update.install.Installer
import com.gabrii.spool8.update.install.WaitingInstall
import com.gabrii.spool8.update.install.findWaitingInstall
import com.gabrii.spool8.update.install.identify as identifyFm1

/** What [Updater] has done to an FM-1 by the installer. Tests have their own. */
internal open class InstallTools {
    open suspend fun identify(line: Fm1Line, says: SessionSays): Fm1Firmware? = identifyFm1(line, says.firmware, says.usbName)

    /**
     * What an FM-1 in its update mode says itself of the install it waits for the rest of, without what this app remembers: that
     * may be of another FM-1. [line] is for this work alone.
     */
    open suspend fun waiting(line: Fm1Line): WaitingInstall? = findWaitingInstall(line)

    open suspend fun install(
        line: Fm1Line,
        firmware: FirmwarePackage,
        resources: FirmwareResources,
        begun: BegunInstalls,
        isChosen: Boolean,
        onProgress: (InstallProgress) -> Unit,
    ): Installed = Installer(firmware, resources, begun, isChosen, onProgress = onProgress).run(line)
}
