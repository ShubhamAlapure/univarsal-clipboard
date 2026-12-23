package com.universalsync.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.universalsync.app.data.ThemePreference

object USColors {
    val DarkBg = Color(0xFF111318)
    val DarkSurface = Color(0xFF1B1E25)
    val DarkElevated = Color(0xFF242833)
    val DarkTextPrimary = Color(0xFFF5F6F8)
    val DarkTextSecondary = Color(0xFFA0A6B2)

    val LightBg = Color(0xFFF6F7F9)
    val LightSurface = Color(0xFFFFFFFF)
    val LightElevated = Color(0xFFEEF0F4)
    val LightTextPrimary = Color(0xFF191B20)
    val LightTextSecondary = Color(0xFF777E8B)

    val Accent = Color(0xFF6366F1)
    val AccentSoft = Color(0x246366F1)
    val Success = Color(0xFF22C55E)
    val Warning = Color(0xFFF59E0B)
    val Danger = Color(0xFFEF4444)
}

private val DarkPalette = darkColorScheme(
    primary = USColors.Accent,
    onPrimary = Color.White,
    secondary = Color(0xFF818CF8),
    background = USColors.DarkBg,
    onBackground = USColors.DarkTextPrimary,
    surface = USColors.DarkSurface,
    onSurface = USColors.DarkTextPrimary,
    surfaceVariant = USColors.DarkElevated,
    onSurfaceVariant = USColors.DarkTextSecondary,
    error = USColors.Danger,
)

private val LightPalette = lightColorScheme(
    primary = USColors.Accent,
    onPrimary = Color.White,
    secondary = Color(0xFF4F46E5),
    background = USColors.LightBg,
    onBackground = USColors.LightTextPrimary,
    surface = USColors.LightSurface,
    onSurface = USColors.LightTextPrimary,
    surfaceVariant = USColors.LightElevated,
    onSurfaceVariant = USColors.LightTextSecondary,
    error = USColors.Danger,
)

@Composable
fun UniversalSyncTheme(
    preference: ThemePreference = ThemePreference.SYSTEM,
    content: @Composable () -> Unit,
) {
    val isDark = when (preference) {
        ThemePreference.DARK -> true
        ThemePreference.LIGHT -> false
        ThemePreference.SYSTEM -> isSystemInDarkTheme()
    }
    MaterialTheme(
        colorScheme = if (isDark) DarkPalette else LightPalette,
        content = content,
    )
}
