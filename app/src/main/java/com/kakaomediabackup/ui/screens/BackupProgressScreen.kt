package com.kakaomediabackup.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.StopCircle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kakaomediabackup.automation.AutomationRuntimeController
import com.kakaomediabackup.data.BackupJobStatus
import com.kakaomediabackup.data.BackupMode
import com.kakaomediabackup.database.BackupJobEntity
import com.kakaomediabackup.ui.components.BackupDangerButton
import com.kakaomediabackup.ui.components.BackupPrimaryButton
import com.kakaomediabackup.ui.components.BackupSecondaryButton
import com.kakaomediabackup.ui.components.SeniorCard
import com.kakaomediabackup.ui.components.StatusPill
import com.kakaomediabackup.ui.theme.BackupDesign
import com.kakaomediabackup.util.FormatUtils

/**
 * 백업 진행 화면 (명세 10번 기준).
 *
 * - 제목: '사진과 동영상을 백업하고 있어요.'
 * - 전체 개수를 확실히 아는 경우에만 실제 비율 진행률을 표시하고,
 *   모르는 경우 가상의 진행률을 만들지 않고 무한 진행 표시줄(Indeterminate)을 표시한다.
 * - 백업 완료 개수, 중복 제외 개수, 실패 개수, 현재 앨범명/폴더명 표시
 * - '잠시 멈추기'(일시정지 시 '다시 이어서 하기') 및 '백업 중단하기' 버튼 제공
 */
