package com.purescan.pro.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val Brand = Color(0xFF0E9C6E)
val BrandDark = Color(0xFF0A7A56)
val AccentBlue = Color(0xFF3B78E7)
val WeChatGreen = Color(0xFF07C160)
val StampRed = Color(0xFFD93025)

private val Light = lightColorScheme(
    primary = Brand,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD5F2E6),
    onPrimaryContainer = Color(0xFF053D2B),
    secondary = Color(0xFF47705F),
    secondaryContainer = Color(0xFFDDF0E8),
    tertiary = AccentBlue,
    background = Color(0xFFF7F8F8),
    surface = Color.White,
    surfaceVariant = Color(0xFFF2F4F3),
    error = StampRed,
)

private val Dark = darkColorScheme(
    primary = Color(0xFF5FD3A8),
    onPrimary = Color(0xFF00382A),
    primaryContainer = BrandDark,
    onPrimaryContainer = Color(0xFFD5F2E6),
    secondary = Color(0xFFB0CDC0),
    tertiary = Color(0xFF9DBEFF),
    error = Color(0xFFF28B82),
)

@Composable
fun PureScanTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) Dark else Light,
        content = content,
    )
}
