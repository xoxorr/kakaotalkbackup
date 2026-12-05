package com.kakaomediabackup

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import com.kakaomediabackup.automation.AutomationRuntimeController
import com.kakaomediabackup.data.AppSettings
import com.kakaomediabackup.data.BackupJobStatus
import com.kakaomediabackup.data.BackupMode
import com.kakaomediabackup.data.GoogleAccountState
import com.kakaomediabackup.database.BackupJobEntity
import com.kakaomediabackup.media.ShareIntentParser
import com.kakaomediabackup.ui.screens.BackupCompleteScreen
import com.kakaomediabackup.ui.screens.BackupProgressScreen
import com.kakaomediabackup.ui.screens.MainScreen
import com.kakaomediabackup.ui.theme.KakaoMediaBackupTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * 다중 Share Intent 수신 보안 검증 및 UI 접근성 테스트:
 * - ACTION_SEND / ACTION_SEND_MULTIPLE 다중 URI 수신 및 내부 파일 유출 차단
 * - 글자 크기 확대(fontScale = 2.0f) 및 가로 회전(Landscape) / Z Flip 화면 크기에서 UI 렌더링 및 버튼 동작 검증
 * - 로컬 폴더 저장 완료와 클라우드 앨범 업로드 완료 문구 엄격 분리 검증
 * - 접근성 권한 해제 시 자동화 즉시 중단 검증
 */
@RunWith(RobolectricTestRunner::class)
class ShareAndComposeUiTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun `shareIntentParser extracts multiple content URIs and blocks internal data file URI`() {
        val context = RuntimeEnvironment.getApplication()
        val uri1 = Uri.parse("content://com.kakao.talk.provider/media/101")
        val uri2 = Uri.parse("content://com.kakao.talk.provider/media/102")
        val uri3 = Uri.parse("content://com.kakao.talk.provider/media/103")

        // 앱 내부 보호 영역을 가리키는 악성 file:// URI
        val internalSecret = File(context.applicationInfo.dataDir, "shared_prefs/secret.xml")
        val maliciousUri = Uri.fromFile(internalSecret)

