package com.mar.miwidget.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val lightScheme = lightColorScheme(
    primary = Color(0xFF1A73E8),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD7E7FF),
    onPrimaryContainer = Color(0xFF0B356C),
    inversePrimary = Color(0xFF8AB4F8),
    secondary = Color(0xFF405C85),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE2ECFD),
    onSecondaryContainer = Color(0xFF203B61),
    tertiary = Color(0xFF306278),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFCDEDFB),
    onTertiaryContainer = Color(0xFF153E50),
    error = Color(0xFFD93025),
    onError = Color.White,
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF720F0A),
    background = Color(0xFFF9FAFF),
    onBackground = Color(0xFF1C1C1E),
    surface = Color.White,
    onSurface = Color(0xFF1C1C1E),
    surfaceVariant = Color(0xFFE1E7F1),
    onSurfaceVariant = Color(0xFF414854),
    surfaceTint = Color(0xFF1A73E8),
    surfaceBright = Color.White,
    surfaceDim = Color(0xFFD9DFE9),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF7F9FD),
    surfaceContainer = Color(0xFFF1F3F8),
    surfaceContainerHigh = Color(0xFFE9EDF5),
    surfaceContainerHighest = Color(0xFFE1E7F1),
    inverseSurface = Color(0xFF2E3035),
    inverseOnSurface = Color(0xFFF2F2F7),
    outline = Color(0xFF6E6E73),
    outlineVariant = Color(0xFFC3CBD9),
)

private val darkScheme = darkColorScheme(
    primary = Color(0xFF8AB4F8),
    onPrimary = Color(0xFF123461),
    primaryContainer = Color(0xFF234779),
    onPrimaryContainer = Color(0xFFD7E7FF),
    inversePrimary = Color(0xFF1A73E8),
    secondary = Color(0xFFA9C5F0),
    onSecondary = Color(0xFF213A5F),
    secondaryContainer = Color(0xFF2D405D),
    onSecondaryContainer = Color(0xFFDCE9FF),
    tertiary = Color(0xFF95CDDF),
    onTertiary = Color(0xFF143846),
    tertiaryContainer = Color(0xFF224D5E),
    onTertiaryContainer = Color(0xFFCDEDFB),
    error = Color(0xFFFF6B60),
    onError = Color(0xFF450A06),
    errorContainer = Color(0xFF79251D),
    onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF1C1C1E),
    onBackground = Color(0xFFF2F2F7),
    surface = Color(0xFF1C1C1E),
    onSurface = Color(0xFFF2F2F7),
    surfaceVariant = Color(0xFF383D4A),
    onSurfaceVariant = Color(0xFFC3CBD9),
    surfaceTint = Color(0xFF8AB4F8),
    surfaceBright = Color(0xFF393D49),
    surfaceDim = Color(0xFF1C1C1E),
    surfaceContainerLowest = Color(0xFF14151A),
    surfaceContainerLow = Color(0xFF20222A),
    surfaceContainer = Color(0xFF262A34),
    surfaceContainerHigh = Color(0xFF2D313C),
    surfaceContainerHighest = Color(0xFF383D4A),
    inverseSurface = Color(0xFFE3E7EF),
    inverseOnSurface = Color(0xFF2E3035),
    outline = Color(0xFF9A9AA0),
    outlineVariant = Color(0xFF454D5B),
)

@Composable
internal fun MiwidgetTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) darkScheme else lightScheme, content = content)
}
