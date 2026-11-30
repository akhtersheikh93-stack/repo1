package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val SankalpLightColorScheme = lightColorScheme(
    primary = InkIndigo,
    onPrimary = WarmIvory,
    primaryContainer = IndigoContainer,
    onPrimaryContainer = OnIndigoContainer,
    secondary = SaffronTerracotta,
    onSecondary = WarmIvory,
    secondaryContainer = SaffronContainer,
    onSecondaryContainer = OnSaffronContainer,
    tertiary = SageEmerald,
    onTertiary = WarmIvory,
    tertiaryContainer = SageContainer,
    onTertiaryContainer = OnSageContainer,
    background = AlabasterPaper,
    onBackground = InkCharcoal,
    surface = WarmIvory,
    onSurface = InkCharcoal,
    surfaceVariant = ParchmentTone,
    onSurfaceVariant = MutedSlate,
    surfaceContainerLowest = WarmIvory,
    surfaceContainerLow = AlabasterPaper,
    surfaceContainer = ParchmentTone,
    surfaceContainerHigh = ParchmentElevated,
    outline = HairlineRule,
    outlineVariant = Color(0xFFE5DFD3),
    error = AlertCrimson,
    onError = WarmIvory,
    errorContainer = AlertCrimsonContainer,
    onErrorContainer = OnAlertCrimsonContainer
)

private val SankalpDarkColorScheme = darkColorScheme(
    primary = DarkIndigoPrimary,
    onPrimary = DarkOnIndigoPrimary,
    primaryContainer = DarkIndigoContainer,
    onPrimaryContainer = DarkInkText,
    secondary = DarkSaffron,
    onSecondary = Color(0xFF291102),
    secondaryContainer = DarkSaffronContainer,
    onSecondaryContainer = Color(0xFFFFDFC2),
    tertiary = DarkSage,
    onTertiary = Color(0xFF042215),
    tertiaryContainer = DarkSageContainer,
    onTertiaryContainer = Color(0xFFD1FAE5),
    background = DarkSlateBg,
    onBackground = DarkInkText,
    surface = DarkSurface,
    onSurface = DarkInkText,
    surfaceVariant = DarkSurfaceHigh,
    onSurfaceVariant = DarkMutedText,
    surfaceContainerLowest = DarkSlateBg,
    surfaceContainerLow = DarkSurface,
    surfaceContainer = DarkSurfaceHigh,
    surfaceContainerHigh = Color(0xFF263854),
    outline = DarkHairline,
    outlineVariant = Color(0xFF25344D),
    error = DarkError,
    onError = Color(0xFF450A0A),
    errorContainer = DarkErrorContainer,
    onErrorContainer = Color(0xFFFEE2E2)
)

val SankalpShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun SankalpTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) SankalpDarkColorScheme else SankalpLightColorScheme

    MaterialTheme(
        colorScheme = colorScheme,
        typography = SankalpTypography,
        shapes = SankalpShapes,
        content = content
    )
}
