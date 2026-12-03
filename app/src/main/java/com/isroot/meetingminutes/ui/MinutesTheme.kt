package com.isroot.meetingminutes.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/**
 * 회의록 앱 색. "종이 위의 잉크": 거의 흰 바탕 + 짙은 청록 잉크 하나.
 * 빨강은 녹음 중이라는 뜻에만 쓴다(버튼 장식 색으로 쓰지 않는다). 그라데이션·보라 기본색 없음.
 */
object MinutesColors {
    val Recording = Color(0xFFC62828)
    val RecordingDark = Color(0xFFFF8A80)
}

private val Light = lightColorScheme(
    primary = Color(0xFF1F4D45),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD7E6E1),
    onPrimaryContainer = Color(0xFF0E2A25),
    secondary = Color(0xFF5B6662),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFE6EBE8),
    onSecondaryContainer = Color(0xFF1B2421),
    background = Color(0xFFFAF9F6),
    onBackground = Color(0xFF1B1C1A),
    surface = Color(0xFFFAF9F6),
    onSurface = Color(0xFF1B1C1A),
    surfaceVariant = Color(0xFFEEEDE8),
    onSurfaceVariant = Color(0xFF4A4D49),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF4F3EF),
    surfaceContainer = Color(0xFFEFEEEA),
    surfaceContainerHigh = Color(0xFFE9E8E3),
    outline = Color(0xFF7A7D78),
    outlineVariant = Color(0xFFD5D4CE),
    error = Color(0xFFB3261E),
    onError = Color(0xFFFFFFFF),
)

private val Dark = darkColorScheme(
    primary = Color(0xFF9ED0C4),
    onPrimary = Color(0xFF00382F),
    primaryContainer = Color(0xFF1F4D45),
    onPrimaryContainer = Color(0xFFD7E6E1),
    secondary = Color(0xFFBEC9C4),
    onSecondary = Color(0xFF29322F),
    secondaryContainer = Color(0xFF3F4945),
    onSecondaryContainer = Color(0xFFDAE5E0),
    background = Color(0xFF121413),
    onBackground = Color(0xFFE3E3DF),
    surface = Color(0xFF121413),
    onSurface = Color(0xFFE3E3DF),
    surfaceVariant = Color(0xFF3F4945),
    onSurfaceVariant = Color(0xFFBEC9C4),
    surfaceContainerLowest = Color(0xFF0D0F0E),
    surfaceContainerLow = Color(0xFF1A1C1B),
    surfaceContainer = Color(0xFF1E201F),
    surfaceContainerHigh = Color(0xFF292B29),
    outline = Color(0xFF89938F),
    outlineVariant = Color(0xFF3F4945),
)

@Composable
fun MinutesTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Dark else Light, content = content)
}
