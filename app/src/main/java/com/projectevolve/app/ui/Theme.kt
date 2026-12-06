package com.projectevolve.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val Bg = Color(0xFF0E1117)
val Surface1 = Color(0xFF171B24)
val Accent = Color(0xFF7C9CFF)

private val scheme = darkColorScheme(
    primary = Accent,
    onPrimary = Color(0xFF0B1330),
    background = Bg,
    surface = Bg,
    surfaceVariant = Surface1,
    surfaceContainer = Surface1,
    onBackground = Color(0xFFE6E9F0),
    onSurface = Color(0xFFE6E9F0),
    secondaryContainer = Color(0xFF26304D)
)

@Composable
fun EvolveTheme(content: @Composable () -> Unit) =
    MaterialTheme(colorScheme = scheme, content = content)
