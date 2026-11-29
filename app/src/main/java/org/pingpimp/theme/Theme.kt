package org.pingpimp.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import org.pingpimp.tweaks.ThemeMode

private val Light = lightColorScheme(
    primary = Color(0xFF00629D), onPrimary = Color.White,
    primaryContainer = Color(0xFFCFE5FF), onPrimaryContainer = Color(0xFF001D33),
    secondary = Color(0xFF526070), secondaryContainer = Color(0xFFD5E4F7), onSecondaryContainer = Color(0xFF0E1D2A),
    tertiary = Color(0xFF68587A), tertiaryContainer = Color(0xFFEFDBFF), onTertiaryContainer = Color(0xFF231533),
)

private val Dark = darkColorScheme(
    primary = Color(0xFF9ACBFF), onPrimary = Color(0xFF003354),
    primaryContainer = Color(0xFF004A77), onPrimaryContainer = Color(0xFFCFE5FF),
    secondary = Color(0xFFB9C8DA), secondaryContainer = Color(0xFF3A4857), onSecondaryContainer = Color(0xFFD5E4F7),
    tertiary = Color(0xFFD3BFE6), tertiaryContainer = Color(0xFF4F3F61), onTertiaryContainer = Color(0xFFEFDBFF),
)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun PingPimpTheme(mode: ThemeMode, dynamicColor: Boolean, content: @Composable () -> Unit) {
    val dark = when (mode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val context = LocalContext.current
    val scheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= 31 ->
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> Dark
        else -> Light
    }
    MaterialExpressiveTheme(colorScheme = scheme, motionScheme = MotionScheme.expressive(), content = content)
}
