package com.example.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat

enum class ThemeMode {
    SYSTEM,
    LIGHT,
    DARK
}

data class BeamDropExtraColors(
    val sendAccent: Color,
    val receiveAccent: Color,
    val receiveContainer: Color,
    val onReceiveContainer: Color,
    val success: Color,
    val successContainer: Color,
    val warning: Color,
    val warningContainer: Color,
    val adSurface: Color,
    val isDark: Boolean
)

val LocalBeamDropColors = staticCompositionLocalOf {
    BeamDropExtraColors(
        sendAccent = BeamBlue,
        receiveAccent = BeamTeal,
        receiveContainer = BeamTealContainerLight,
        onReceiveContainer = OnBeamTealContainerLight,
        success = StatusSuccess,
        successContainer = StatusSuccessContainerLight,
        warning = StatusWarning,
        warningContainer = StatusWarningContainerLight,
        adSurface = LightAdSurface,
        isDark = false
    )
}

private val BeamLightColorScheme = lightColorScheme(
    primary = BeamBlue,
    onPrimary = Color.White,
    primaryContainer = BeamBlueContainerLight,
    onPrimaryContainer = OnBeamBlueContainerLight,
    secondary = BeamTeal,
    onSecondary = Color.White,
    secondaryContainer = BeamTealContainerLight,
    onSecondaryContainer = OnBeamTealContainerLight,
    tertiary = BeamBlueDark,
    onTertiary = Color.White,
    background = LightBackground,
    onBackground = LightOnBackground,
    surface = LightSurface,
    onSurface = LightOnBackground,
    surfaceVariant = LightSurfaceVariant,
    onSurfaceVariant = LightOnSurfaceVariant,
    surfaceContainerLowest = LightSurface,
    surfaceContainerLow = Color(0xFFFCFDFF),
    surfaceContainer = LightSurface,
    surfaceContainerHigh = LightSurfaceVariant,
    surfaceContainerHighest = Color(0xFFE7EBF2),
    outline = LightOutline,
    outlineVariant = LightOutlineVariant,
    error = StatusError,
    onError = Color.White,
    errorContainer = StatusErrorContainerLight,
    onErrorContainer = StatusError
)

private val BeamDarkColorScheme = darkColorScheme(
    primary = Color(0xFF5A95FF),
    onPrimary = Color(0xFF041C47),
    primaryContainer = BeamBlueContainerDark,
    onPrimaryContainer = OnBeamBlueContainerDark,
    secondary = Color(0xFF2DD4BF),
    onSecondary = Color(0xFF042F2E),
    secondaryContainer = BeamTealContainerDark,
    onSecondaryContainer = OnBeamTealContainerDark,
    tertiary = Color(0xFF8AB4FF),
    onTertiary = Color(0xFF041C47),
    background = DarkBackground,
    onBackground = DarkOnBackground,
    surface = DarkSurface,
    onSurface = DarkOnBackground,
    surfaceVariant = DarkSurfaceVariant,
    onSurfaceVariant = DarkOnSurfaceVariant,
    surfaceContainerLowest = Color(0xFF0A0D12),
    surfaceContainerLow = DarkSurface,
    surfaceContainer = DarkSurfaceElevated,
    surfaceContainerHigh = DarkSurfaceVariant,
    surfaceContainerHighest = Color(0xFF2A313C),
    outline = DarkOutline,
    outlineVariant = DarkOutlineVariant,
    error = Color(0xFFF97066),
    onError = Color(0xFF3E0806),
    errorContainer = StatusErrorContainerDark,
    onErrorContainer = Color(0xFFFECDC9)
)

val BeamDropShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun BeamDropTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    content: @Composable () -> Unit
) {
    val isDark = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }

    val colorScheme = if (isDark) BeamDarkColorScheme else BeamLightColorScheme
    val extraColors = if (isDark) {
        BeamDropExtraColors(
            sendAccent = Color(0xFF5A95FF),
            receiveAccent = Color(0xFF2DD4BF),
            receiveContainer = BeamTealContainerDark,
            onReceiveContainer = OnBeamTealContainerDark,
            success = Color(0xFF32D583),
            successContainer = StatusSuccessContainerDark,
            warning = Color(0xFFFDB022),
            warningContainer = StatusWarningContainerDark,
            adSurface = DarkAdSurface,
            isDark = true
        )
    } else {
        BeamDropExtraColors(
            sendAccent = BeamBlue,
            receiveAccent = BeamTeal,
            receiveContainer = BeamTealContainerLight,
            onReceiveContainer = OnBeamTealContainerLight,
            success = StatusSuccess,
            successContainer = StatusSuccessContainerLight,
            warning = StatusWarning,
            warningContainer = StatusWarningContainerLight,
            adSurface = LightAdSurface,
            isDark = false
        )
    }

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window
            if (window != null) {
                val controller = WindowCompat.getInsetsController(window, view)
                controller.isAppearanceLightStatusBars = !isDark
                controller.isAppearanceLightNavigationBars = !isDark
            }
        }
    }

    CompositionLocalProvider(LocalBeamDropColors provides extraColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = BeamDropTypography,
            shapes = BeamDropShapes,
            content = content
        )
    }
}
