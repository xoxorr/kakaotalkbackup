package com.kakaomediabackup.worker

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.kakaomediabackup.KakaoMediaBackupApp
import com.kakaomediabackup.MainActivity
import com.kakaomediabackup.R
import com.kakaomediabackup.automation.AutomationRuntimeController
import com.kakaomediabackup.backup.BackupOrchestrator
import com.kakaomediabackup.data.BackupMode
import com.kakaomediabackup.service.BackupControlReceiver
import java.util.concurrent.TimeUnit

/**
 * WorkManager 백그라운드 업로드 워커.
 *
 * - 앱이 화면 뒤로 가거나 기기가 재부팅되어도 남은 미디어를 안전하게 백업한다.
 * - 알림창에 진행 상태와 함께 '백업 즉시 중단' 버튼을 상시 제공한다.
 */
class BackupUploadWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val jobId = inputData.getString(KEY_JOB_ID) ?: return Result.failure()
        val app = applicationContext as? KakaoMediaBackupApp ?: return Result.failure()
        val container = app.container

        runCatching {
            setForeground(buildForegroundInfo(jobId, "사진과 동영상을 안전하게 백업하고 있어요."))
        }

        val isAutomationRunning = AutomationRuntimeController.isActivelyCollectingForJob(jobId)

        val outcome = container.backupOrchestrator.executeBackupJob(
            jobId = jobId,
            isAutomationStillCollecting = isAutomationRunning,
            onItemProgress = { completedCount, fileName ->
                runCatching {
                    setForeground(
                        buildForegroundInfo(
                            jobId = jobId,
                            contentText = "완료 ${completedCount}개 · 현재: $fileName"
                        )
                    )
                }
            }
        )

        return when (outcome) {
            is BackupOrchestrator.ExecutionOutcome.Completed -> Result.success()
            is BackupOrchestrator.ExecutionOutcome.PausedOrCancelled -> Result.success()
            is BackupOrchestrator.ExecutionOutcome.AuthRequired -> Result.failure()
            is BackupOrchestrator.ExecutionOutcome.QuotaExceeded -> Result.failure()
            is BackupOrchestrator.ExecutionOutcome.TransientRetryNeeded -> {
                if (runAttemptCount < 5) Result.retry() else Result.failure()
            }
        }
    }

    private fun buildForegroundInfo(jobId: String, contentText: String): ForegroundInfo {
        ensureNotificationChannel(applicationContext)

        val openAppIntent = Intent(applicationContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPendingIntent = PendingIntent.getActivity(
            applicationContext,
            100,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(applicationContext, BackupControlReceiver::class.java).apply {
            action = BackupControlReceiver.ACTION_STOP_BACKUP
            putExtra(BackupControlReceiver.EXTRA_JOB_ID, jobId)
        }
        val stopPendingIntent = PendingIntent.getBroadcast(
            applicationContext,
            101,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_cloud_backup)
            .setContentTitle("카카오톡 사진 백업 진행 중")
            .setContentText(contentText)
            .setProgress(0, 0, true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openPendingIntent)
            .setOngoing(true)
            .addAction(0, "백업 중단하기", stopPendingIntent)
            .build()

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    companion object {
        const val KEY_JOB_ID = "key_backup_job_id"
        private const val CHANNEL_ID = "kakao_media_backup_progress"
        private const val NOTIFICATION_ID = 4102

        fun ensureNotificationChannel(context: Context) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "사진·동영상 백업 진행 안내",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "백업 진행 상황과 즉시 중단 버튼을 표시합니다."
                }
                nm.createNotificationChannel(channel)
            }
        }

        /**
         * 백업 모드 및 Wi-Fi 전용 설정에 맞는 제약조건으로 WorkManager 백업 작업을 예약한다.
         */
        fun enqueue(
            context: Context,
            jobId: String,
            mode: BackupMode,
            wifiOnly: Boolean,
            replaceExisting: Boolean = false
        ) {
            val networkType = when (mode) {
                BackupMode.LOCAL_DEVICE_FOLDER -> NetworkType.NOT_REQUIRED
                BackupMode.GOOGLE_PHOTOS_CLOUD -> {
                    if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED
                }
            }

            val constraints = Constraints.Builder()
                .setRequiredNetworkType(networkType)
                .build()

            val request = OneTimeWorkRequestBuilder<BackupUploadWorker>()
                .setInputData(workDataOf(KEY_JOB_ID to jobId))
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
                .addTag("backup_job_$jobId")
                .build()

            val policy = if (replaceExisting) {
                ExistingWorkPolicy.REPLACE
            } else {
                ExistingWorkPolicy.APPEND_OR_REPLACE
            }

            WorkManager.getInstance(context).enqueueUniqueWork(
                uniqueWorkName(jobId),
                policy,
                request
            )
        }

        fun cancelForJob(context: Context, jobId: String) {
            WorkManager.getInstance(context).cancelUniqueWork(uniqueWorkName(jobId))
        }

        fun uniqueWorkName(jobId: String): String = "kakao_backup_work_$jobId"
    }
}
