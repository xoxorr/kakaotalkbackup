package com.kakaomediabackup

import android.app.Application
import android.content.Context
import com.kakaomediabackup.auth.GoogleAuthManager
import com.kakaomediabackup.auth.SecureTokenStore
import com.kakaomediabackup.backup.BackupOrchestrator
import com.kakaomediabackup.database.AppDatabase
import com.kakaomediabackup.media.LocalMediaStoreSaver
import com.kakaomediabackup.media.StagingFileManager
import com.kakaomediabackup.network.GooglePhotosApiClient
import com.kakaomediabackup.repository.BackupRepository
import com.kakaomediabackup.repository.SettingsRepository
import com.kakaomediabackup.worker.BackupUploadWorker

/**
 * 애플리케이션 전역 의존성 컨테이너.
 */
class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    val database: AppDatabase by lazy { AppDatabase.getInstance(appContext) }
    val settingsRepository: SettingsRepository by lazy { SettingsRepository(appContext) }
    val stagingFileManager: StagingFileManager by lazy { StagingFileManager(appContext) }
    val localMediaStoreSaver: LocalMediaStoreSaver by lazy { LocalMediaStoreSaver(appContext) }
    val secureTokenStore: SecureTokenStore by lazy { SecureTokenStore(appContext) }
    val googleAuthManager: GoogleAuthManager by lazy { GoogleAuthManager(appContext, secureTokenStore) }
    val photosApiClient: GooglePhotosApiClient by lazy { GooglePhotosApiClient() }

    val backupRepository: BackupRepository by lazy {
        BackupRepository(
            backupDao = database.backupDao(),
            stagingFileManager = stagingFileManager,
            settingsRepository = settingsRepository
        )
    }

    val backupOrchestrator: BackupOrchestrator by lazy {
        BackupOrchestrator(
            backupDao = database.backupDao(),
            backupRepository = backupRepository,
            authTokenProvider = googleAuthManager,
            photosApiClient = photosApiClient,
            localMediaStoreSaver = localMediaStoreSaver
        )
    }
}

class KakaoMediaBackupApp : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        BackupUploadWorker.ensureNotificationChannel(this)
    }
}
