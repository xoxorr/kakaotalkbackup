package com.kakaomediabackup.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 명세 10·11번 디자인 구현 기준 컬러 및 규격 상수.
 * 고령층 가독성을 최우선으로 높은 명도 대비와 넉넉한 터치 영역(64dp 이상)을 보장한다.
 */
object BackupDesign {
    val Background = Color(0xFFF7F8FA)
    val Surface = Color(0xFFFFFFFF)
    val Primary = Color(0xFFFEE500)
    val OnPrimary = Color(0xFF191919)
    val TextPrimary = Color(0xFF191919)
    val TextSecondary = Color(0xFF616773)
    val Success = Color(0xFF198754)
    val SuccessContainer = Color(0xFFE8F5EE)
    val Error = Color(0xFFC62828)
    val ErrorContainer = Color(0xFFFDECEC)
    val WarningContainer = Color(0xFFFFF8E1)
    val Border = Color(0xFFE2E5E9)
    val AccentSlate = Color(0xFF1E293B)

    val ScreenPadding = 24.dp
    val CompactScreenPadding = 16.dp
    val CardRadius = 20.dp
    val ButtonHeight = 64.dp

    /**
     * 갤럭시 Z Flip3 / Z Flip4 및 글자 크기 최대 확대 환경을 고려한 반응형 좌우 여백.
     */
    @Composable
    fun adaptiveHorizontalPadding(): Dp {
        val config = LocalConfiguration.current
        return if (config.screenWidthDp < 340) CompactScreenPadding else ScreenPadding
    }
}

private val SeniorLightColorScheme = lightColorScheme(
    primary = BackupDesign.Primary,
    onPrimary = BackupDesign.OnPrimary,
    secondary = BackupDesign.AccentSlate,
    onSecondary = Color.White,
    background = BackupDesign.Background,
    onBackground = BackupDesign.TextPrimary,
    surface = BackupDesign.Surface,
    onSurface = BackupDesign.TextPrimary,
    surfaceVariant = BackupDesign.Background,
    onSurfaceVariant = BackupDesign.TextSecondary,
    error = BackupDesign.Error,
    onError = Color.White,
    outline = BackupDesign.Border
)

val SeniorTypography = Typography(
    headlineLarge = TextStyle(
        fontSize = 28.sp,
        lineHeight = 36.sp,
        fontWeight = FontWeight.ExtraBold,
        color = BackupDesign.TextPrimary
    ),
    headlineMedium = TextStyle(
        fontSize = 24.sp,
        lineHeight = 32.sp,
        fontWeight = FontWeight.Bold,
        color = BackupDesign.TextPrimary
    ),
    titleLarge = TextStyle(
        fontSize = 21.sp,
        lineHeight = 29.sp,
        fontWeight = FontWeight.Bold,
        color = BackupDesign.TextPrimary
    ),
    titleMedium = TextStyle(
        fontSize = 19.sp,
        lineHeight = 26.sp,
        fontWeight = FontWeight.SemiBold,
        color = BackupDesign.TextPrimary
    ),
    bodyLarge = TextStyle(
        fontSize = 18.sp,
        lineHeight = 27.sp,
        fontWeight = FontWeight.Normal,
        color = BackupDesign.TextPrimary
    ),
    bodyMedium = TextStyle(
        fontSize = 17.sp,
        lineHeight = 25.sp,
        fontWeight = FontWeight.Normal,
        color = BackupDesign.TextSecondary
    ),
    labelLarge = TextStyle(
        fontSize = 20.sp,
        lineHeight = 26.sp,
        fontWeight = FontWeight.Bold,
        color = BackupDesign.TextPrimary
    )
)

@Composable
fun KakaoMediaBackupTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = SeniorLightColorScheme,
        typography = SeniorTypography,
        content = content
    )
}
