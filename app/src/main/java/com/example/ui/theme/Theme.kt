package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val FlyboxDarkColorScheme = darkColorScheme(
    primary = OrangePrimary,
    onPrimary = Color(0xFF1A0D00),
    primaryContainer = OrangeGlowContainer,
    onPrimaryContainer = OrangeBright,
    secondary = SignalTeal,
    onSecondary = Color(0xFF00201C),
    secondaryContainer = SignalTealContainer,
    onSecondaryContainer = SignalTeal,
    tertiary = SuccessGreen,
    onTertiary = Color(0xFF00210D),
    tertiaryContainer = SuccessGreenContainer,
    onTertiaryContainer = SuccessGreen,
    error = DangerCoral,
    onError = Color(0xFF2B0005),
    errorContainer = DangerCoralContainer,
    onErrorContainer = DangerCoral,
    background = ObsidianBg,
    onBackground = TextPrimary,
    surface = CarbonSurface,
    onSurface = TextPrimary,
    surfaceVariant = ElevatedSlate,
    onSurfaceVariant = TextSecondary,
    surfaceContainerLowest = ObsidianBg,
    surfaceContainerLow = Color(0xFF111318),
    surfaceContainer = CarbonSurface,
    surfaceContainerHigh = ElevatedSlate,
    surfaceContainerHighest = HighestSlate,
    outline = SubtleBorder,
    outlineVariant = Color(0xFF1F242E)
)

private val FlyboxShapes = Shapes(
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(30.dp)
)

@Composable
fun FlyboxRouterTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = FlyboxDarkColorScheme,
        typography = AppTypography,
        shapes = FlyboxShapes,
        content = content
    )
}
