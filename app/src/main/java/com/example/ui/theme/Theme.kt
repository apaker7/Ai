package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val ColorOutlineSubtle = androidx.compose.ui.graphics.Color(0xFFE5F3EC)

private val NadiLightColorScheme = lightColorScheme(
    primary = NadiEmerald,
    onPrimary = NadiWhite,
    primaryContainer = NadiMintContainer,
    onPrimaryContainer = NadiForestInk,
    secondary = NadiEmeraldDark,
    onSecondary = NadiWhite,
    secondaryContainer = NadiMintSurface,
    onSecondaryContainer = NadiForestInk,
    tertiary = NadiEmeraldBright,
    onTertiary = NadiWhite,
    tertiaryContainer = NadiMintContainer,
    onTertiaryContainer = NadiForestInk,
    background = NadiWhite,
    onBackground = NadiForestInk,
    surface = NadiWhite,
    onSurface = NadiForestInk,
    surfaceVariant = NadiSnow,
    onSurfaceVariant = NadiMutedInk,
    surfaceContainerLowest = NadiWhite,
    surfaceContainerLow = NadiSnow,
    surfaceContainer = NadiMintSurface,
    surfaceContainerHigh = NadiMintContainer,
    surfaceContainerHighest = NadiMintBorder,
    outline = NadiMintBorder,
    outlineVariant = ColorOutlineSubtle,
    error = NadiError,
    onError = NadiWhite,
    errorContainer = NadiErrorContainer,
    onErrorContainer = NadiOnErrorContainer
)

private val NadiDarkColorScheme = darkColorScheme(
    primary = NadiEmeraldSoft,
    onPrimary = NadiForestInk,
    primaryContainer = NadiDarkSurfaceHigh,
    onPrimaryContainer = NadiDarkInk,
    secondary = NadiEmeraldBright,
    onSecondary = NadiForestInk,
    secondaryContainer = NadiDarkSurface,
    onSecondaryContainer = NadiDarkInk,
    background = NadiDarkBg,
    onBackground = NadiDarkInk,
    surface = NadiDarkBg,
    onSurface = NadiDarkInk,
    surfaceVariant = NadiDarkSurface,
    onSurfaceVariant = NadiDarkMuted,
    surfaceContainerLowest = NadiDarkBg,
    surfaceContainerLow = NadiDarkSurface,
    surfaceContainer = NadiDarkSurface,
    surfaceContainerHigh = NadiDarkSurfaceHigh,
    surfaceContainerHighest = NadiDarkBorder,
    outline = NadiDarkBorder,
    outlineVariant = NadiDarkSurfaceHigh,
    error = NadiError,
    onError = NadiWhite
)

val NadiShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun NadiAiTheme(
    darkTheme: Boolean = false,
    content: @Composable () -> Unit
) {
    // Default explicitly to the requested clean Light Green & White Nadi theme unless toggled dark.
    val colorScheme = if (darkTheme) NadiDarkColorScheme else NadiLightColorScheme

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        shapes = NadiShapes,
        content = content
    )
}
