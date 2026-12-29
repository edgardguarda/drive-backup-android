package com.seuapp.backup.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.seuapp.backup.R

/** Petróleo é o que está guardado; tangerina é só o que está em movimento. */
object Brand {
    val Petrol = Color(0xFF0E3A47)
    val Tangerine = Color(0xFFFF8A4C)
}

private val Light = lightColorScheme(
    primary = Color(0xFF14566A), onPrimary = Color.White,
    primaryContainer = Color(0xFFD3E8EE), onPrimaryContainer = Brand.Petrol,
    secondary = Color(0xFF45616B), onSecondary = Color.White,
    secondaryContainer = Color(0xFFD3E8EE), onSecondaryContainer = Brand.Petrol,
    tertiary = Color(0xFFB4481A), onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFE1D1), onTertiaryContainer = Color(0xFF5A1F05),
    background = Color(0xFFF5F9FA), onBackground = Color(0xFF0D2830),
    surface = Color(0xFFF5F9FA), onSurface = Color(0xFF0D2830),
    surfaceVariant = Color(0xFFDCE7EB), onSurfaceVariant = Color(0xFF48606A),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color.White, surfaceContainer = Color(0xFFEAF1F4),
    surfaceContainerHigh = Color(0xFFE2ECEF), surfaceContainerHighest = Color(0xFFDCE7EB),
    outline = Color(0xFF718A94), outlineVariant = Color(0xFFCBD9DE),
    error = Color(0xFFB3261E), errorContainer = Color(0xFFFBE3E1), onErrorContainer = Color(0xFF5C100B)
)

private val Dark = darkColorScheme(
    primary = Color(0xFF8CCBDD), onPrimary = Color(0xFF04303D),
    primaryContainer = Color(0xFF1B4C5B), onPrimaryContainer = Color(0xFFD3E8EE),
    secondary = Color(0xFFABC4CD), onSecondary = Color(0xFF16323B),
    secondaryContainer = Color(0xFF1F4654), onSecondaryContainer = Color(0xFFD3E8EE),
    tertiary = Color(0xFFFFB491), onTertiary = Color(0xFF55200A),
    tertiaryContainer = Color(0xFF6B2D11), onTertiaryContainer = Color(0xFFFFE1D1),
    background = Color(0xFF0A1C22), onBackground = Color(0xFFDDE9ED),
    surface = Color(0xFF0A1C22), onSurface = Color(0xFFDDE9ED),
    surfaceVariant = Color(0xFF28414A), onSurfaceVariant = Color(0xFFA9BFC7),
    surfaceContainerLowest = Color(0xFF07161B), surfaceContainerLow = Color(0xFF112830), surfaceContainer = Color(0xFF132C35),
    surfaceContainerHigh = Color(0xFF1B3640), surfaceContainerHighest = Color(0xFF25414B),
    outline = Color(0xFF7E969F), outlineVariant = Color(0xFF2D4751),
    error = Color(0xFFFFB4AB), errorContainer = Color(0xFF6E1B16), onErrorContainer = Color(0xFFFFDAD6)
)

@OptIn(ExperimentalTextApi::class)
private fun lexend(weight: FontWeight) =
    Font(R.font.lexend, weight, variationSettings = FontVariation.Settings(FontVariation.weight(weight.weight)))

/** Lexend foi desenhada para leitura fácil, e o "G" redondo conversa com o logotipo. */
val Lexend = FontFamily(lexend(FontWeight.Light), lexend(FontWeight.Normal), lexend(FontWeight.Medium), lexend(FontWeight.SemiBold))

private fun style(size: Int, line: Int, weight: FontWeight = FontWeight.Normal, spacing: Double = 0.0) =
    TextStyle(fontFamily = Lexend, fontSize = size.sp, lineHeight = line.sp, fontWeight = weight, letterSpacing = spacing.sp)

private val Type = Typography(
    displayMedium = style(44, 48, FontWeight.SemiBold, -1.0),
    headlineMedium = style(26, 32, FontWeight.SemiBold, -0.4),
    headlineSmall = style(21, 28, FontWeight.SemiBold, -0.2),
    titleLarge = style(19, 26, FontWeight.Medium),
    titleMedium = style(16, 22, FontWeight.Medium),
    titleSmall = style(14, 20, FontWeight.Medium),
    bodyLarge = style(16, 24), bodyMedium = style(14, 21), bodySmall = style(13, 18),
    labelLarge = style(15, 20, FontWeight.Medium), labelMedium = style(12, 16, FontWeight.Medium), labelSmall = style(11, 16, FontWeight.Medium)
)

@Composable
fun GGdriveTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) Dark else Light,
        typography = Type,
        shapes = Shapes(small = RoundedCornerShape(8.dp), medium = RoundedCornerShape(14.dp), large = RoundedCornerShape(22.dp)),
        content = content
    )
}
