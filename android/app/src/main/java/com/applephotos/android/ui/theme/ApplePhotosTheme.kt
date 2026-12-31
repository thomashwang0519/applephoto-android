package com.applephotos.android.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.applephotos.android.R
import com.applephotos.android.model.ThemePreference

val PretendardFontFamily = FontFamily(
    Font(R.font.pretendard_regular, FontWeight.Normal),
    Font(R.font.pretendard_medium, FontWeight.Medium),
    Font(R.font.pretendard_semibold, FontWeight.SemiBold),
    Font(R.font.pretendard_bold, FontWeight.Bold)
)

private val BaseTextStyle = TextStyle(
    fontFamily = PretendardFontFamily,
    letterSpacing = (-0.25).sp
)

val AppleTypography = Typography(
    displayLarge = BaseTextStyle.copy(fontSize = 34.sp, lineHeight = 40.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.6).sp),
    displayMedium = BaseTextStyle.copy(fontSize = 28.sp, lineHeight = 34.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp),
    headlineLarge = BaseTextStyle.copy(fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.4).sp),
    headlineMedium = BaseTextStyle.copy(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.3).sp),
    titleLarge = BaseTextStyle.copy(fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = BaseTextStyle.copy(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold),
    titleSmall = BaseTextStyle.copy(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium),
    bodyLarge = BaseTextStyle.copy(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Normal),
    bodyMedium = BaseTextStyle.copy(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Normal),
    bodySmall = BaseTextStyle.copy(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Normal),
    labelLarge = BaseTextStyle.copy(fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold),
    labelMedium = BaseTextStyle.copy(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium),
    labelSmall = BaseTextStyle.copy(fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.Medium)
)

@Immutable
data class ApplePhotosColors(
    val isDark: Boolean,
    val background: Color,
    val groupedBackground: Color,
    val cardBackground: Color,
    val glassSurface: Color,
    val glassBorder: Color,
    val primaryText: Color,
    val secondaryText: Color,
    val accentBlue: Color,
    val favoriteRed: Color,
    val destructiveRed: Color,
    val separator: Color
)

val LightAppleColors = ApplePhotosColors(
    isDark = false,
    background = Color(0xFFFFFFFF),
    groupedBackground = Color(0xFFF5F5F7),
    cardBackground = Color(0xFFFFFFFF),
    glassSurface = Color(0xE8FBFBFD),
    glassBorder = Color(0x1E000000),
    primaryText = Color(0xFF1D1D1F),
    secondaryText = Color(0xFF6E6E73),
    accentBlue = Color(0xFF007AFF),
    favoriteRed = Color(0xFFFF2D55),
    destructiveRed = Color(0xFFFF3B30),
    separator = Color(0x18000000)
)

val DarkOledAppleColors = ApplePhotosColors(
    isDark = true,
    background = Color(0xFF000000),
    groupedBackground = Color(0xFF000000),
    cardBackground = Color(0xFF1C1C1E),
    glassSurface = Color(0xCC1C1C1E),
    glassBorder = Color(0x33FFFFFF),
    primaryText = Color(0xFFF5F5F7),
    secondaryText = Color(0xFF98989D),
    accentBlue = Color(0xFF0A84FF),
    favoriteRed = Color(0xFFFF375F),
    destructiveRed = Color(0xFFFF453A),
    separator = Color(0x33545458)
)

val LocalAppleColors = staticCompositionLocalOf { LightAppleColors }

private val LightM3Scheme = lightColorScheme(
    primary = Color(0xFF007AFF),
    onPrimary = Color.White,
    background = Color(0xFFFFFFFF),
    onBackground = Color(0xFF1C1C1E),
    surface = Color(0xFFF2F2F7),
    onSurface = Color(0xFF1C1C1E),
    error = Color(0xFFFF3B30)
)

private val DarkM3Scheme = darkColorScheme(
    primary = Color(0xFF0A84FF),
    onPrimary = Color.White,
    background = Color(0xFF000000),
    onBackground = Color(0xFFFFFFFF),
    surface = Color(0xFF1C1C1E),
    onSurface = Color(0xFFFFFFFF),
    error = Color(0xFFFF453A)
)

@Composable
fun ApplePhotosTheme(
    themePreference: ThemePreference = ThemePreference.SYSTEM,
    content: @Composable () -> Unit
) {
    val systemDark = isSystemInDarkTheme()
    val useDark = when (themePreference) {
        ThemePreference.SYSTEM -> systemDark
        ThemePreference.LIGHT -> false
        ThemePreference.DARK -> true
    }

    val appleColors = if (useDark) DarkOledAppleColors else LightAppleColors
    val m3Colors = if (useDark) DarkM3Scheme else LightM3Scheme

    CompositionLocalProvider(LocalAppleColors provides appleColors) {
        MaterialTheme(
            colorScheme = m3Colors,
            typography = AppleTypography,
            content = content
        )
    }
}
