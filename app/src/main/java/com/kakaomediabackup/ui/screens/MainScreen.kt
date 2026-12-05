package com.kakaomediabackup.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.HelpOutline
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kakaomediabackup.R
import com.kakaomediabackup.data.AppSettings
import com.kakaomediabackup.data.BackupJobStatus
import com.kakaomediabackup.data.BackupMode
import com.kakaomediabackup.data.GoogleAccountState
import com.kakaomediabackup.database.BackupJobEntity
import com.kakaomediabackup.ui.components.BackupPrimaryButton
import com.kakaomediabackup.ui.components.BackupSecondaryButton
import com.kakaomediabackup.ui.components.SeniorCard
import androidx.compose.material.icons.outlined.PhotoLibrary
import com.kakaomediabackup.BuildConfig
import com.kakaomediabackup.ui.components.StatusPill
import com.kakaomediabackup.ui.theme.BackupDesign
import com.kakaomediabackup.util.FormatUtils

/**
 * 고령층 친화적 메인 홈 화면 (명세 10번 및 시안 기준).
 *
 * - 상단: 자체 제작 클라우드 백업 아이콘 + 제목 '카카오톡 사진 백업' + 설명
 * - 계정 및 백업 방식 카드: Google 계정 연결 상태, 이메일, 연결 버튼 및 무료 휴대폰 폴더 대체 모드 전환
 * - 메인 버튼: '전체 사진·동영상 백업' (전체 너비, 노란색 #FEE500, 64dp 이상, 20sp 이상 굵은 글씨)
 * - 보조 버튼: '백업 내역 확인', '사용 방법'
 * - 하단 요약: 최근 백업 날짜, 백업 상태(클라우드 vs 로컬 명확 구분), 설정 이동 버튼
 */
