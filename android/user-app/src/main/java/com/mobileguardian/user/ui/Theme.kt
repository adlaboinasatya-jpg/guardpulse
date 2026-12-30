package com.mobileguardian.user.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val Navy950 = Color(0xFF050D1E)
val Navy900 = Color(0xFF0C1A34)
val Navy800 = Color(0xFF14284E)
val AccentBlue = Color(0xFF38BDF8)
val AlertRed = Color(0xFFEF4444)
val SafeGreen = Color(0xFF10B981)

private val GuardianColors = darkColorScheme(
    primary = AccentBlue,
    onPrimary = Navy950,
    secondary = SafeGreen,
    error = AlertRed,
    background = Navy950,
    surface = Navy900,
    surfaceVariant = Navy800,
    onBackground = Color(0xFFE2EEFF),
    onSurface = Color(0xFFE2EEFF)
)

@Composable
fun MobileGuardianTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = GuardianColors, content = content)
}
