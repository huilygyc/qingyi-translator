package com.anilingo.translator.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val CleanLightColorScheme = lightColorScheme(
    primary = QingYiBlue,
    onPrimary = Color.White,
    primaryContainer = QingYiBlueSoft,
    onPrimaryContainer = QingYiBlueDark,
    secondary = QingYiInkBody,
    onSecondary = Color.White,
    secondaryContainer = QingYiSurfaceSubtle,
    onSecondaryContainer = QingYiInkPrimary,
    background = QingYiCanvas,
    onBackground = QingYiInkPrimary,
    surface = QingYiSurface,
    onSurface = QingYiInkPrimary,
    surfaceVariant = Color(0xFFF1F5F9),
    onSurfaceVariant = QingYiInkMuted,
    outline = QingYiBorderStrong,
    outlineVariant = QingYiBorder,
)

@Composable
fun AniLingoTheme(
    darkTheme: Boolean = false,
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = CleanLightColorScheme,
        typography = Typography,
        content = content
    )
}