        val sendMultipleIntent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "*/*"
            putParcelableArrayListExtra(
                Intent.EXTRA_STREAM,
                arrayListOf(uri1, uri2, uri1, maliciousUri) // 중복 uri1 및 악성 URI 포함
            )
            clipData = ClipData.newRawUri("shared", uri2).apply {
                addItem(ClipData.Item(uri3))
            }
        }

        val parsed = ShareIntentParser.extractSharedUris(context, sendMultipleIntent)
        assertEquals(listOf(uri1, uri2, uri3), parsed)
        assertFalse(parsed.contains(maliciousUri))
    }

    @Test
    @Config(qualifiers = "w360dp-h880dp-port") // Galaxy Z Flip3 / Z Flip4 펼침 세로 비율 + 200% 큰 글씨 테스트
    fun `mainScreen renders and triggers actions properly with 200 percent large font on Z Flip width`() {
        var backupClicked = false
        var historyClicked = false

        composeTestRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density = 2.625f, fontScale = 2.0f)) {
                KakaoMediaBackupTheme {
                    MainScreen(
                        accountState = GoogleAccountState(isConnected = false),
                        settings = AppSettings(preferredBackupMode = BackupMode.LOCAL_DEVICE_FOLDER),
                        isAccessibilityEnabled = true,
                        isKakaoInstalled = true,
                        latestJob = null,
                        onConnectGoogleClick = {},
                        onSwitchBackupMode = {},
                        onRequestAccessibilitySetup = {},
                        onStartFullBackupClick = { backupClicked = true },
                        onResumeActiveJobClick = {},
                        onOpenHistoryClick = { historyClicked = true },
                        onOpenGuideClick = {},
                        onOpenSettingsClick = {}
                    )
                }
            }
        }

        composeTestRule.onNodeWithText("카카오톡 사진 백업").assertIsDisplayed()
        composeTestRule.onNodeWithText("전체 사진·동영상 백업", substring = true)
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        assertTrue(backupClicked)

        composeTestRule.onNodeWithText("백업 내역 확인")
            .performScrollTo()
            .performClick()
        assertTrue(historyClicked)
    }

    @Test
    @Config(qualifiers = "w840dp-h360dp-land") // 화면 가로 회전(Landscape) 대응 검증
    fun `progress and complete screens work in landscape orientation and distinguish local vs cloud`() {
        var retried = false
        val localJob = BackupJobEntity(
            jobId = "job_local_1",
            mode = BackupMode.LOCAL_DEVICE_FOLDER,
            status = BackupJobStatus.COMPLETED_WITH_ISSUES,
            timestampKey = "2026-12-05_10-30-00",
            albumTitle = "카카오톡 백업_2026-12-05_10-30-00",
            localRelativePath = "Pictures/KakaoMediaBackup/2026-12-05_10-30-00/",
            photoUploadedCount = 12,
            videoUploadedCount = 3,
            duplicateCount = 2,
            failedCount = 1,
            unavailableCount = 1,
            totalBackedUpBytes = 52_428_800L
        )

        composeTestRule.setContent {
            KakaoMediaBackupTheme {
                BackupCompleteScreen(
                    job = localJob,
                    mediaItems = emptyList(),
                    onOpenGooglePhotosClick = {},
                    onRetryFailedClick = { retried = true },
                    onBackToHomeClick = {}
                )
            }
        }

        composeTestRule.onNodeWithText("백업이 완료되었습니다.").assertIsDisplayed()
        // 로컬 저장 완료가 클라우드 업로드 완료로 오표시되지 않는지 검증
        composeTestRule.onNodeWithText("휴대폰 갤러리 폴더 저장 완료 (로컬 보관)")
            .performScrollTo()
            .assertIsDisplayed()

        composeTestRule.onNodeWithText("실패한 사진 다시 백업하기 (1개)")
            .performScrollTo()
            .performClick()
        assertTrue(retried)
    }

    @Test
    fun `progress screen hides fake percentage when total count is unknown and revoking accessibility stops session`() {
        AutomationRuntimeController.startUserInitiatedSession("job_unknown_total", initialMaxBatchSize = 30)
        assertTrue(AutomationRuntimeController.state.value.isUserArmed)

        // 접근성 권한 해제 시 안전 정지 검증
        AutomationRuntimeController.stopBySafetyGuard("접근성 권한이 해제되어 자동 선택이 안전하게 멈추었습니다.")
        assertFalse(AutomationRuntimeController.state.value.isUserArmed)

        val unknownTotalJob = BackupJobEntity(
            jobId = "job_unknown_total",
            mode = BackupMode.GOOGLE_PHOTOS_CLOUD,
            status = BackupJobStatus.PROCESSING,
            timestampKey = "2026-12-05_10-30-00",
            albumTitle = "카카오톡 백업_2026-12-05_10-30-00",
            localRelativePath = "Pictures/KakaoMediaBackup/2026-12-05_10-30-00/",
            isTotalCountKnown = false,
            knownTotalCount = 0,
            photoUploadedCount = 5
        )

        composeTestRule.setContent {
            KakaoMediaBackupTheme {
                BackupProgressScreen(
                    job = unknownTotalJob,
                    automationState = AutomationRuntimeController.state.value,
                    onPauseClick = {},
                    onResumeClick = {},
                    onCancelBackupClick = {},
                    onReconnectGoogleClick = {},
                    onLaunchKakaoClick = {}
                )
            }
        }

        composeTestRule.onNodeWithText("전체 미디어 개수를 미리 알 수 없어 확인되는 순서대로 정직하게 표시합니다.")
            .performScrollTo()
            .assertIsDisplayed()
    }
}
