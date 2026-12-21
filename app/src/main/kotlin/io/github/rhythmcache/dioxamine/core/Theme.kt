package io.github.rhythmcache.dioxamine.core

import android.os.Build
import androidx.annotation.StringRes
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import io.github.rhythmcache.dioxamine.R

enum class AppTheme(@StringRes val labelRes: Int) {
    SYSTEM(R.string.theme_system),
    LIGHT(R.string.theme_light),
    DARK(R.string.theme_dark),
    AMOLED(R.string.theme_amoled)
}

// Neutral grey base with a blue accent. The green palette was replaced in v0.0.28.
val DioxamineDarkColorScheme = darkColorScheme(
    primary = Color(0xFF8AB4F8),
    onPrimary = Color(0xFF062E6F),
    primaryContainer = Color(0xFF1B4A9E),
    onPrimaryContainer = Color(0xFFD3E3FD),
    inversePrimary = Color(0xFF1A73E8),
    secondary = Color(0xFFBDC1CA),
    onSecondary = Color(0xFF2A2D33),
    secondaryContainer = Color(0xFF35383F),
    onSecondaryContainer = Color(0xFFDDE1EA),
    tertiary = Color(0xFF8AB4F8),
    onTertiary = Color(0xFF062E6F),
    tertiaryContainer = Color(0xFF1B4A9E),
    onTertiaryContainer = Color(0xFFD3E3FD),
    background = Color(0xFF121316),
    onBackground = Color(0xFFE3E4E8),
    surface = Color(0xFF121316),
    onSurface = Color(0xFFE3E4E8),
    surfaceVariant = Color(0xFF26272C),
    onSurfaceVariant = Color(0xFFA9ADB5),
    surfaceContainerLowest = Color(0xFF0C0D0F),
    surfaceContainerLow = Color(0xFF1A1B1F),
    surfaceContainer = Color(0xFF1F2024),
    surfaceContainerHigh = Color(0xFF26272C),
    surfaceContainerHighest = Color(0xFF2E3035),
    outline = Color(0xFF8E9199),
    outlineVariant = Color(0xFF3A3C42)
)

val DioxamineLightColorScheme = lightColorScheme(
    primary = Color(0xFF1A73E8),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD3E3FD),
    onPrimaryContainer = Color(0xFF0B3D91),
    inversePrimary = Color(0xFF8AB4F8),
    secondary = Color(0xFF5F6368),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE8EAED),
    onSecondaryContainer = Color(0xFF1F2328),
    tertiary = Color(0xFF1A73E8),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFD3E3FD),
    onTertiaryContainer = Color(0xFF0B3D91),
    background = Color(0xFFF5F6F8),
    onBackground = Color(0xFF1A1C1E),
    surface = Color(0xFFF5F6F8),
    onSurface = Color(0xFF1A1C1E),
    surfaceVariant = Color(0xFFEEF0F3),
    onSurfaceVariant = Color(0xFF7D818A),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFFFFFF),
    surfaceContainer = Color(0xFFF2F3F5),
    surfaceContainerHigh = Color(0xFFECEDF0),
    surfaceContainerHighest = Color(0xFFE6E7EA),
    outline = Color(0xFF7D818A),
    outlineVariant = Color(0xFFE3E5E9)
)

private fun ColorScheme.toAmoledScheme(): ColorScheme = copy(
    background = Color.Black,
    surface = Color.Black,
    surfaceVariant = Color(0xFF202124),
    surfaceContainerLowest = Color.Black,
    surfaceContainerLow = Color(0xFF0B0C0E),
    surfaceContainer = Color(0xFF141518),
    surfaceContainerHigh = Color(0xFF1C1D21),
    surfaceContainerHighest = Color(0xFF242629)
)

val LocalDarkTheme = staticCompositionLocalOf { false }

@Composable
fun DioxamineTheme(
    appTheme: AppTheme = AppTheme.SYSTEM,
    useMonet: Boolean = false,
    content: @Composable () -> Unit
) {
    val darkTheme = when (appTheme) {
        AppTheme.SYSTEM -> isSystemInDarkTheme()
        AppTheme.LIGHT -> false
        AppTheme.DARK, AppTheme.AMOLED -> true
    }

    val context = LocalContext.current
    val baseColorScheme = when {
        useMonet && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> DioxamineDarkColorScheme
        else -> DioxamineLightColorScheme
    }

    val colorScheme = if (appTheme == AppTheme.AMOLED) {
        baseColorScheme.toAmoledScheme()
    } else {
        baseColorScheme
    }

    CompositionLocalProvider(LocalDarkTheme provides darkTheme) {
        MaterialTheme(
            colorScheme = colorScheme,
            content = content
        )
    }
}
