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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.kakaomediabackup.data.BackupJobStatus
import com.kakaomediabackup.data.BackupMode
import com.kakaomediabackup.database.BackupJobEntity
import com.kakaomediabackup.ui.components.BackupPrimaryButton
import com.kakaomediabackup.ui.components.BackupSecondaryButton
import com.kakaomediabackup.ui.components.SeniorCard
import com.kakaomediabackup.ui.components.StatusPill
import com.kakaomediabackup.ui.theme.BackupDesign
import com.kakaomediabackup.util.FormatUtils

/**
 * 백업 내역 확인 화면.
 * 과거 백업 기록과 저장 방식(클라우드 앨범 vs 휴대폰 폴더), 사진·동영상 수량, 실패 재시도 기능을 제공한다.
 */
@Composable
fun BackupHistoryScreen(
    jobs: List<BackupJobEntity>,
    onOpenJobDetailClick: (BackupJobEntity) -> Unit,
    onRetryJobFailedClick: (String) -> Unit,
    onBackHomeClick: () -> Unit
) {
    val horizontalPad = BackupDesign.adaptiveHorizontalPadding()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BackupDesign.Background)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = horizontalPad, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(
            text = "백업 내역 확인",
            style = MaterialTheme.typography.headlineLarge,
            modifier = Modifier.semantics { heading() }
        )

        Text(
            text = "지금까지 진행한 사진·동영상 백업 기록입니다.",
            style = MaterialTheme.typography.bodyLarge,
            color = BackupDesign.TextSecondary
        )

        if (jobs.isEmpty()) {
            SeniorCard {
                Text(
                    text = "아직 백업한 내역이 없습니다.",
                    style = MaterialTheme.typography.titleMedium
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "홈 화면에서 '전체 사진·동영상 백업' 버튼을 누르거나 카카오톡에서 사진을 공유해 보세요.",
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        } else {
            jobs.forEach { job ->
                SeniorCard {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        StatusPill(
                            text = when (job.mode) {
                                BackupMode.GOOGLE_PHOTOS_CLOUD -> "Google 포토 클라우드"
                                BackupMode.LOCAL_DEVICE_FOLDER -> "휴대폰 갤러리 폴더"
                            },
                            backgroundColor = BackupDesign.Background,
                            textColor = BackupDesign.TextPrimary,
                            borderColor = BackupDesign.Border
                        )

                        val badgeColor = when (job.status) {
                            BackupJobStatus.COMPLETED -> BackupDesign.SuccessContainer
                            BackupJobStatus.COMPLETED_WITH_ISSUES,
                            BackupJobStatus.QUOTA_EXCEEDED,
                            BackupJobStatus.AUTH_REQUIRED -> BackupDesign.ErrorContainer
                            else -> BackupDesign.WarningContainer
                        }
                        val badgeTextColor = when (job.status) {
                            BackupJobStatus.COMPLETED -> BackupDesign.Success
                            BackupJobStatus.COMPLETED_WITH_ISSUES,
                            BackupJobStatus.QUOTA_EXCEEDED,
                            BackupJobStatus.AUTH_REQUIRED -> BackupDesign.Error
                            else -> BackupDesign.TextPrimary
                        }
                        val badgeLabel = when (job.status) {
                            BackupJobStatus.COMPLETED -> "완료"
                            BackupJobStatus.COMPLETED_WITH_ISSUES -> "일부 확인 필요"
                            BackupJobStatus.PAUSED -> "잠시 멈춤"
                            BackupJobStatus.CANCELLED -> "중단됨"
                            BackupJobStatus.AUTH_REQUIRED -> "재연결 필요"
                            BackupJobStatus.QUOTA_EXCEEDED -> "용량 부족"
                            BackupJobStatus.COLLECTING, BackupJobStatus.PROCESSING -> "진행 중"
                        }

                        StatusPill(
                            text = badgeLabel,
                            backgroundColor = badgeColor,
                            textColor = badgeTextColor
                        )
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    Text(
                        text = FormatUtils.formatReadableDateTime(job.createdAtEpochMs),
                        style = MaterialTheme.typography.titleLarge
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = if (job.mode == BackupMode.GOOGLE_PHOTOS_CLOUD) {
                            "앨범명: ${job.albumTitle}"
                        } else {
                            "폴더: ${job.localRelativePath}"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = BackupDesign.TextPrimary
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "사진 ${job.photoUploadedCount}장 · 동영상 ${job.videoUploadedCount}개 · ${FormatUtils.formatBytes(job.totalBackedUpBytes)}",
                        style = MaterialTheme.typography.bodyLarge
                    )
                    if (job.duplicateCount > 0 || job.totalIssueCount > 0) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "중복 제외 ${job.duplicateCount}개 · 확인 필요 ${job.totalIssueCount}개",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }

                    Spacer(modifier = Modifier.height(12.dp))
                    BackupSecondaryButton(
                        text = "상세 결과 보기",
                        leadingIcon = Icons.Outlined.OpenInNew,
                        onClick = { onOpenJobDetailClick(job) }
                    )

                    if (job.failedCount > 0) {
                        Spacer(modifier = Modifier.height(8.dp))
                        BackupPrimaryButton(
                            text = "실패한 ${job.failedCount}개 다시 백업하기",
                            leadingIcon = Icons.Outlined.Refresh,
                            onClick = { onRetryJobFailedClick(job.jobId) }
                        )
                    }
                }
            }
        }

        BackupSecondaryButton(
            text = "홈 화면으로 돌아가기",
            leadingIcon = Icons.Outlined.Home,
            onClick = onBackHomeClick
        )

        Spacer(modifier = Modifier.height(12.dp))
    }
}
