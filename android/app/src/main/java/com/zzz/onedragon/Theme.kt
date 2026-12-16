package com.zzz.onedragon

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** 跟随三月七小助手的粉色主题。 */
private val LightScheme = lightColorScheme(
    primary = Color(0xFFC93A76),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFFD9E7),
    onPrimaryContainer = Color(0xFF3E0424),
    secondary = Color(0xFF2E6BC2),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFD9E6FF),
    onSecondaryContainer = Color(0xFF052049),
    tertiary = Color(0xFF7A5B00),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFE9A8),
    onTertiaryContainer = Color(0xFF261A00),
    error = Color(0xFFBA1A1A),
    onError = Color.White,
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    background = Color(0xFFFFF8FA),
    onBackground = Color(0xFF221A1E),
    surface = Color(0xFFFFF8FA),
    onSurface = Color(0xFF221A1E),
    surfaceVariant = Color(0xFFF6E1E8),
    onSurfaceVariant = Color(0xFF5A474F),
    outline = Color(0xFF8A747D),
    outlineVariant = Color(0xFFEFD9E0),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFFFF1F5),
    surfaceContainer = Color(0xFFFCEBF0),
    surfaceContainerHigh = Color(0xFFF8E4EA),
    surfaceContainerHighest = Color(0xFFF2DEE4),
)

private val DarkScheme = darkColorScheme(
    primary = Color(0xFFFFB0CE),
    onPrimary = Color(0xFF5C1138),
    primaryContainer = Color(0xFF7B2850),
    onPrimaryContainer = Color(0xFFFFD9E7),
    secondary = Color(0xFFAAC7FF),
    onSecondary = Color(0xFF0A305F),
    secondaryContainer = Color(0xFF244777),
    onSecondaryContainer = Color(0xFFD7E3FF),
    tertiary = Color(0xFFF3C54B),
    onTertiary = Color(0xFF3F2E00),
    tertiaryContainer = Color(0xFF5B4300),
    onTertiaryContainer = Color(0xFFFFE08F),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF17131A),
    onBackground = Color(0xFFF0DFE5),
    surface = Color(0xFF17131A),
    onSurface = Color(0xFFF0DFE5),
    surfaceVariant = Color(0xFF3A3037),
    onSurfaceVariant = Color(0xFFD3BFC8),
    outline = Color(0xFF9C8A92),
    outlineVariant = Color(0xFF3E333A),
    surfaceContainerLowest = Color(0xFF120E14),
    surfaceContainerLow = Color(0xFF1E1921),
    surfaceContainer = Color(0xFF231D26),
    surfaceContainerHigh = Color(0xFF2D2730),
    surfaceContainerHighest = Color(0xFF38313B),
)

@Composable
fun OneDragonTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (androidx.compose.foundation.isSystemInDarkTheme()) DarkScheme else LightScheme,
        shapes = Shapes(
            small = RoundedCornerShape(12.dp),
            medium = RoundedCornerShape(16.dp),
            large = RoundedCornerShape(22.dp),
        ),
        content = content,
    )
}
