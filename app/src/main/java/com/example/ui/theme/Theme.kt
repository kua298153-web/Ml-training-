package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

@Immutable
data class ClinicalStatusColors(
    val completedFg: Color,
    val completedBg: Color,
    val pausedFg: Color,
    val pausedBg: Color,
    val failedFg: Color,
    val failedBg: Color,
    val runningFg: Color,
    val runningBg: Color
)

private val LightStatusColors = ClinicalStatusColors(
    completedFg = StatusCompletedLight,
    completedBg = StatusCompletedBgLight,
    pausedFg = StatusPausedLight,
    pausedBg = StatusPausedBgLight,
    failedFg = StatusFailedLight,
    failedBg = StatusFailedBgLight,
    runningFg = ClinicalBlue,
    runningBg = ClinicalBlueContainer
)

private val DarkStatusColors = ClinicalStatusColors(
    completedFg = StatusCompletedDark,
    completedBg = StatusCompletedBgDark,
    pausedFg = StatusPausedDark,
    pausedBg = StatusPausedBgDark,
    failedFg = StatusFailedDark,
    failedBg = StatusFailedBgDark,
    runningFg = DarkPrimary,
    runningBg = DarkPrimaryContainer
)

val LocalStatusColors = staticCompositionLocalOf { LightStatusColors }

private val LightColorScheme = lightColorScheme(
    primary = ClinicalBlue,
    onPrimary = Color.White,
    primaryContainer = ClinicalBlueContainer,
    onPrimaryContainer = OnClinicalBlueContainer,
    secondary = OncologyCoral,
    onSecondary = Color.White,
    secondaryContainer = OncologyCoralContainer,
    onSecondaryContainer = OnOncologyCoralContainer,
    tertiary = PrecisionTeal,
    onTertiary = Color.White,
    tertiaryContainer = PrecisionTealContainer,
    onTertiaryContainer = OnPrecisionTealContainer,
    background = ClinicalBackground,
    onBackground = ClinicalOnSurface,
    surface = ClinicalSurface,
    onSurface = ClinicalOnSurface,
    surfaceVariant = ClinicalSurfaceVariant,
    onSurfaceVariant = ClinicalOnSurfaceVariant,
    outline = ClinicalOutline,
    outlineVariant = ClinicalOutlineVariant,
    error = StatusFailedLight,
    errorContainer = StatusFailedBgLight
)

private val DarkColorScheme = darkColorScheme(
    primary = DarkPrimary,
    onPrimary = DarkOnPrimary,
    primaryContainer = DarkPrimaryContainer,
    onPrimaryContainer = DarkOnPrimaryContainer,
    secondary = DarkSecondary,
    onSecondary = DarkOnSecondary,
    secondaryContainer = DarkSecondaryContainer,
    onSecondaryContainer = DarkOnSecondaryContainer,
    tertiary = DarkTertiary,
    onTertiary = DarkOnTertiary,
    tertiaryContainer = DarkTertiaryContainer,
    onTertiaryContainer = DarkOnTertiaryContainer,
    background = DarkBackground,
    onBackground = DarkOnSurface,
    surface = DarkSurface,
    onSurface = DarkOnSurface,
    surfaceVariant = DarkSurfaceVariant,
    onSurfaceVariant = DarkOnSurfaceVariant,
    outline = DarkOutline,
    outlineVariant = DarkOutlineVariant,
    error = StatusFailedDark,
    errorContainer = StatusFailedBgDark
)

val NovartisShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(24.dp)
)

@Composable
fun NovartisMLTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme
    val statusColors = if (darkTheme) DarkStatusColors else LightStatusColors

    CompositionLocalProvider(LocalStatusColors provides statusColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = NovartisTypography,
            shapes = NovartisShapes,
            content = content
        )
    }
}
