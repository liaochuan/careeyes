package org.liaocl.careeyes.util

import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings

/**
 * Opens the system night light / eye comfort settings.
 *
 * Vendor naming differs, so the night display action is tried first (Android 8.0+),
 * then the generic display settings, then the top level settings page.
 * Returns true when one of them was started successfully.
 */
fun openSystemEyeCareSettings(context: Context): Boolean = openFirst(
    context,
    listOfNotNull(
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Settings.ACTION_NIGHT_DISPLAY_SETTINGS
        } else {
            null
        },
        Settings.ACTION_DISPLAY_SETTINGS,
        Settings.ACTION_SETTINGS,
    ),
)

/** Opens the system display settings, falling back to the top level settings page. */
fun openDisplaySettings(context: Context): Boolean = openFirst(
    context,
    listOf(Settings.ACTION_DISPLAY_SETTINGS, Settings.ACTION_SETTINGS),
)

/** Tries each action in order and reports whether one of them could be started. */
private fun openFirst(context: Context, actions: List<String>): Boolean {
    for (action in actions) {
        val intent = Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { context.startActivity(intent) }.isSuccess) return true
    }
    return false
}
