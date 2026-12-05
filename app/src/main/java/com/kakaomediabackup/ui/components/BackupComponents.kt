package com.kakaomediabackup.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kakaomediabackup.ui.theme.BackupDesign

/**
 * 명세 11번 기준 공통 메인 버튼.
 * 글자 크기를 크게 키운 기기에서도 텍스트가 잘리지 않도록 고정 height 대신 heightIn(min = 64.dp)을 사용한다.
 */
@Composable
fun BackupPrimaryButton(
    text: String,
    enabled: Boolean = true,
    leadingIcon: ImageVector? = null,
    subtitle: String? = null,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = BackupDesign.ButtonHeight)
            .semantics { contentDescription = if (subtitle != null) "$text, $subtitle" else text },
        shape = RoundedCornerShape(16.dp),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = BackupDesign.Primary,
            contentColor = BackupDesign.OnPrimary,
            disabledContainerColor = BackupDesign.Border,
            disabledContentColor = BackupDesign.TextSecondary
        )
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                if (leadingIcon != null) {
                    Icon(
                        imageVector = leadingIcon,
                        contentDescription = null,
                        modifier = Modifier.size(26.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                }
                Text(
                    text = text,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                )
            }
            if (!subtitle.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = subtitle,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Medium,
                    color = BackupDesign.OnPrimary.copy(alpha = 0.85f),
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}

/**
 * 고령층 친화적 보조 버튼 (흰색 배경 + 또렷한 테두리 + 아이콘과 텍스트 병기).
 */
@Composable
fun BackupSecondaryButton(
    text: String,
    leadingIcon: ImageVector? = null,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = BackupDesign.ButtonHeight)
            .semantics { contentDescription = text },
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.5.dp, BackupDesign.Border),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = BackupDesign.Surface,
            contentColor = BackupDesign.TextPrimary
        )
    ) {
        if (leadingIcon != null) {
            Icon(
                imageVector = leadingIcon,
                contentDescription = null,
                modifier = Modifier.size(24.dp),
                tint = BackupDesign.TextPrimary
            )
            Spacer(modifier = Modifier.width(10.dp))
        }
        Text(
            text = text,
            fontSize = 20.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center
        )
    }
}

/**
 * 백업 중단 등 주의가 필요한 동작을 위한 강조 테두리 버튼.
 */
@Composable
fun BackupDangerButton(
    text: String,
    leadingIcon: ImageVector? = null,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    OutlinedButton(
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = BackupDesign.ButtonHeight)
            .semantics { contentDescription = text },
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.5.dp, BackupDesign.Error),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = BackupDesign.Surface,
            contentColor = BackupDesign.Error
        )
    ) {
        if (leadingIcon != null) {
            Icon(
                imageVector = leadingIcon,
                contentDescription = null,
                modifier = Modifier.size(24.dp),
                tint = BackupDesign.Error
            )
            Spacer(modifier = Modifier.width(10.dp))
        }
        Text(
            text = text,
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center
        )
    }
}

/**
 * 20dp 모서리와 1dp 테두리를 적용한 공통 카드 컨테이너.
 */
@Composable
fun SeniorCard(
    modifier: Modifier = Modifier,
    containerColor: Color = BackupDesign.Surface,
    borderColor: Color = BackupDesign.Border,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(BackupDesign.CardRadius),
        colors = CardDefaults.cardColors(containerColor = containerColor),
        border = BorderStroke(1.dp, borderColor),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            content = content
        )
    }
}

/**
 * 상태 배지 (아이콘/점 + 명확한 한글 문구).
 */
@Composable
fun StatusPill(
    text: String,
    backgroundColor: Color,
    textColor: Color,
    borderColor: Color = Color.Transparent
) {
    Row(
        modifier = Modifier
            .background(backgroundColor, RoundedCornerShape(12.dp))
            .then(
                if (borderColor != Color.Transparent) {
                    Modifier.border(1.dp, borderColor, RoundedCornerShape(12.dp))
                } else {
                    Modifier
                }
            )
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = text,
            fontSize = 17.sp,
            fontWeight = FontWeight.Bold,
            color = textColor
        )
    }
}

