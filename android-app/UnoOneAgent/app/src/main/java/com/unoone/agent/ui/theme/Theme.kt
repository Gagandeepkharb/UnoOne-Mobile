package com.unoone.agent.ui.theme

import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import android.app.Activity
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.graphics.Color
import androidx.core.view.WindowCompat

// Ink and sea glass. Keep paired container roles explicit: replies, controls and
// disclosure rows must not inherit the unrelated default Material purple palette.
private val DarkColorScheme = darkColorScheme(
    primary = Color(0xFFC5C0FF), onPrimary = Color(0xFF241958),
    primaryContainer = Color(0xFF393367), onPrimaryContainer = Color(0xFFF6F3FF),
    secondary = Color(0xFF81E5D5), onSecondary = Color(0xFF003931),
    secondaryContainer = Color(0xFF104641), onSecondaryContainer = Color(0xFFCAFFF5),
    tertiary = Color(0xFFFFC38E), onTertiary = Color(0xFF432500),
    tertiaryContainer = Color(0xFF573418), onTertiaryContainer = Color(0xFFFFEDD9),
    background = Color(0xFF10121D), onBackground = Color(0xFFF5F5FF),
    surface = Color(0xFF1B1E30), onSurface = Color(0xFFF5F5FF),
    surfaceVariant = Color(0xFF26293D), onSurfaceVariant = Color(0xFFDBDEEF),
    outline = Color(0xFF999DB4), outlineVariant = Color(0xFF41455D)
)

private val LightColorScheme = lightColorScheme(
    primary = Color(0xFF4936B7), onPrimary = Color.White,
    primaryContainer = Color(0xFFE5E1FF), onPrimaryContainer = Color(0xFF291F64),
    secondary = Color(0xFF00685C), onSecondary = Color.White,
    secondaryContainer = Color(0xFFC9F5EA), onSecondaryContainer = Color(0xFF003F36),
    tertiary = Color(0xFF884500), onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFE4CA), onTertiaryContainer = Color(0xFF502600),
    background = Color(0xFFF5F6FC), onBackground = Color(0xFF18192D),
    surface = Color.White, onSurface = Color(0xFF18192D),
    surfaceVariant = Color(0xFFE9ECF6), onSurfaceVariant = Color(0xFF353950),
    outline = Color(0xFF71758C), outlineVariant = Color(0xFFD6DAE9)
)

private val ReadingType = Typography.copy(
    headlineSmall = Typography.headlineSmall.copy(fontSize = 26.sp, lineHeight = 32.sp,
        letterSpacing = (-0.6).sp, fontWeight = FontWeight.Bold),
    titleMedium = Typography.titleMedium.copy(fontSize = 17.sp, lineHeight = 23.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = Typography.bodyLarge.copy(lineHeight = 24.sp),
    bodySmall = Typography.bodySmall.copy(fontSize = 13.sp, lineHeight = 18.sp),
    labelLarge = Typography.labelLarge.copy(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold),
    labelMedium = Typography.labelMedium.copy(fontSize = 13.sp, lineHeight = 18.sp, letterSpacing = 0.sp)
)

@Composable
fun UnoOneTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> DarkColorScheme
        else -> LightColorScheme
    }

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            // Fix: Check if context is Activity before casting. 
            // Services have no windows.
            (view.context as? Activity)?.window?.let { window ->
                window.statusBarColor = colorScheme.background.toArgb()
                WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = !darkTheme
            }
        }
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = ReadingType,
        content = content
    )
}
