package org.liaocl.careeyes.engine

import org.liaocl.careeyes.data.ReminderStyle

/** The surface a break is shown on. */
enum class BreakUi { FULL_SCREEN, LIGHT_BAR, NOTIFICATION }

/**
 * Decides how a break reaches the user.
 *
 * A manual rest always opens the full screen page. A scheduled break follows the stored
 * style, and the light bar degrades to a notification when the overlay permission is missing.
 */
fun breakUiFor(style: ReminderStyle, manual: Boolean, overlayGranted: Boolean): BreakUi = when {
    manual -> BreakUi.FULL_SCREEN
    style == ReminderStyle.FULL_SCREEN -> BreakUi.FULL_SCREEN
    style == ReminderStyle.LIGHT_BAR && overlayGranted -> BreakUi.LIGHT_BAR
    else -> BreakUi.NOTIFICATION
}
