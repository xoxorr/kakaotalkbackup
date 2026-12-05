package com.kakaomediabackup.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.kakaomediabackup.ui.components.BackupPrimaryButton
import com.kakaomediabackup.ui.components.BackupSecondaryButton
import com.kakaomediabackup.ui.components.SeniorCard
import com.kakaomediabackup.ui.theme.BackupDesign

/**
 * 50~80대 중장년·고령층 눈높이에 맞춘 쉬운 한국어 사용 방법 안내 화면.
 * Google 포토 앱의 기기 폴더 자동 백업 켜는 방법과 만료된 미디어 안내를 포함한다.
 */
@Composable
fun GuideScreen(
    onOpenGooglePhotosAppClick: () -> Unit,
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
            text = "쉬운 사용 방법",
            style = MaterialTheme.typography.headlineLarge,
            modifier = Modifier.semantics { heading() }
        )

        SeniorCard {
            Text(
                text = "1단계. 자동 백업으로 한 번에 모으기",
                style = MaterialTheme.typography.titleLarge
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "1) 처음 한 번만 Google 계정을 연결하거나 '무료 휴대폰 폴더 저장'을 선택하세요.\n" +
                    "2) '자동 선택 권한'을 켜 주세요.\n" +
                    "3) 노란색 '전체 사진·동영상 백업' 버튼 하나만 누르면 카카오톡을 열어 사진과 동영상을 순서대로 모아 백업합니다.\n" +
                    "4) 원하실 때 언제든 상단 알림이나 화면에서 '백업 중단하기'로 바로 멈출 수 있습니다.",
                style = MaterialTheme.typography.bodyLarge
            )
        }

        SeniorCard {
            Text(
                text = "2단계. 원하는 채팅방만 직접 골라 보내기",
                style = MaterialTheme.typography.titleLarge
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "접근성 권한을 켜지 않아도 사용할 수 있어요!\n" +
                    "1) 카카오톡 채팅방 오른쪽 위 메뉴(≡)를 누르세요.\n" +
                    "2) '사진/동영상'에 들어가 원하는 사진을 길게 눌러 여러 장 선택하세요.\n" +
                    "3) 왼쪽 아래 '공유' 버튼을 누르고 '사진·동영상 안전 백업' 아이콘을 누르면 즉시 백업됩니다.",
                style = MaterialTheme.typography.bodyLarge
            )
        }

        SeniorCard(
            containerColor = BackupDesign.SuccessContainer,
            borderColor = BackupDesign.Success
        ) {
            Text(
                text = "꿀팁: 무료 휴대폰 폴더 저장 시 Google 포토 자동 백업 켜기",
                style = MaterialTheme.typography.titleLarge
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "무료 휴대폰 폴더 모드는 휴대폰 내부 'Pictures/KakaoMediaBackup' 폴더에 원본을 저장합니다.\n\n" +
                    "이 폴더를 Google 클라우드에도 자동으로 올리시려면:\n" +
                    "1) 아래 'Google 포토 앱 열기'를 누르세요.\n" +
                    "2) 하단 '컬렉션(또는 라이브러리)' → '이 기기에 있는 사진'으로 이동하세요.\n" +
                    "3) 'KakaoMediaBackup' 폴더를 눌러 상단 '백업' 스위치를 켜 두세요.",
                style = MaterialTheme.typography.bodyLarge
            )
            Spacer(modifier = Modifier.height(14.dp))
            BackupPrimaryButton(
                text = "Google 포토 앱 열기",
                leadingIcon = Icons.Outlined.OpenInNew,
                onClick = onOpenGooglePhotosAppClick
            )
        }

        SeniorCard {
            Text(
                text = "꼭 알아두세요 (원본 보호 안내)",
                style = MaterialTheme.typography.titleLarge
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = "• 이 앱은 카카오톡의 대화 내용이나 사진을 절대 삭제하거나 수정하지 않습니다.\n" +
                    "• 이미 카카오톡 보관 기간이 지나 '만료된 파일'은 카카오톡 서버에서도 삭제된 상태이므로 복구할 수 없으며, '확인 필요' 개수로 정직하게 안내해 드립니다.",
                style = MaterialTheme.typography.bodyLarge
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
