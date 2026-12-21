package com.agustingigena.jumpvoice.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Surface
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.agustingigena.jumpvoice.R

internal val JumpVoiceSans = FontFamily(
    Font(R.font.geist_variable, FontWeight.Normal),
    Font(R.font.geist_variable, FontWeight.Medium),
    Font(R.font.geist_variable, FontWeight.SemiBold),
    Font(R.font.geist_variable, FontWeight.Bold),
)

internal val JumpVoiceMono = FontFamily(
    Font(R.font.geist_mono_variable, FontWeight.Normal),
    Font(R.font.geist_mono_variable, FontWeight.Medium),
    Font(R.font.geist_mono_variable, FontWeight.SemiBold),
    Font(R.font.geist_mono_variable, FontWeight.Bold),
)

private val JumpVoiceTypography = Typography(
    displayLarge = TextStyle(
        fontFamily = JumpVoiceSans,
        fontWeight = FontWeight.Bold,
        fontSize = 48.sp,
        lineHeight = 52.sp,
        letterSpacing = (-1.6).sp,
    ),
    displayMedium = TextStyle(
        fontFamily = JumpVoiceSans,
        fontWeight = FontWeight.Bold,
        fontSize = 38.sp,
        lineHeight = 42.sp,
        letterSpacing = (-1.0).sp,
    ),
    displaySmall = TextStyle(
        fontFamily = JumpVoiceSans,
        fontWeight = FontWeight.Bold,
        fontSize = 32.sp,
        lineHeight = 36.sp,
        letterSpacing = (-0.8).sp,
    ),
    headlineLarge = TextStyle(
        fontFamily = JumpVoiceSans,
        fontWeight = FontWeight.SemiBold,
        fontSize = 34.sp,
        lineHeight = 38.sp,
        letterSpacing = (-0.8).sp,
    ),
    headlineMedium = TextStyle(
        fontFamily = JumpVoiceSans,
        fontWeight = FontWeight.SemiBold,
        fontSize = 29.sp,
        lineHeight = 33.sp,
        letterSpacing = (-0.6).sp,
    ),
    headlineSmall = TextStyle(
        fontFamily = JumpVoiceSans,
        fontWeight = FontWeight.SemiBold,
        fontSize = 24.sp,
        lineHeight = 29.sp,
        letterSpacing = (-0.4).sp,
    ),
    titleLarge = TextStyle(
        fontFamily = JumpVoiceSans,
        fontWeight = FontWeight.SemiBold,
        fontSize = 21.sp,
        lineHeight = 27.sp,
        letterSpacing = (-0.3).sp,
    ),
    titleMedium = TextStyle(
        fontFamily = JumpVoiceSans,
        fontWeight = FontWeight.SemiBold,
        fontSize = 17.sp,
        lineHeight = 23.sp,
        letterSpacing = (-0.1).sp,
    ),
    titleSmall = TextStyle(
        fontFamily = JumpVoiceSans,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 20.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = JumpVoiceSans,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 24.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = JumpVoiceSans,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = JumpVoiceSans,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 18.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = JumpVoiceSans,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 18.sp,
        letterSpacing = 0.2.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = JumpVoiceMono,
        fontWeight = FontWeight.Medium,
        fontSize = 11.5.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.6.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = JumpVoiceMono,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 15.sp,
        letterSpacing = 0.4.sp,
    ),
)

private val JumpVoiceShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFF84FCC),
    onPrimary = Color(0xFF1A0012),
    primaryContainer = Color(0xFF4A123D),
    onPrimaryContainer = Color(0xFFFFD7F3),
    secondary = Color(0xFF00DBE4),
    onSecondary = Color(0xFF001416),
    secondaryContainer = Color(0xFF0C3A3E),
    onSecondaryContainer = Color(0xFFC4FBFF),
    tertiary = Color(0xFF9B6BFF),
    onTertiary = Color(0xFF0C0030),
    tertiaryContainer = Color(0xFF2E1C66),
    onTertiaryContainer = Color(0xFFE5DBFF),
    background = Color(0xFF08090B),
    onBackground = Color(0xFFF7F7F8),
    surface = Color(0xFF0A0A0C),
    onSurface = Color(0xFFF7F7F8),
    surfaceVariant = Color(0xFF121218),
    onSurfaceVariant = Color(0xFFA6A6B2),
    surfaceContainerLowest = Color(0xFF050506),
    surfaceContainerLow = Color(0xFF0A0A0C),
    surfaceContainer = Color(0xFF0E0E12),
    surfaceContainerHigh = Color(0xFF121217),
    surfaceContainerHighest = Color(0xFF15151B),
    outline = Color(0xFF3A3A46),
    outlineVariant = Color(0xFF24242D),
    inverseSurface = Color(0xFFF7F7F8),
    inverseOnSurface = Color(0xFF111114),
    inversePrimary = Color(0xFF9C1278),
    error = Color(0xFFFF6B6B),
    onError = Color(0xFF2B0000),
    errorContainer = Color(0xFF4A0E0E),
    onErrorContainer = Color(0xFFFFDAD6),
)

@Composable
fun JumpVoiceTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DarkColors,
        typography = JumpVoiceTypography,
        shapes = JumpVoiceShapes,
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
            contentColor = MaterialTheme.colorScheme.onBackground,
            content = content,
        )
    }
}
