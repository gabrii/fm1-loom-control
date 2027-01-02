package com.gabrii.spool8.update.install

private const val AGAIN = "Unplug the USB cable, plug it back in and tap Install to carry on."

/** Why an install can't begin, or where it ended, and what to tell the person: the site's words (tools/installer_page). */
enum class InstallProblem(internal val text: String) {
    // Before anything is sent
    NEEDS_CABLE("An install needs the USB cable: the FM-1 doesn't take one over Bluetooth. Connect it with a cable and tap Install."),
    DAMAGED_PACKAGE("The firmware arrived damaged. Try again."),
    WRONG_PACKAGE("That isn't the firmware this FM-1 was to get. Try again."),

    // Before anything is written: the FM-1 goes on with what it has
    NOT_FOUND("No FM-1 found. Check that it's on, that the USB cable carries data, and that no other app is using it. Then try again."),
    NOT_AN_FM1("That isn't an FM-1."),
    OPEN_FIRMWARE(
        "This FM-1 runs M-VAVE's Open firmware, which only takes M-VAVE's own. Put their standard firmware back first, under " +
            "\"Back to the stock firmware\" in LOOM-8's installer on a computer.",
    ),
    FOREIGN_LOADER(
        "This FM-1 is in the update mode of M-VAVE's own firmware. Finish that update with M-VAVE's updater, then come back.",
    ),
    REFUSED("This FM-1's firmware didn't accept the update. Nothing was changed."),

    // On the way: InstallException.isInUpdateMode says whether anything was written
    LOST("The FM-1 was disconnected. $AGAIN"),
    STOPPED("The FM-1 stopped answering. $AGAIN"),
    BAD_REQUEST("The FM-1 asked for something the firmware doesn't have. $AGAIN"),
    NO_LOADER("The FM-1 didn't come back in update mode. $AGAIN"),

    // Written
    NO_RETURN("The firmware is written, but the FM-1 didn't come back. Switch it off and on."),
    OTHER_IDENTITY("The firmware is written, but the FM-1 says it runs another one. Tap Install to try again."),
}

/**
 * [message] is what to tell the person, [detail] what there is for a log.
 *
 * @property isInUpdateMode the FM-1 has the update loader, as far as can be told, and nothing else runs on it until an install
 * is finished: any later one carries on from where this one was. Without it the FM-1 runs a firmware: the one it had, or after
 * [InstallProblem.OTHER_IDENTITY] what it says.
 */
class InstallException(
    val problem: InstallProblem,
    val detail: String = "",
    val isInUpdateMode: Boolean = false,
    message: String = problem.text,
) : Exception(message)
