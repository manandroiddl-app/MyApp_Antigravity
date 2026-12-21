package com.example.lifeapp.core.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

val PrimaryBlue = Color(0xFF1E88E5)
val PrimaryDarkBlue = Color(0xFF1565C0)
val PrimaryLightBlue = Color(0xFFE3F2FD)
val BackgroundLight = Color(0xFFF4F7FA)
val TextDark = Color(0xFF2C3E50)
val TextGray = Color(0xFF7F8C8D)
val WarningRed = Color(0xFFD32F2F)
val ErrorContainerLight = Color(0xFFFFEBEE)
val SurfaceVariantLight = Color(0xFFE9EEF3)
val OutlineLight = Color(0xFFCFD8DC)
val OutlineVariantLight = Color(0xFFE0E4E8)

private val LifeAppLightColorScheme = lightColorScheme(
    primary = PrimaryBlue,
    onPrimary = Color.White,
    primaryContainer = PrimaryLightBlue,
    onPrimaryContainer = PrimaryDarkBlue,
    secondary = PrimaryDarkBlue,
    onSecondary = Color.White,
    secondaryContainer = PrimaryLightBlue,
    onSecondaryContainer = TextDark,
    background = BackgroundLight,
    onBackground = TextDark,
    surface = Color.White,
    onSurface = TextDark,
    surfaceVariant = SurfaceVariantLight,
    onSurfaceVariant = TextGray,
    error = WarningRed,
    onError = Color.White,
    errorContainer = ErrorContainerLight,
    onErrorContainer = WarningRed,
    outline = OutlineLight,
    outlineVariant = OutlineVariantLight
)

val LifeAppTypography = Typography()

val LifeAppShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(24.dp)
)

@Composable
fun LifeAppTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = LifeAppLightColorScheme,
        typography = LifeAppTypography,
        shapes = LifeAppShapes,
        content = content
    )
}
