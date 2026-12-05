package com.kakaomediabackup.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.kakaomediabackup.KakaoMediaBackupApp
import com.kakaomediabackup.automation.AutomationRuntimeController
import com.kakaomediabackup.worker.BackupUploadWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 상단 알림바의 '백업 중단하기' 버튼 클릭 시 자동화 및 백그라운드 업로드를 즉시 안전 중단하는 리시버.
 */
class BackupControlReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val jobId = intent.getStringExtra(EXTRA_JOB_ID)
            ?: AutomationRuntimeController.state.value.activeJobId

        val pendingResult = goAsync()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        scope.launch {
            try {
                val app = context.applicationContext as? KakaoMediaBackupApp
                when (action) {
                    ACTION_STOP_BACKUP -> {
                        AutomationRuntimeController.stopImmediately()
                        if (!jobId.isNullOrBlank()) {
                            BackupUploadWorker.cancelForJob(context, jobId)
                            app?.container?.backupRepository?.cancelJob(jobId)
                        }
                    }
                    ACTION_PAUSE_BACKUP -> {
                        AutomationRuntimeController.pauseSession()
                        if (!jobId.isNullOrBlank()) {
                            BackupUploadWorker.cancelForJob(context, jobId)
                            app?.container?.backupRepository?.pauseJob(jobId)
                        }
                    }
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        const val ACTION_STOP_BACKUP = "com.kakaomediabackup.ACTION_STOP_BACKUP"
        const val ACTION_PAUSE_BACKUP = "com.kakaomediabackup.ACTION_PAUSE_BACKUP"
        const val EXTRA_JOB_ID = "extra_job_id"
    }
}
