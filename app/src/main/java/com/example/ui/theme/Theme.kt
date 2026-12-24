package com.example.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext

private val DarkColorScheme = darkColorScheme(
    primary = BingrCrimsonBright,
    onPrimary = BingrPaper,
    primaryContainer = BingrCrimsonContainerDark,
    onPrimaryContainer = BingrPaper,
    secondary = BingrMist,
    onSecondary = BingrObsidian,
    secondaryContainer = BingrGraphite,
    onSecondaryContainer = BingrPaper,
    background = BingrObsidian,
    onBackground = BingrPaper,
    surface = BingrCharcoal,
    onSurface = BingrPaper,
    surfaceVariant = BingrGraphite,
    onSurfaceVariant = BingrMist,
    outline = BingrSlate,
    outlineVariant = BingrGraphite,
)

private val LightColorScheme = lightColorScheme(
    primary = BingrCrimson,
    onPrimary = BingrPaper,
    primaryContainer = BingrCrimsonContainerLight,
    onPrimaryContainer = BingrInk,
    secondary = BingrInkMuted,
    onSecondary = BingrPaper,
    secondaryContainer = BingrCloud,
    onSecondaryContainer = BingrInk,
    background = BingrPaper,
    onBackground = BingrInk,
    surface = BingrAlabaster,
    onSurface = BingrInk,
    surfaceVariant = BingrCloud,
    onSurfaceVariant = BingrInkMuted,
    outline = BingrSlate,
    outlineVariant = BingrCloud,
)

@Composable
fun BingrTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> DarkColorScheme
        else -> LightColorScheme
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        content = content,
    )
}
