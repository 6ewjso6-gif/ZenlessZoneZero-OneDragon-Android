package com.zzz.onedragon

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 界面排版照三月七小助手，配色换成绝区零的黑黄（主色深黄/亮黄 + 中性底色），
 * 不再用三月七的粉色。
 */
private val LightScheme = lightColorScheme(
    primary = Color(0xFF6E5A00),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFFF3B0),
    onPrimaryContainer = Color(0xFF241A00),
    inversePrimary = Color(0xFFF2E24B),
    secondary = Color(0xFF00696B),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFF9CF1F2),
    onSecondaryContainer = Color(0xFF002020),
    tertiary = Color(0xFF1E7B4B),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFD5F3E0),
    onTertiaryContainer = Color(0xFF0B3A22),
    error = Color(0xFFBA1A1A),
    onError = Color.White,
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    background = Color(0xFFFDFCF8),
    onBackground = Color(0xFF1C1B1A),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF1C1B1A),
    surfaceVariant = Color(0xFFEDE8DC),
    onSurfaceVariant = Color(0xFF514E45),
    surfaceTint = Color(0xFF6E5A00),
    inverseSurface = Color(0xFF32302C),
    inverseOnSurface = Color(0xFFF3F0EA),
    outline = Color(0xFF85816F),
    outlineVariant = Color(0xFFE3DEC8),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFFAF7F0),
    surfaceContainer = Color(0xFFF7F3E9),
    surfaceContainerHigh = Color(0xFFF1EDE2),
    surfaceContainerHighest = Color(0xFFEBE7DC),
)

private val DarkScheme = darkColorScheme(
    primary = Color(0xFFF2E24B),
    onPrimary = Color(0xFF3A3000),
    primaryContainer = Color(0xFF5C4B00),
    onPrimaryContainer = Color(0xFFFFF3B0),
    inversePrimary = Color(0xFF6E5A00),
    secondary = Color(0xFF80D4D5),
    onSecondary = Color(0xFF003737),
    secondaryContainer = Color(0xFF004F50),
    onSecondaryContainer = Color(0xFF9CF1F2),
    tertiary = Color(0xFF7FDBA6),
    onTertiary = Color(0xFF0B3A22),
    tertiaryContainer = Color(0xFF12492D),
    onTertiaryContainer = Color(0xFFC5F2D6),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF121212),
    onBackground = Color(0xFFECE9E3),
    surface = Color(0xFF1C1B18),
    onSurface = Color(0xFFECE9E3),
    surfaceVariant = Color(0xFF2E2C26),
    onSurfaceVariant = Color(0xFFD2CCBC),
    surfaceTint = Color(0xFFF2E24B),
    inverseSurface = Color(0xFFECE9E3),
    inverseOnSurface = Color(0xFF32302C),
    outline = Color(0xFF98927F),
    outlineVariant = Color(0xFF3A382F),
    surfaceContainerLowest = Color(0xFF0D0D0C),
    surfaceContainerLow = Color(0xFF1A1917),
    surfaceContainer = Color(0xFF1F1E1B),
    surfaceContainerHigh = Color(0xFF292824),
    surfaceContainerHighest = Color(0xFF34322E),
)

private val Base = Typography()
private val AppTypography = Typography(
    headlineSmall = Base.headlineSmall.copy(fontWeight = FontWeight.Bold, fontSize = 22.sp, lineHeight = 30.sp),
    titleLarge = Base.titleLarge.copy(fontWeight = FontWeight.Bold, fontSize = 20.sp, lineHeight = 28.sp),
    titleMedium = Base.titleMedium.copy(fontWeight = FontWeight.SemiBold, lineHeight = 24.sp),
    titleSmall = Base.titleSmall.copy(fontWeight = FontWeight.SemiBold),
    bodyLarge = Base.bodyLarge.copy(lineHeight = 26.sp),
    bodyMedium = Base.bodyMedium.copy(lineHeight = 22.sp),
    bodySmall = Base.bodySmall.copy(lineHeight = 18.sp),
    labelLarge = Base.labelLarge.copy(fontWeight = FontWeight.SemiBold),
)

private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun OneDragonTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (androidx.compose.foundation.isSystemInDarkTheme()) DarkScheme else LightScheme,
        typography = AppTypography,
        shapes = AppShapes,
        content = content,
    )
}
