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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kakaomediabackup.data.BackupMode
import com.kakaomediabackup.data.MediaStatus
import com.kakaomediabackup.database.BackupJobEntity
import com.kakaomediabackup.database.BackupMediaEntity
import com.kakaomediabackup.ui.components.BackupPrimaryButton
import com.kakaomediabackup.ui.components.BackupSecondaryButton
import com.kakaomediabackup.ui.components.SeniorCard
import com.kakaomediabackup.ui.components.StatusPill
import com.kakaomediabackup.ui.theme.BackupDesign
import com.kakaomediabackup.util.FormatUtils

/**
 * 백업 완료 화면 (명세 10번 기준).
 *
 * - 완료 아이콘 (#198754) + '백업이 완료되었습니다.'
 * - 클라우드 앨범 업로드 완료와 휴대폰 로컬 폴더 저장 완료를 절대 혼동하지 않도록 명확히 표기
 * - 사진 개수, 동영상 개수, 총 백업 용량, 실패 및 확인 필요 개수 표시
 * - 'Google 포토 열기', '실패한 사진 다시 백업하기', '처음 화면으로 돌아가기' 버튼 제공
 */
@Composable
fun BackupCompleteScreen(
    job: BackupJobEntity,
    mediaItems: List<BackupMediaEntity>,
    onOpenGooglePhotosClick: () -> Unit,
    onRetryFailedClick: () -> Unit,
    onBackToHomeClick: () -> Unit
) {
    val horizontalPad = BackupDesign.adaptiveHorizontalPadding()
    val issueItems = mediaItems.filter { it.status in listOf(MediaStatus.FAILED, MediaStatus.UNAVAILABLE) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BackupDesign.Background)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = horizontalPad, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        Icon(
            imageVector = Icons.Filled.CheckCircle,
            contentDescription = "백업 완료 확인 아이콘",
            tint = BackupDesign.Success,
            modifier = Modifier.size(72.dp)
        )

        Text(
            text = "백업이 완료되었습니다.",
            style = MaterialTheme.typography.headlineLarge,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { heading() }
        )

        StatusPill(
            text = when (job.mode) {
                BackupMode.GOOGLE_PHOTOS_CLOUD -> "Google 포토 클라우드 앨범 업로드 완료"
                BackupMode.LOCAL_DEVICE_FOLDER -> "휴대폰 갤러리 폴더 저장 완료 (로컬 보관)"
            },
            backgroundColor = BackupDesign.SuccessContainer,
            textColor = BackupDesign.Success
        )

        // 상세 백업 결과 요약 카드
        SeniorCard {
            ResultLine(label = "사진 개수", value = "${job.photoUploadedCount}장")
            Spacer(modifier = Modifier.height(12.dp))
            ResultLine(label = "동영상 개수", value = "${job.videoUploadedCount}개")
            Spacer(modifier = Modifier.height(12.dp))
            ResultLine(label = "총 백업 용량", value = FormatUtils.formatBytes(job.totalBackedUpBytes))
            Spacer(modifier = Modifier.height(12.dp))
            ResultLine(label = "중복 제외 개수", value = "${job.duplicateCount}개")
            Spacer(modifier = Modifier.height(12.dp))
            ResultLine(
                label = "실패 및 확인 필요 개수",
                value = "${job.totalIssueCount}개",
                isErrorHighlight = job.totalIssueCount > 0
            )

            Spacer(modifier = Modifier.height(14.dp))
            HorizontalDivider(color = BackupDesign.Border)
            Spacer(modifier = Modifier.height(12.dp))

            if (job.mode == BackupMode.GOOGLE_PHOTOS_CLOUD) {
                Text(
                    text = "저장된 Google 포토 앨범명:\n${job.albumTitle}",
                    style = MaterialTheme.typography.bodyLarge
                )
            } else {
                Text(
                    text = "저장된 휴대폰 폴더 위치:\n${job.localRelativePath}",
                    style = MaterialTheme.typography.bodyLarge
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "안내: 현재 휴대폰 내부 폴더에 저장되었습니다. Google 포토 앱의 '라이브러리 > 기기 내 사진 > KakaoMediaBackup' 폴더에서 '백업' 스위치를 켜 두시면 Google 클라우드에도 자동으로 올라갑니다.",
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        }

        // 실패 또는 만료·썸네일 확인 필요 사유 상세 안내
        if (issueItems.isNotEmpty()) {
            SeniorCard(
                containerColor = BackupDesign.ErrorContainer,
                borderColor = BackupDesign.Error
            ) {
                Text(
                    text = "확인이 필요한 항목 안내 (${issueItems.size}개)",
                    style = MaterialTheme.typography.titleMedium,
                    color = BackupDesign.Error
                )
                Spacer(modifier = Modifier.height(8.dp))
                issueItems.take(5).forEach { item ->
                    val statusTag = if (item.status == MediaStatus.UNAVAILABLE) "[만료/미리보기]" else "[전송 실패]"
                    Text(
                        text = "• $statusTag ${item.fileName}: ${item.failureReason ?: "다시 시도가 필요합니다."}",
                        fontSize = 17.sp,
                        lineHeight = 24.sp,
                        color = BackupDesign.TextPrimary
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                }
                if (issueItems.size > 5) {
                    Text(
                        text = "외 ${issueItems.size - 5}개 항목이 더 있습니다.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        }

        // 실패한 사진이 있을 때 재시도 버튼 활성화
        if (job.failedCount > 0) {
            BackupPrimaryButton(
                text = "실패한 사진 다시 백업하기 (${job.failedCount}개)",
                leadingIcon = Icons.Outlined.Refresh,
                onClick = onRetryFailedClick
            )
        }

        BackupPrimaryButton(
            text = "Google 포토 열기",
            leadingIcon = Icons.Outlined.OpenInNew,
            onClick = onOpenGooglePhotosClick
        )

        BackupSecondaryButton(
            text = "처음 화면으로 돌아가기",
            leadingIcon = Icons.Outlined.Home,
            onClick = onBackToHomeClick
        )

        Spacer(modifier = Modifier.height(12.dp))
    }
}

@Composable
private fun ResultLine(
    label: String,
    value: String,
    isErrorHighlight: Boolean = false
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            fontSize = 18.sp,
            color = BackupDesign.TextSecondary
        )
        Text(
            text = value,
            fontSize = 21.sp,
            fontWeight = FontWeight.Bold,
            color = if (isErrorHighlight) BackupDesign.Error else BackupDesign.TextPrimary
        )
    }
}