/**
 * Google Play 정책 준수를 위한 접근성 권한 사용 목적 안내 및 명시적 동의 다이얼로그.
 */
@Composable
fun AccessibilityDisclosureDialog(
    onAcceptAndOpenSettings: () -> Unit,
    onUseManualShareInstead: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = BackupDesign.Surface,
        title = {
            Text(
                text = "자동 선택 도우미 권한 안내",
                fontSize = 23.sp,
                fontWeight = FontWeight.Bold,
                color = BackupDesign.TextPrimary
            )
        },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    text = "어르신이 일일이 사진을 고르지 않으셔도 되도록 '접근성 권한'을 사용합니다.\n\n" +
                        "• 언제 작동하나요?\n" +
                        "고객님이 '전체 백업 시작' 버튼을 직접 누르셨을 때에만 작동합니다.\n\n" +
                        "• 무엇을 하나요?\n" +
                        "카카오톡의 사진·동영상 모아보기 화면에서 사진과 동영상을 자동으로 선택해 이 백업 앱으로 전달합니다.\n\n" +
                        "• 안전 약속\n" +
                        "대화 내용이나 비밀번호는 절대 읽거나 저장하지 않으며, 원본 사진을 삭제하지 않습니다. 원하실 때 언제든 즉시 멈출 수 있습니다.\n\n" +
                        "• 권한 켜는 방법 (설정 화면에서)\n" +
                        "1. '설치된 앱'(또는 '다운로드한 앱')을 누릅니다.\n" +
                        "2. '카카오톡 사진 백업'을 누릅니다.\n" +
                        "3. 맨 위 스위치를 '사용 중'으로 켜고 '허용'을 누릅니다.\n" +
                        "4. 스위치가 흐리게 눌리지 않으면: 폰 설정 → 애플리케이션 → 카카오톡 사진 백업 → 오른쪽 위 점 3개(⋮) → '제한된 설정 허용'을 먼저 누르세요.\n" +
                        "5. 다 켜면 이 앱으로 돌아와 '전체 백업 시작'을 누릅니다.",
                    fontSize = 18.sp,
                    lineHeight = 26.sp,
                    color = BackupDesign.TextPrimary
                )
            }
        },
        confirmButton = {
            BackupPrimaryButton(
                text = "동의하고 권한 켜러 가기",
                onClick = onAcceptAndOpenSettings
            )
        },
        dismissButton = {
            Column {
                Spacer(modifier = Modifier.height(8.dp))
                BackupSecondaryButton(
                    text = "권한 없이 직접 공유해서 백업",
                    onClick = onUseManualShareInstead
                )
            }
        }
    )
}

/**
 * 중복 파일 발견 시 사용자에게 업로드 여부를 묻는 다이얼로그.
 */
@Composable
fun DuplicateDecisionDialog(
    duplicateCount: Int,
    onSkipDuplicates: () -> Unit,
    onReuploadAll: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onSkipDuplicates,
        containerColor = BackupDesign.Surface,
        title = {
            Text(
                text = "이미 백업된 사진이 ${duplicateCount}개 있어요",
                fontSize = 23.sp,
                fontWeight = FontWeight.Bold,
                color = BackupDesign.TextPrimary
            )
        },
        text = {
            Text(
                text = "이전에 백업해 둔 똑같은 사진·동영상입니다.\n중복 파일은 건너뛰고 새로운 사진만 빠르게 백업할까요?\n(Google 포토 앨범 모드에서는 기존 백업 항목의 앨범 연결을 유지합니다.)",
                fontSize = 18.sp,
                lineHeight = 26.sp,
                color = BackupDesign.TextPrimary
            )
        },
        confirmButton = {
            BackupPrimaryButton(
                text = "중복 건너뛰고 새 사진만 백업",
                onClick = onSkipDuplicates
            )
        },
        dismissButton = {
            Column {
                Spacer(modifier = Modifier.height(8.dp))
                BackupSecondaryButton(
                    text = "중복 사진도 모두 다시 백업",
                    onClick = onReuploadAll
                )
            }
        }
    )
}
