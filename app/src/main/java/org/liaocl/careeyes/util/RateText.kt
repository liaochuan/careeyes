package org.liaocl.careeyes.util

import android.content.Context
import org.liaocl.careeyes.R
import kotlin.math.roundToInt

/**
 * Formats a 0..1 rate for the statistics page and the recaps. Null means there is no completed
 * break to rate yet, so a dash is shown instead of a misleading percentage.
 */
fun rateText(context: Context, rate: Float?): String =
    if (rate == null) {
        context.getString(R.string.settings_rate_none)
    } else {
        context.getString(R.string.settings_rate_value, (rate * 100).roundToInt())
    }