@Composable
fun BackupProgressScreen(
    job: BackupJobEntity,
    automationState: AutomationRuntimeController.AutomationSessionState,
    onPauseClick: () -> Unit,
    onResumeClick: () -> Unit,
    onCancelBackupClick: () -> Unit,
    onReconnectGoogleClick: () -> Unit,
    onLaunchKakaoClick: () -> Unit
) {
    val horizontalPad = BackupDesign.adaptiveHorizontalPadding()
    var showStopConfirmDialog by rememberSaveable { mutableStateOf(false) }

    val isPaused = job.status == BackupJobStatus.PAUSED
    val isAuthRequired = job.status == BackupJobStatus.AUTH_REQUIRED
    val isQuotaExceeded = job.status == BackupJobStatus.QUOTA_EXCEEDED

    val processedTotal = job.totalUploadedCount + job.duplicateCount + job.failedCount + job.unavailableCount
    val hasExactProgress = job.isTotalCountKnown && job.knownTotalCount > 0
    val exactFraction = if (hasExactProgress) {
        (processedTotal.toFloat() / job.knownTotalCount.toFloat()).coerceIn(0f, 1f)
    } else {
        null
    }

    if (showStopConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showStopConfirmDialog = false },
            containerColor = BackupDesign.Surface,
            title = {
                Text(
                    text = "백업을 중단할까요?",
                    fontSize = 23.sp,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = "지금까지 백업이 완료된 ${job.totalUploadedCount}개의 사진·동영상은 안전하게 유지됩니다.",
                    fontSize = 18.sp,
                    lineHeight = 26.sp
                )
            },
            confirmButton = {
                BackupDangerButton(
                    text = "네, 백업 중단하기",
                    onClick = {
                        showStopConfirmDialog = false
                        onCancelBackupClick()
                    }
                )
            },
            dismissButton = {
                Column {
                    Spacer(modifier = Modifier.height(8.dp))
                    BackupSecondaryButton(
                        text = "계속 백업하기",
                        onClick = { showStopConfirmDialog = false }
                    )
                }
            }
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BackupDesign.Background)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = horizontalPad, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        Text(
            text = when {
                isPaused -> "백업이 잠시 멈추어 있어요."
                isAuthRequired -> "Google 계정 다시 연결이 필요해요."
                isQuotaExceeded -> "저장 공간이 부족해요."
                else -> "사진과 동영상을 백업하고 있어요."
            },
            style = MaterialTheme.typography.headlineLarge,
            modifier = Modifier.semantics { heading() }
        )

        // 현재 작업 단계 및 진행 표시 카드
        SeniorCard {
            Row(
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                StatusPill(
                    text = when (job.mode) {
                        BackupMode.GOOGLE_PHOTOS_CLOUD -> "Google 포토 클라우드 업로드"
                        BackupMode.LOCAL_DEVICE_FOLDER -> "휴대폰 갤러리 폴더 저장"
                    },
                    backgroundColor = BackupDesign.Background,
                    textColor = BackupDesign.TextPrimary,
                    borderColor = BackupDesign.Border
                )
                if (exactFraction != null) {
                    Text(
                        text = "$processedTotal / ${job.knownTotalCount}개",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = BackupDesign.TextPrimary
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            Text(
                text = job.currentStepText,
                style = MaterialTheme.typography.titleMedium
            )

            if (automationState.isUserArmed && !automationState.isPaused) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "자동화 상태: ${automationState.stage.koreanDescription}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = BackupDesign.Success
                )
            }

            if (!automationState.safetyHaltMessage.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = automationState.safetyHaltMessage,
                    style = MaterialTheme.typography.bodyMedium,
                    color = BackupDesign.Error
                )
            }

            if (!job.lastErrorMessage.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = job.lastErrorMessage,
                    style = MaterialTheme.typography.bodyMedium,
                    color = BackupDesign.Error
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            // 진행 표시줄: 전체 개수가 확정된 경우에만 비율 표시, 미확정 시 가짜 수치 없이 무한 진행 바 표시
            if (!isPaused && !isAuthRequired && !isQuotaExceeded) {
                if (exactFraction != null) {
                    LinearProgressIndicator(
                        progress = { exactFraction },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(14.dp)
                            .clip(RoundedCornerShape(8.dp)),
                        color = BackupDesign.Success,
                        trackColor = BackupDesign.Border
                    )
                } else {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(14.dp)
                            .clip(RoundedCornerShape(8.dp)),
                        color = BackupDesign.Success,
                        trackColor = BackupDesign.Border
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "전체 미디어 개수를 미리 알 수 없어 확인되는 순서대로 정직하게 표시합니다.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        }

        // 실시간 수치 카드
        SeniorCard {
            val doneLabel = when (job.mode) {
                BackupMode.GOOGLE_PHOTOS_CLOUD -> "클라우드 업로드 완료"
                BackupMode.LOCAL_DEVICE_FOLDER -> "휴대폰 폴더 저장 완료"
            }

            StatRow(
                label = doneLabel,
                value = "${job.totalUploadedCount}개 (사진 ${job.photoUploadedCount} · 동영상 ${job.videoUploadedCount})",
                valueColor = BackupDesign.Success
            )
            Spacer(modifier = Modifier.height(12.dp))
            StatRow(
                label = "중복 제외 개수",
                value = "${job.duplicateCount}개",
                valueColor = BackupDesign.TextPrimary
            )
            Spacer(modifier = Modifier.height(12.dp))
            StatRow(
                label = "실패 및 확인 필요 개수",
                value = "${job.totalIssueCount}개",
                valueColor = if (job.totalIssueCount > 0) BackupDesign.Error else BackupDesign.TextSecondary
            )
            Spacer(modifier = Modifier.height(12.dp))
            StatRow(
                label = "백업된 총 용량",
                value = FormatUtils.formatBytes(job.totalBackedUpBytes),
                valueColor = BackupDesign.TextPrimary
            )
        }

        // 대상 앨범명 또는 로컬 폴더명 카드
        SeniorCard {
            if (job.mode == BackupMode.GOOGLE_PHOTOS_CLOUD) {
                Text(
                    text = "현재 Google 포토 백업 앨범명",
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = job.albumTitle,
                    style = MaterialTheme.typography.titleMedium
                )
            } else {
                Text(
                    text = "현재 휴대폰 갤러리 저장 폴더 (로컬 저장)",
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = job.localRelativePath,
                    style = MaterialTheme.typography.titleMedium
                )
            }
        }

        // 예외 상황 즉시 조치 버튼
        if (isAuthRequired) {
            BackupPrimaryButton(
                text = "Google 계정 다시 연결하기",
                leadingIcon = Icons.Outlined.AccountCircle,
                onClick = onReconnectGoogleClick
            )
        }

        if (job.status == BackupJobStatus.COLLECTING && !isPaused) {
            BackupSecondaryButton(
                text = "카카오톡 열어서 계속 가져오기",
                leadingIcon = Icons.Outlined.OpenInNew,
                onClick = onLaunchKakaoClick
            )
        }

        // 일시정지 / 재개 버튼
        if (isPaused || isQuotaExceeded) {
            BackupPrimaryButton(
                text = "백업 이어서 계속하기",
                leadingIcon = Icons.Outlined.PlayArrow,
                onClick = onResumeClick
            )
        } else {
            BackupSecondaryButton(
                text = "잠시 멈추기",
                leadingIcon = Icons.Outlined.Pause,
                onClick = onPauseClick
            )
        }

        // 백업 중단 버튼
        BackupDangerButton(
            text = "백업 중단하기",
            leadingIcon = Icons.Outlined.StopCircle,
            onClick = { showStopConfirmDialog = true }
        )

        Spacer(modifier = Modifier.height(12.dp))
    }
}

@Composable
private fun StatRow(
    label: String,
    value: String,
    valueColor: androidx.compose.ui.graphics.Color
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            fontSize = 18.sp,
            color = BackupDesign.TextSecondary,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = value,
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            color = valueColor
        )
    }
}
