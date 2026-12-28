package com.seuapp.backup.ui

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

private val Light = lightColorScheme(
    primary = Color(0xFF0B5C56), onPrimary = Color.White,
    primaryContainer = Color(0xFFCDE9E4), onPrimaryContainer = Color(0xFF00201D),
    secondaryContainer = Color(0xFFA9CFC9), background = Color(0xFFF7FAF9), surface = Color(0xFFF7FAF9),
    surfaceContainerHighest = Color(0xFFE4EBE9), onSurfaceVariant = Color(0xFF45514F)
)
private val Dark = darkColorScheme(
    primary = Color(0xFF8AD3CA), onPrimary = Color(0xFF003733),
    primaryContainer = Color(0xFF124F49), onPrimaryContainer = Color(0xFFCDE9E4),
    secondaryContainer = Color(0xFF33645E), background = Color(0xFF101514), surface = Color(0xFF101514),
    surfaceContainerHighest = Color(0xFF27302E), onSurfaceVariant = Color(0xFFBCC9C6)
)

/** Usa as cores do papel de parede no Android 12 ou mais novo. */
@Composable
fun DriveBackupTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val colors = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> Dark
        else -> Light
    }
    MaterialTheme(colorScheme = colors, content = content)
}