@Composable
fun MainScreen(
    accountState: GoogleAccountState,
    settings: AppSettings,
    isAccessibilityEnabled: Boolean,
    isKakaoInstalled: Boolean,
    latestJob: BackupJobEntity?,
    onConnectGoogleClick: () -> Unit,
    onSwitchBackupMode: (BackupMode) -> Unit,
    onRequestAccessibilitySetup: () -> Unit,
    onStartFullBackupClick: () -> Unit,
    onResumeActiveJobClick: (String) -> Unit,
    onOpenHistoryClick: () -> Unit,
    onOpenGuideClick: () -> Unit,
    onOpenSettingsClick: () -> Unit,
    onPickFromGalleryClick: () -> Unit = {}
) {
    val horizontalPad = BackupDesign.adaptiveHorizontalPadding()
    val effectiveMode = if (settings.preferredBackupMode == BackupMode.GOOGLE_PHOTOS_CLOUD && accountState.isConnected) {
        BackupMode.GOOGLE_PHOTOS_CLOUD
    } else if (settings.preferredBackupMode == BackupMode.LOCAL_DEVICE_FOLDER) {
        BackupMode.LOCAL_DEVICE_FOLDER
    } else {
        BackupMode.GOOGLE_PHOTOS_CLOUD
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BackupDesign.Background)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = horizontalPad, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        // 1. 상단 자체 아이콘 및 제목 영역
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            Image(
                painter = painterResource(id = R.drawable.ic_cloud_backup),
                contentDescription = "클라우드 사진 안전 백업 아이콘",
                modifier = Modifier
                    .size(58.dp)
                    .background(BackupDesign.Surface, CircleShape)
                    .padding(6.dp)
            )
            Spacer(modifier = Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "카카오톡 사진 백업",
                    style = MaterialTheme.typography.headlineLarge,
                    modifier = Modifier.semantics { heading() }
                )
            }
        }

        Text(
            text = "소중한 추억을 잃어버리지 않도록 사진과 동영상을 안전하게 보관하세요.",
            style = MaterialTheme.typography.bodyLarge,
            color = BackupDesign.TextSecondary
        )

        // 중단되어 이어하기 가능한 작업이 있으면 최상단에 크게 표시
        if (latestJob != null && latestJob.status in listOf(
                BackupJobStatus.PAUSED,
                BackupJobStatus.PROCESSING,
                BackupJobStatus.COLLECTING,
                BackupJobStatus.AUTH_REQUIRED,
                BackupJobStatus.QUOTA_EXCEEDED
            )
        ) {
            SeniorCard(
                containerColor = BackupDesign.WarningContainer,
                borderColor = BackupDesign.Primary
            ) {
                Text(
                    text = "진행 중이던 백업이 있어요",
                    style = MaterialTheme.typography.titleLarge
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "완료 ${latestJob.totalUploadedCount}개 · ${latestJob.currentStepText}",
                    style = MaterialTheme.typography.bodyLarge
                )
                Spacer(modifier = Modifier.height(14.dp))
                BackupPrimaryButton(
                    text = "중단된 백업 화면 열기",
                    leadingIcon = Icons.Outlined.PlayArrow,
                    onClick = { onResumeActiveJobClick(latestJob.jobId) }
                )
            }
        }

        // 2. Google 계정 및 백업 방식 카드
        SeniorCard {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = if (settings.preferredBackupMode == BackupMode.GOOGLE_PHOTOS_CLOUD) {
                            Icons.Outlined.AccountCircle
                        } else {
                            Icons.Outlined.Folder
                        },
                        contentDescription = null,
                        tint = if (accountState.isConnected) BackupDesign.Success else BackupDesign.AccentSlate,
                        modifier = Modifier.size(30.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = if (settings.preferredBackupMode == BackupMode.GOOGLE_PHOTOS_CLOUD) {
                            "Google 포토 클라우드"
                        } else {
                            "무료 휴대폰 폴더 저장"
                        },
                        style = MaterialTheme.typography.titleLarge
                    )
                }

                if (settings.preferredBackupMode == BackupMode.GOOGLE_PHOTOS_CLOUD) {
                    if (accountState.isConnected) {
                        StatusPill(
                            text = "연결 완료",
                            backgroundColor = BackupDesign.SuccessContainer,
                            textColor = BackupDesign.Success
                        )
                    } else {
                        StatusPill(
                            text = "연결 필요",
                            backgroundColor = BackupDesign.WarningContainer,
                            textColor = BackupDesign.TextPrimary
                        )
                    }
                } else {
                    StatusPill(
                        text = "바로 사용 가능",
                        backgroundColor = BackupDesign.SuccessContainer,
                        textColor = BackupDesign.Success
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            if (settings.preferredBackupMode == BackupMode.GOOGLE_PHOTOS_CLOUD) {
                Text(
                    text = if (accountState.isConnected) {
                        "연결된 계정: ${accountState.email ?: "Google 계정 연결됨"}"
                    } else {
                        accountState.statusMessage
                    },
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (accountState.isConnected) BackupDesign.TextPrimary else BackupDesign.TextSecondary
                )
                Spacer(modifier = Modifier.height(14.dp))

                if (!accountState.isConnected) {
                    BackupSecondaryButton(
                        text = "Google 계정 연결하기",
                        leadingIcon = Icons.Outlined.CloudUpload,
                        onClick = onConnectGoogleClick
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    BackupSecondaryButton(
                        text = "로그인 없이 휴대폰 폴더에 무료 백업",
                        leadingIcon = Icons.Outlined.Folder,
                        onClick = { onSwitchBackupMode(BackupMode.LOCAL_DEVICE_FOLDER) }
                    )
                } else {
                    Text(
                        text = "백업 시작 시 '카카오톡 백업_날짜_시간' 앨범이 Google 포토에 자동 생성됩니다.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            } else {
                Text(
                    text = "Google 로그인 없이 휴대폰 갤러리(Pictures/KakaoMediaBackup) 날짜별 폴더에 원본 그대로 안전하게 저장합니다.",
                    style = MaterialTheme.typography.bodyLarge
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "※ 주의: 휴대폰 폴더 저장은 Google 포토 클라우드 직접 업로드와 다릅니다. Google 포토 앱에서 해당 폴더 자동 백업을 켜시면 클라우드에도 보관됩니다.",
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(modifier = Modifier.height(12.dp))
                BackupSecondaryButton(
                    text = "Google 포토 직접 업로드 모드로 전환",
                    leadingIcon = Icons.Outlined.CloudUpload,
                    onClick = { onSwitchBackupMode(BackupMode.GOOGLE_PHOTOS_CLOUD) }
                )
            }

            if (BuildConfig.ENABLE_ACCESSIBILITY_AUTOMATION) {
                Spacer(modifier = Modifier.height(14.dp))
                HorizontalDivider(color = BackupDesign.Border)
                Spacer(modifier = Modifier.height(12.dp))

                // 필수 접근성 권한 상태 한눈에 확인
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = if (isAccessibilityEnabled) Icons.Outlined.CheckCircle else Icons.Outlined.TouchApp,
                            contentDescription = null,
                            tint = if (isAccessibilityEnabled) BackupDesign.Success else BackupDesign.TextSecondary,
                            modifier = Modifier.size(24.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (isAccessibilityEnabled) {
                                "자동 선택 권한: 켜져 있음"
                            } else {
                                "자동 선택 권한: 설정 전 (백업 시작 시 안내)"
                            },
                            fontSize = 17.sp,
                            color = BackupDesign.TextPrimary
                        )
                    }
                    if (!isAccessibilityEnabled) {
                        Spacer(modifier = Modifier.width(8.dp))
                        StatusPill(
                            text = "권한 켜기",
                            backgroundColor = BackupDesign.Background,
                            textColor = BackupDesign.TextPrimary,
                            borderColor = BackupDesign.Border
                        )
                    }
                }
                if (!isAccessibilityEnabled) {
                    Spacer(modifier = Modifier.height(10.dp))
                    BackupSecondaryButton(
                        text = "자동 선택 권한 안내 및 켜기",
                        leadingIcon = Icons.Outlined.TouchApp,
                        onClick = onRequestAccessibilitySetup
                    )
                }
            }
        }

        // 3. 메인 강조 버튼 (전체 화면 너비, #FEE500 노란색 배경, 큰 글씨)
        val mainSubtitle = when {
            effectiveMode == BackupMode.GOOGLE_PHOTOS_CLOUD && accountState.isConnected ->
                "사진과 동영상을 Google 포토 앨범에 백업합니다."
            settings.preferredBackupMode == BackupMode.LOCAL_DEVICE_FOLDER ->
                "사진과 동영상을 휴대폰 갤러리 폴더에 저장합니다."
            else ->
                "사진과 동영상을 모두 안전하게 백업합니다."
        }

        BackupPrimaryButton(
            text = "전체 사진·동영상 백업",
            leadingIcon = Icons.Outlined.CloudUpload,
            subtitle = mainSubtitle,
            onClick = onStartFullBackupClick
        )

        BackupSecondaryButton(
            text = "저장된 사진·동영상 한 번에 골라 백업",
            leadingIcon = Icons.Outlined.PhotoLibrary,
            onClick = onPickFromGalleryClick
        )

        if (!isKakaoInstalled) {
            Text(
                text = "안내: 현재 기기에서 카카오톡 앱이 확인되지 않습니다. 카카오톡의 공유하기 기능으로도 언제든 사진을 보낼 수 있습니다.",
                style = MaterialTheme.typography.bodyMedium
            )
        }

        // 4. 보조 버튼: 백업 내역 확인 / 사용 방법
        BackupSecondaryButton(
            text = "백업 내역 확인",
            leadingIcon = Icons.Outlined.History,
            onClick = onOpenHistoryClick
        )

        BackupSecondaryButton(
            text = "사용 방법",
            leadingIcon = Icons.Outlined.HelpOutline,
            onClick = onOpenGuideClick
        )

        // 5. 하단 최근 백업 상태 요약 및 설정 버튼
        SeniorCard {
            Text(
                text = "최근 백업 상태",
                style = MaterialTheme.typography.titleMedium
            )
            Spacer(modifier = Modifier.height(8.dp))
            if (latestJob == null) {
                Text(
                    text = "아직 백업한 내역이 없습니다.",
                    style = MaterialTheme.typography.bodyLarge,
                    color = BackupDesign.TextSecondary
                )
            } else {
                val modeLabel = when (latestJob.mode) {
                    BackupMode.GOOGLE_PHOTOS_CLOUD -> "Google 포토 클라우드 앨범"
                    BackupMode.LOCAL_DEVICE_FOLDER -> "휴대폰 갤러리 폴더 저장"
                }
                val statusLabel = when (latestJob.status) {
                    BackupJobStatus.COMPLETED -> "정상 완료"
                    BackupJobStatus.COMPLETED_WITH_ISSUES -> "완료 (확인 필요 ${latestJob.totalIssueCount}개)"
                    BackupJobStatus.PAUSED -> "잠시 멈춤"
                    BackupJobStatus.CANCELLED -> "백업 중단됨"
                    BackupJobStatus.AUTH_REQUIRED -> "계정 재연결 필요"
                    BackupJobStatus.QUOTA_EXCEEDED -> "저장 공간 부족"
                    BackupJobStatus.COLLECTING, BackupJobStatus.PROCESSING -> "백업 진행 중"
                }

                Text(
                    text = "최근 백업 날짜: ${FormatUtils.formatReadableDateTime(latestJob.updatedAtEpochMs)}",
                    style = MaterialTheme.typography.bodyLarge
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "백업 방식: $modeLabel",
                    style = MaterialTheme.typography.bodyMedium,
                    color = BackupDesign.TextPrimary
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "백업 상태: $statusLabel (사진 ${latestJob.photoUploadedCount}장 · 동영상 ${latestJob.videoUploadedCount}개)",
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (latestJob.status == BackupJobStatus.COMPLETED) {
                        BackupDesign.Success
                    } else {
                        BackupDesign.TextSecondary
                    }
                )
            }

            Spacer(modifier = Modifier.height(14.dp))
            BackupSecondaryButton(
                text = "설정",
                leadingIcon = Icons.Outlined.Settings,
                onClick = onOpenSettingsClick
            )
        }

        Spacer(modifier = Modifier.height(12.dp))
    }
}
