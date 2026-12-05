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
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.LinkOff
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.kakaomediabackup.data.AppSettings
import com.kakaomediabackup.data.BackupMode
import com.kakaomediabackup.data.DuplicatePolicy
import com.kakaomediabackup.data.GoogleAccountState
import com.kakaomediabackup.data.TempFileCleanupPolicy
import com.kakaomediabackup.ui.components.BackupDangerButton
import com.kakaomediabackup.ui.components.BackupSecondaryButton
import com.kakaomediabackup.ui.components.SeniorCard
import com.kakaomediabackup.ui.theme.BackupDesign
import com.kakaomediabackup.util.FormatUtils

/**
 * 설정 화면.
 * 백업 모드 선택, Google 계정 연결/해제, 중복 파일 처리 방식, Wi-Fi 전용 설정,
 * 임시 파일 안전 삭제 정책 및 접근성 권한 관리 기능을 제공한다.
 */
@Composable
fun SettingsScreen(
    settings: AppSettings,
    accountState: GoogleAccountState,
    isAccessibilityEnabled: Boolean,
    currentStagingBytes: Long,
    onSelectBackupMode: (BackupMode) -> Unit,
    onSelectDuplicatePolicy: (DuplicatePolicy) -> Unit,
    onToggleWifiOnly: (Boolean) -> Unit,
    onSelectCleanupPolicy: (TempFileCleanupPolicy) -> Unit,
    onConnectGoogleClick: () -> Unit,
    onDisconnectGoogleClick: () -> Unit,
    onOpenAccessibilitySettingsClick: () -> Unit,
    onBackHomeClick: () -> Unit
) {
    val horizontalPad = BackupDesign.adaptiveHorizontalPadding()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BackupDesign.Background)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = horizontalPad, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        Text(
            text = "백업 환경 설정",
            style = MaterialTheme.typography.headlineLarge,
            modifier = Modifier.semantics { heading() }
        )

        // 1. 백업 저장 방식 선택
        SeniorCard {
            Text(
                text = "백업 저장 방식",
                style = MaterialTheme.typography.titleLarge
            )
            Spacer(modifier = Modifier.height(10.dp))

            RadioOptionRow(
                title = "Google 포토 클라우드 앨범 백업 (권장)",
                description = "Google 포토에 날짜별 앨범을 자동으로 만들고 직접 업로드합니다.",
                selected = settings.preferredBackupMode == BackupMode.GOOGLE_PHOTOS_CLOUD,
                onClick = { onSelectBackupMode(BackupMode.GOOGLE_PHOTOS_CLOUD) }
            )
            Spacer(modifier = Modifier.height(10.dp))
            RadioOptionRow(
                title = "무료 휴대폰 갤러리 폴더 저장",
                description = "로그인 없이 휴대폰 내부(Pictures/KakaoMediaBackup)에 날짜별 폴더로 저장합니다.",
                selected = settings.preferredBackupMode == BackupMode.LOCAL_DEVICE_FOLDER,
                onClick = { onSelectBackupMode(BackupMode.LOCAL_DEVICE_FOLDER) }
            )
        }

        // 2. Google 계정 관리
        SeniorCard {
            Text(
                text = "Google 계정 관리",
                style = MaterialTheme.typography.titleLarge
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = if (accountState.isConnected) {
                    "현재 연결됨: ${accountState.email ?: "Google 계정"}"
                } else {
                    accountState.statusMessage
                },
                style = MaterialTheme.typography.bodyLarge
            )
            Spacer(modifier = Modifier.height(12.dp))
            if (accountState.isConnected) {
                BackupDangerButton(
                    text = "Google 계정 연결 해제",
                    leadingIcon = Icons.Outlined.LinkOff,
                    onClick = onDisconnectGoogleClick
                )
            } else {
                BackupSecondaryButton(
                    text = "Google 계정 연결하기",
                    leadingIcon = Icons.Outlined.AccountCircle,
                    onClick = onConnectGoogleClick
                )
            }
        }

        // 3. 중복 사진 처리 방식
        SeniorCard {
            Text(
                text = "이전에 백업한 중복 사진 처리",
                style = MaterialTheme.typography.titleLarge
            )
            Spacer(modifier = Modifier.height(10.dp))

            RadioOptionRow(
                title = "중복 파일은 건너뛰기 (앨범 등록 유지)",
                description = "똑같은 파일(SHA-256 일치)은 다시 올리지 않고 시간과 데이터를 아낍니다.",
                selected = settings.duplicatePolicy == DuplicatePolicy.SKIP_UPLOAD_KEEP_ALBUM_LINK,
                onClick = { onSelectDuplicatePolicy(DuplicatePolicy.SKIP_UPLOAD_KEEP_ALBUM_LINK) }
            )
            Spacer(modifier = Modifier.height(10.dp))
            RadioOptionRow(
                title = "발견될 때마다 나에게 물어보기",
                description = "중복된 사진이 있으면 건너뛸지 다시 올릴지 큰 버튼으로 여쭤봅니다.",
                selected = settings.duplicatePolicy == DuplicatePolicy.ASK_EVERY_TIME,
                onClick = { onSelectDuplicatePolicy(DuplicatePolicy.ASK_EVERY_TIME) }
            )
            Spacer(modifier = Modifier.height(10.dp))
            RadioOptionRow(
                title = "중복 파일도 매번 새로 백업하기",
                description = "이전 기록과 상관없이 선택한 모든 파일을 다시 저장합니다.",
                selected = settings.duplicatePolicy == DuplicatePolicy.REUPLOAD_ALL,
                onClick = { onSelectDuplicatePolicy(DuplicatePolicy.REUPLOAD_ALL) }
            )
        }

        // 4. 네트워크 및 접근성 설정
        SeniorCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Wi-Fi 연결 시에만 클라우드 업로드",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "켜 두면 휴대폰 데이터 요금을 쓰지 않고 와이파이에서만 Google 포토에 올립니다.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                Switch(
                    checked = settings.wifiOnlyUpload,
                    onCheckedChange = onToggleWifiOnly
                )
            }

            if (com.kakaomediabackup.BuildConfig.ENABLE_ACCESSIBILITY_AUTOMATION) {
                Spacer(modifier = Modifier.height(14.dp))
                HorizontalDivider(color = BackupDesign.Border)
                Spacer(modifier = Modifier.height(14.dp))

                Text(
                    text = if (isAccessibilityEnabled) {
                        "자동 선택 접근성 권한: 현재 켜져 있습니다"
                    } else {
                        "자동 선택 접근성 권한: 현재 꺼져 있습니다"
                    },
                    style = MaterialTheme.typography.titleMedium
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "권한을 끄고 싶으시거나 다시 켜시려면 아래 버튼을 눌러 시스템 접근성 설정을 여세요.",
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(modifier = Modifier.height(12.dp))
                BackupSecondaryButton(
                    text = "시스템 접근성 권한 설정 열기",
                    leadingIcon = Icons.Outlined.TouchApp,
                    onClick = onOpenAccessibilitySettingsClick
                )
            }
        }

        // 5. 임시 파일 삭제 정책 안내 (명세 12번 보안 요구사항)
        SeniorCard {
            Text(
                text = "임시 보관 파일 안전 삭제 정책",
                style = MaterialTheme.typography.titleLarge
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "현재 임시 보관 사용량: ${FormatUtils.formatBytes(currentStagingBytes)}\n" +
                    "백업 성공이 완전히 확인되기 전이거나 전송 실패한 파일은 재시도를 위해 절대 미리 삭제하지 않습니다.",
                style = MaterialTheme.typography.bodyMedium
            )
            Spacer(modifier = Modifier.height(12.dp))

            RadioOptionRow(
                title = "백업 성공 검증 즉시 자동 삭제 (권장)",
                description = "휴대폰 용량을 차지하지 않도록 백업 확인 직후 임시 복사본만 정리합니다.",
                selected = settings.tempCleanupPolicy == TempFileCleanupPolicy.IMMEDIATE_AFTER_VERIFIED_SUCCESS,
                onClick = { onSelectCleanupPolicy(TempFileCleanupPolicy.IMMEDIATE_AFTER_VERIFIED_SUCCESS) }
            )
            Spacer(modifier = Modifier.height(10.dp))
            RadioOptionRow(
                title = "백업 성공 후 24시간 뒤 삭제",
                description = "백업 완료 후 하루 동안 임시 복사본을 유지한 뒤 정리합니다.",
                selected = settings.tempCleanupPolicy == TempFileCleanupPolicy.KEEP_FOR_24_HOURS,
                onClick = { onSelectCleanupPolicy(TempFileCleanupPolicy.KEEP_FOR_24_HOURS) }
            )
        }

        // 6. 앱 및 개발자 안내
        SeniorCard {
            Text(
                text = "앱 및 제작자 정보",
                style = MaterialTheme.typography.titleLarge
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "버전: ${com.kakaomediabackup.BuildConfig.VERSION_NAME}\n" +
                    "제작자: xoxorr (github.com/xoxorr)\n" +
                    "문의 이메일: ttktk0610@gmail.com",
                style = MaterialTheme.typography.bodyMedium
            )
        }

        BackupSecondaryButton(
            text = "홈 화면으로 돌아가기",
            leadingIcon = Icons.Outlined.Home,
            onClick = onBackHomeClick
        )

        Spacer(modifier = Modifier.height(12.dp))
    }
}

@Composable
private fun RadioOptionRow(
    title: String,
    description: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(
                selected = selected,
                onClick = onClick,
                role = Role.RadioButton
            )
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.Top
    ) {
        RadioButton(
            selected = selected,
            onClick = null,
            modifier = Modifier.padding(top = 2.dp)
        )
        Column(modifier = Modifier.padding(start = 10.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = description,
                style = MaterialTheme.typography.bodyMedium
            )
        }
    }
}
