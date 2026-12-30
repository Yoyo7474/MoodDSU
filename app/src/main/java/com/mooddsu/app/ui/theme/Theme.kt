package com.mooddsu.app.ui.theme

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
    primary = SlateCyanPrimaryDark,
    onPrimary = SlateCyanOnPrimaryDark,
    primaryContainer = SlateCyanContainerDark,
    onPrimaryContainer = SlateCyanOnContainerDark,
    secondary = SlateSecondaryDark,
    tertiary = SlateTertiaryDark,
    background = SlateBgDark,
    surface = SlateSurfaceDark,
    surfaceVariant = SlateSurfaceVariantDark,
    error = DangerRed,
)

private val LightColorScheme = lightColorScheme(
    primary = SlateCyanPrimaryLight,
    onPrimary = SlateCyanOnPrimaryLight,
    primaryContainer = SlateCyanContainerLight,
    onPrimaryContainer = SlateCyanOnContainerLight,
    secondary = SlateSecondaryLight,
    tertiary = SlateTertiaryLight,
    background = SlateBgLight,
    surface = SlateSurfaceLight,
    surfaceVariant = SlateSurfaceVariantLight,
    error = DangerRed,
)

@Composable
fun MoodDsuTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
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
        typography = MoodDsuTypography,
        content = content,
    )
}
