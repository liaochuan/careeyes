package org.liaocl.careeyes.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.dp
import org.liaocl.careeyes.data.AppSettings

private val CareEyesShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(28.dp),
    extraLarge = RoundedCornerShape(36.dp),
)

private val CareEyesTypography = Typography()

/** True only while the user has enabled the e-ink switch; every e-ink branch reads this. */
val LocalEinkMode = staticCompositionLocalOf { false }

@Composable
fun CareEyesTheme(
    settings: AppSettings,
    content: @Composable () -> Unit,
) {
    val eink = settings.einkMode
    val systemDark = isSystemInDarkTheme()
    val dark = !eink && when (settings.darkMode) {
        "light" -> false
        "dark" -> true
        else -> systemDark
    }
    val scheme = remember(settings.themeId, settings.customSeedArgb, dark, eink) {
        if (eink) einkColorScheme() else colorSchemeFor(settings.themeId, settings.customSeedArgb, dark)
    }
    CompositionLocalProvider(LocalEinkMode provides eink) {
        MaterialTheme(
            colorScheme = scheme,
            shapes = CareEyesShapes,
            typography = CareEyesTypography,
            content = content,
        )
    }
}
