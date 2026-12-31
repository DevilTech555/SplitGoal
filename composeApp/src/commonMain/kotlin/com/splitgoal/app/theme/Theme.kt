package com.splitgoal.app.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/**
 * The app's colour.
 *
 * M3's tonal palette is built from a single seed, so what follows is one hue and two
 * surface tones rather than twenty-one `Color(...)` literals per scheme. The seed is a
 * green: points, streaks and the calendar's PERFECT ring all read as progress, and a
 * progress colour that is also the brand colour is one fewer thing to keep in the head.
 *
 * [Perfect] is spelled out separately because it is a *meaning*, not a decoration —
 * REQ-005's PERFECT day and the streak flame are the same green, and if the calendar
 * cell and the streak header are to agree then neither may pick its own.
 */
internal val SeedGreen = Color(0xFF2E7D5B)
internal val SeedAmber = Color(0xFFE0A02E)
internal val SeedRed = Color(0xFFB3453C)

/** REQ-005. PERFECT and nothing else. */
internal val Perfect = Color(0xFF2E9E6F)
/** REQ-005. PARTIAL — one of two in a duo, or a couple of a template's tasks. */
internal val Partial = SeedAmber
/** REQ-005. A past day with nothing checked. */
internal val Missed = SeedRed
/** REQ-005. Nothing was scheduled, which is *not* a miss. */
internal val Nothing = Color(0xFF9AA5A0)

internal fun lightScheme(): ColorScheme = lightColorScheme(
    primary = SeedGreen,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFC8EBD8),
    onPrimaryContainer = Color(0xFF0A2E1E),
    secondary = Color(0xFF4C6357),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFCFE6D8),
    onSecondaryContainer = Color(0xFF0B1F16),
    tertiary = SeedAmber,
    onTertiary = Color(0xFF2A1D00),
    background = Color(0xFFFAFCFA),
    onBackground = Color(0xFF191C1A),
    surface = Color(0xFFFAFCFA),
    onSurface = Color(0xFF191C1A),
    surfaceVariant = Color(0xFFDDE5E0),
    onSurfaceVariant = Color(0xFF414945),
    outline = Color(0xFF717975),
    error = SeedRed,
    onError = Color.White,
)

internal fun darkScheme(): ColorScheme = darkColorScheme(
    primary = Color(0xFF93D5B2),
    onPrimary = Color(0xFF003923),
    primaryContainer = Color(0xFF14503A),
    onPrimaryContainer = Color(0xFFC8EBD8),
    secondary = Color(0xFFB3CABB),
    onSecondary = Color(0xFF1E342A),
    secondaryContainer = Color(0xFF354B3F),
    onSecondaryContainer = Color(0xFFCFE6D8),
    tertiary = Color(0xFFF3C463),
    onTertiary = Color(0xFF3E2C00),
    background = Color(0xFF101413),
    onBackground = Color(0xFFE1E3DF),
    surface = Color(0xFF101413),
    onSurface = Color(0xFFE1E3DF),
    surfaceVariant = Color(0xFF414945),
    onSurfaceVariant = Color(0xFFC0C9C4),
    outline = Color(0xFF8B938F),
    error = Color(0xFFEB8C81),
    onError = Color(0xFF49010A),
)

/**
 * [darkTheme] is a parameter and not read from the platform.
 *
 * `isSystemInDarkTheme()` is the default because it is the right default on both
 * platforms, but taking it as an argument is what lets a `commonTest` or a preview
 * compose the app without a window, a `Configuration` or a `UITraitCollection`.
 */
@Composable
fun SplitGoalTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) darkScheme() else lightScheme(),
        content = content,
    )
}

/** The four states of [com.splitgoal.shared.domain.DayStatus], as the grid draws them. */
internal fun Color.forDayStatus(status: com.splitgoal.shared.domain.DayStatus): Color = dayColor(status)

/** Colour for a calendar cell or legend chip representing [status]. */
internal fun dayColor(status: com.splitgoal.shared.domain.DayStatus): Color = when (status) {
    com.splitgoal.shared.domain.DayStatus.PERFECT -> Perfect
    com.splitgoal.shared.domain.DayStatus.PARTIAL -> Partial
    com.splitgoal.shared.domain.DayStatus.MISSED -> Missed
    com.splitgoal.shared.domain.DayStatus.NONE -> Nothing
}