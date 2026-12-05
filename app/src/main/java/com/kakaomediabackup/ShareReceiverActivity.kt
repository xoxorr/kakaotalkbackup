package com.kakaomediabackup

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.kakaomediabackup.automation.AutomationRuntimeController
import com.kakaomediabackup.data.BackupMode
import com.kakaomediabackup.media.ShareIntentParser
import com.kakaomediabackup.ui.components.BackupPrimaryButton
import com.kakaomediabackup.ui.theme.BackupDesign
import com.kakaomediabackup.ui.theme.KakaoMediaBackupTheme
import com.kakaomediabackup.worker.BackupUploadWorker
import kotlinx.coroutines.launch

/**
 * 카카오톡 및 타 앱에서 공유(ACTION_SEND, ACTION_SEND_MULTIPLE)로 전달된 사진·동영상을 수신하는 액티비티.
 *
 * - 전달된 Content URI의 임시 읽기 권한이 살아있는 즉시 내부 임시 저장소로 무변환 확보한다.
 * - 자동화 수집 세션이 진행 중이면 배치 확보 후 즉시 카카오톡으로 복귀하여 다음 사진·동영상을 이어서 수집한다.
 * - 수동 공유이면 MainActivity의 백업 진행 화면을 열어 실시간 진행 상태를 보여 준다.
 */
class ShareReceiverActivity : ComponentActivity() {

    private var statusMessage by mutableStateOf("카카오톡에서 보낸 사진과 동영상을 안전하게 받고 있어요...")
    private var errorOccurred by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            KakaoMediaBackupTheme {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(BackupDesign.Background)
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    if (!errorOccurred) {
                        CircularProgressIndicator(
                            color = BackupDesign.Success,
                            modifier = Modifier.size(56.dp)
                        )
                        Spacer(modifier = Modifier.height(20.dp))
                    }
                    Text(
                        text = statusMessage,
                        style = MaterialTheme.typography.titleLarge,
                        textAlign = TextAlign.Center
                    )
                    if (errorOccurred) {
                        Spacer(modifier = Modifier.height(24.dp))
                        BackupPrimaryButton(
                            text = "확인",
                            onClick = { finish() }
                        )
                    }
                }
            }
        }

        if (savedInstanceState == null) {
            processIncomingShareIntent(intent)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        processIncomingShareIntent(intent)
    }

    private fun processIncomingShareIntent(incomingIntent: Intent?) {
        val uris = ShareIntentParser.extractSharedUris(this, incomingIntent)
        if (uris.isEmpty()) {
            errorOccurred = true
            statusMessage = "전달된 사진이나 동영상을 찾을 수 없습니다. 카카오톡에서 사진을 선택한 뒤 다시 공유해 주세요."
            return
        }

        val container = (application as KakaoMediaBackupApp).container
        statusMessage = "사진·동영상 ${uris.size}개의 원본을 확인하고 안전하게 보관하고 있어요..."

        lifecycleScope.launch {
            val settings = container.settingsRepository.getCurrentSettings()
            val account = container.googleAuthManager.accountState.value
            val effectiveMode = if (settings.preferredBackupMode == BackupMode.GOOGLE_PHOTOS_CLOUD && account.isConnected) {
                BackupMode.GOOGLE_PHOTOS_CLOUD
            } else {
                BackupMode.LOCAL_DEVICE_FOLDER
            }

            val job = container.backupRepository.getOrCreateTargetJobForIncomingShare(
                fallbackMode = effectiveMode,
                duplicatePolicy = settings.duplicatePolicy,
                batchSize = uris.size
            )

            val summary = container.backupRepository.ingestSharedUris(job.jobId, uris)

            if (!summary.storageShortageDetected && summary.pendingDuplicateChoiceCount == 0) {
                BackupUploadWorker.enqueue(
                    context = applicationContext,
                    jobId = job.jobId,
                    mode = job.mode,
                    wifiOnly = settings.wifiOnlyUpload
                )
            }

            val isAutomationActive = AutomationRuntimeController.isActivelyCollectingForJob(job.jobId) &&
                summary.pendingDuplicateChoiceCount == 0 &&
                !summary.storageShortageDetected

            if (isAutomationActive) {
                // 자동화 수집 중에는 액티비티를 닫아 바로 아래 카카오톡 모아보기 화면으로 돌아가 다음 배치 선택을 이어간다.
                finish()
            } else {
                val mainIntent = Intent(this@ShareReceiverActivity, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                    putExtra(MainActivity.EXTRA_OPEN_JOB_ID, job.jobId)
                }
                startActivity(mainIntent)
                finish()
            }
        }
    }
}
