package com.kakaomediabackup.viewmodel

import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.kakaomediabackup.auth.GoogleAuthManager
import com.kakaomediabackup.automation.AutomationRuntimeController
import com.kakaomediabackup.data.AppSettings
import com.kakaomediabackup.data.BackupJobStatus
import com.kakaomediabackup.data.BackupMode
import com.kakaomediabackup.data.DuplicatePolicy
import com.kakaomediabackup.data.GoogleAccountState
import com.kakaomediabackup.data.MediaStatus
import com.kakaomediabackup.data.TempFileCleanupPolicy
import com.kakaomediabackup.database.BackupJobEntity
import com.kakaomediabackup.database.BackupMediaEntity
import com.kakaomediabackup.media.StagingFileManager
import com.kakaomediabackup.repository.BackupRepository
import com.kakaomediabackup.repository.SettingsRepository
import com.kakaomediabackup.service.KakaoBackupAccessibilityService
import com.kakaomediabackup.util.FormatUtils
import com.kakaomediabackup.worker.BackupUploadWorker
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

import com.kakaomediabackup.BuildConfig
import com.kakaomediabackup.data.AutomationStage
import com.kakaomediabackup.media.DrawerFileMover
import com.kakaomediabackup.repository.DrawerSessionStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

const val DRAWER_JOB_PREFIX = "drawer_"

enum class AppDestination {
    HOME,
    PROGRESS,
    COMPLETE,
    HISTORY,
    GUIDE,
    SETTINGS,
    DRAWER_PROGRESS,
    DRAWER_COMPLETE
}

sealed class UiEffect {
    data class LaunchAuthConsent(val intentSender: IntentSender) : UiEffect()
    data object OpenAccessibilitySettings : UiEffect()
    data object LaunchKakaoTalkApp : UiEffect()
    data object OpenGooglePhotosApp : UiEffect()
    data object OpenAllFilesAccessSettings : UiEffect()
    data object LaunchMultiMediaPicker : UiEffect()
    data class ShowMessageDialog(
        val title: String,
        val message: String,
        val offerLocalModeFallback: Boolean = false
    ) : UiEffect()
}

/**
 * MVVM 메인 뷰모델.
 * 화면 회전 및 Z Flip 폴더블 상태 변경에도 안전하게 백업 상태, 인증 상태, 접근성 권한을 일관되게 유지한다.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModel(
    private val appContext: Context,
    private val backupRepository: BackupRepository,
    private val settingsRepository: SettingsRepository,
    private val googleAuthManager: GoogleAuthManager,
    private val stagingFileManager: StagingFileManager
) : ViewModel() {

    private val _destination = MutableStateFlow(AppDestination.HOME)
    val destination: StateFlow<AppDestination> = _destination.asStateFlow()

    private val _focusedJobId = MutableStateFlow<String?>(null)

    private val _isAccessibilityEnabled = MutableStateFlow(false)
    val isAccessibilityEnabled: StateFlow<Boolean> = _isAccessibilityEnabled.asStateFlow()

    private val _isKakaoInstalled = MutableStateFlow(false)
    val isKakaoInstalled: StateFlow<Boolean> = _isKakaoInstalled.asStateFlow()

    private val _showAccessibilityDisclosure = MutableStateFlow(false)
    val showAccessibilityDisclosure: StateFlow<Boolean> = _showAccessibilityDisclosure.asStateFlow()

    private val drawerStore = DrawerSessionStore(appContext)
    private val drawerMover = DrawerFileMover(appContext)

    private val _hasAllFilesAccess = MutableStateFlow(false)
    val hasAllFilesAccess: StateFlow<Boolean> = _hasAllFilesAccess.asStateFlow()

    private val _drawerFolderName = MutableStateFlow(drawerStore.folderName)
    val drawerFolderName: StateFlow<String> = _drawerFolderName.asStateFlow()

    private val _drawerMoving = MutableStateFlow(false)
    val drawerMoving: StateFlow<Boolean> = _drawerMoving.asStateFlow()

    private val _stagingBytes = MutableStateFlow(0L)
    val stagingBytes: StateFlow<Long> = _stagingBytes.asStateFlow()

    private val _uiEffects = Channel<UiEffect>(Channel.BUFFERED)
    val uiEffects: Flow<UiEffect> = _uiEffects.receiveAsFlow()

    val accountState: StateFlow<GoogleAccountState> = googleAuthManager.accountState

    val settingsState: StateFlow<AppSettings> = settingsRepository.settingsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AppSettings())

    val latestJobState: StateFlow<BackupJobEntity?> = backupRepository.latestJobFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val allJobsState: StateFlow<List<BackupJobEntity>> = backupRepository.allJobsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val automationState: StateFlow<AutomationRuntimeController.AutomationSessionState> =
        AutomationRuntimeController.state

    val focusedJobState: StateFlow<BackupJobEntity?> = _focusedJobId
        .flatMapLatest { jobId ->
            if (jobId.isNullOrBlank()) {
                backupRepository.latestJobFlow
            } else {
                backupRepository.observeJob(jobId)
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val focusedJobMediaState: StateFlow<List<BackupMediaEntity>> = focusedJobState
        .flatMapLatest { job ->
            if (job == null) flowOf(emptyList()) else backupRepository.observeMediaForJob(job.jobId)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        drawerStore.load()?.let { AutomationRuntimeController.restoreDrawerSnapshot(it) }
        refreshEnvironmentStatus()
        // 사진/동영상 전체 화면 백업: 단계가 바뀌면 알맞은 화면으로 이동
        viewModelScope.launch {
            var prevStage: AutomationStage? = null
            AutomationRuntimeController.state.collect { s ->
                if (s.activeJobId?.startsWith(DRAWER_JOB_PREFIX) == true && s.stage != prevStage) {
                    when {
                        s.stage == AutomationStage.COMPLETED && prevStage != null -> _destination.value = AppDestination.DRAWER_COMPLETE
                        s.stage == AutomationStage.STOPPED_BY_SAFETY && prevStage != null -> _destination.value = AppDestination.DRAWER_PROGRESS
                    }
                    prevStage = s.stage
                }
            }
        }
        // 진행 중이던 백업이 완료 상태로 전환되면 진행 화면에서 완료 화면으로 자연스럽게 이동
        viewModelScope.launch {
            focusedJobState.collect { job ->
                if (job != null &&
                    _destination.value == AppDestination.PROGRESS &&
                    job.status in listOf(BackupJobStatus.COMPLETED, BackupJobStatus.COMPLETED_WITH_ISSUES)
                ) {
                    _destination.value = AppDestination.COMPLETE
                }
            }
        }
    }

    /**
     * 액티비티 복귀(onResume) 시 접근성 권한 해제 여부, 카카오톡 설치 여부, 임시 저장소 사용량을 즉시 점검한다.
     */
    fun refreshEnvironmentStatus() {
        val a11yEnabled = FormatUtils.isAccessibilityServiceEnabled(
            appContext,
            KakaoBackupAccessibilityService::class.java
        )
        val previouslyEnabled = _isAccessibilityEnabled.value
        _isAccessibilityEnabled.value = a11yEnabled
        if (!previouslyEnabled && a11yEnabled && _showAccessibilityDisclosure.value) {
            _showAccessibilityDisclosure.value = false
            viewModelScope.launch {
                _uiEffects.send(
                    UiEffect.ShowMessageDialog(
                        title = "✅ 자동 선택 권한이 켜졌어요",
                        message = "이제 '전체 백업 시작' 버튼을 누르시면 자동으로 백업이 진행됩니다."
                    )
                )
            }
        }
        _isKakaoInstalled.value = FormatUtils.isPackageInstalled(appContext, "com.kakao.talk")
        _hasAllFilesAccess.value = drawerMover.hasAllFilesAccess()

        // 도중에 시스템 설정에서 접근성 권한이 해제된 경우 자동화 세션을 즉시 안전 종료
        if (previouslyEnabled && !a11yEnabled && AutomationRuntimeController.state.value.isUserArmed) {
            val runningJobId = AutomationRuntimeController.state.value.activeJobId
            AutomationRuntimeController.stopBySafetyGuard(
                "접근성 권한이 해제되어 자동 선택이 안전하게 멈추었습니다."
            )
            if (!runningJobId.isNullOrBlank()) {
                viewModelScope.launch {
                    backupRepository.pauseJob(
                        runningJobId,
                        "접근성 권한이 해제되어 백업 수집이 잠시 멈추었습니다."
                    )
                }
            }
        }

        viewModelScope.launch {
            _stagingBytes.value = stagingFileManager.calculateTotalStagingBytes()
        }
    }

    fun navigateTo(dest: AppDestination) {
        _destination.value = dest
        if (dest == AppDestination.SETTINGS) {
            viewModelScope.launch {
                _stagingBytes.value = stagingFileManager.calculateTotalStagingBytes()
            }
        }
    }

    fun openJobScreen(job: BackupJobEntity) {
        _focusedJobId.value = job.jobId
        _destination.value = if (job.status in listOf(
                BackupJobStatus.COMPLETED,
                BackupJobStatus.COMPLETED_WITH_ISSUES,
                BackupJobStatus.CANCELLED
            )
        ) {
            AppDestination.COMPLETE
        } else {
            AppDestination.PROGRESS
        }
    }

    fun openJobById(jobId: String) {
        viewModelScope.launch {
            val job = backupRepository.getJobById(jobId) ?: return@launch
            openJobScreen(job)
        }
    }

    /**
     * Google 계정 연결 시작.
     */
    fun startGoogleConnect() {
        viewModelScope.launch {
            when (val step = googleAuthManager.beginInteractiveAuthorization()) {
                is GoogleAuthManager.InteractiveAuthStep.Authorized -> {
                    settingsRepository.setPreferredBackupMode(BackupMode.GOOGLE_PHOTOS_CLOUD)
                    resumeAuthWaitingJobIfAny()
                }
                is GoogleAuthManager.InteractiveAuthStep.LaunchConsentSheet -> {
                    _uiEffects.send(UiEffect.LaunchAuthConsent(step.intentSender))
                }
                is GoogleAuthManager.InteractiveAuthStep.OAuthClientNotConfigured -> {
                    _uiEffects.send(
                        UiEffect.ShowMessageDialog(
                            title = "Google 클라우드 설정 안내",
                            message = step.userMessage,
                            offerLocalModeFallback = true
                        )
                    )
                }
                is GoogleAuthManager.InteractiveAuthStep.Failed -> {
                    _uiEffects.send(
                        UiEffect.ShowMessageDialog(
                            title = "계정 연결 안내",
                            message = step.userMessage,
                            offerLocalModeFallback = true
                        )
                    )
                }
            }
        }
    }

    fun onGoogleConsentResult(resultIntent: Intent?) {
        viewModelScope.launch {
            when (val step = googleAuthManager.handleAuthorizationIntentResult(resultIntent)) {
                is GoogleAuthManager.InteractiveAuthStep.Authorized -> {
                    settingsRepository.setPreferredBackupMode(BackupMode.GOOGLE_PHOTOS_CLOUD)
                    resumeAuthWaitingJobIfAny()
                }
                is GoogleAuthManager.InteractiveAuthStep.OAuthClientNotConfigured -> {
                    _uiEffects.send(
                        UiEffect.ShowMessageDialog(
                            title = "Google 클라우드 설정 안내",
                            message = step.userMessage,
                            offerLocalModeFallback = true
                        )
                    )
                }
                is GoogleAuthManager.InteractiveAuthStep.Failed -> {
                    _uiEffects.send(
                        UiEffect.ShowMessageDialog(
                            title = "계정 연결 확인",
                            message = step.userMessage,
                            offerLocalModeFallback = true
                        )
                    )
                }
                is GoogleAuthManager.InteractiveAuthStep.LaunchConsentSheet -> {
                    _uiEffects.send(UiEffect.LaunchAuthConsent(step.intentSender))
                }
            }
        }
    }

    private suspend fun resumeAuthWaitingJobIfAny() {
        val active = backupRepository.getActiveResumableJob()
        if (active != null && active.status == BackupJobStatus.AUTH_REQUIRED) {
            val settings = settingsRepository.getCurrentSettings()
            backupRepository.resumeJobState(active.jobId)
            BackupUploadWorker.enqueue(
                context = appContext,
                jobId = active.jobId,
                mode = active.mode,
                wifiOnly = settings.wifiOnlyUpload,
                replaceExisting = true
            )
            _focusedJobId.value = active.jobId
            _destination.value = AppDestination.PROGRESS
        }
    }

    fun disconnectGoogleAccount() {
        viewModelScope.launch {
            googleAuthManager.disconnectAccount()
        }
    }

    fun requestAccessibilitySetup() {
        _showAccessibilityDisclosure.value = true
    }

    fun dismissAccessibilityDisclosure() {
        _showAccessibilityDisclosure.value = false
    }

    fun acceptAccessibilityDisclosureAndOpenSettings() {
        _showAccessibilityDisclosure.value = false
        viewModelScope.launch {
            settingsRepository.setAccessibilityDisclosureAccepted(true)
            _uiEffects.send(UiEffect.OpenAccessibilitySettings)
        }
    }

    /**
     * 메인 노란 버튼 '전체 사진·동영상 백업' 클릭 시 실행.
     * 1. 클라우드 모드인데 Google 계정이 연결되지 않았으면 안내
     * 2. 접근성 동의 및 활성화 여부 확인
     * 3. 모든 준비 완료 시 백업 작업 생성 + 자동화 무장 + 카카오톡 실행
     */
    fun onStartFullBackupClicked() {
        viewModelScope.launch {
            refreshEnvironmentStatus()
            val settings = settingsRepository.getCurrentSettings()
            val account = accountState.value

            if (settings.preferredBackupMode == BackupMode.GOOGLE_PHOTOS_CLOUD && !account.isConnected) {
                _uiEffects.send(
                    UiEffect.ShowMessageDialog(
                        title = "Google 계정 연결 또는 무료 폴더 저장 선택",
                        message = "Google 포토 클라우드에 바로 올리시려면 먼저 'Google 계정 연결하기'를 눌러 주세요.\n\n지금 바로 로그인 없이 백업하시려면 아래 '무료 휴대폰 폴더 저장으로 시작'을 선택하시면 됩니다.",
                        offerLocalModeFallback = true
                    )
                )
                return@launch
            }

            if (!BuildConfig.ENABLE_ACCESSIBILITY_AUTOMATION) {
                // Play 프로텍트 호환 에디션(접근성 미포함): 즉시 백업 세션을 준비하고 카카오톡 공유 안내 실행
                launchBackupSession(useAccessibilityAutomation = false)
                return@launch
            }

            if (!settings.accessibilityDisclosureAccepted || !_isAccessibilityEnabled.value) {
                _showAccessibilityDisclosure.value = true
                return@launch
            }

            launchBackupSession(useAccessibilityAutomation = true)
        }
    }

    /**
     * 시스템 다중 사진·동영상 선택기(Photo Picker)를 열어 권한 없이 최대 100개씩 한 번에 백업한다.
     */
    fun onPickFromDeviceGalleryClicked() {
        viewModelScope.launch {
            val settings = settingsRepository.getCurrentSettings()
            if (settings.preferredBackupMode == BackupMode.GOOGLE_PHOTOS_CLOUD && !accountState.value.isConnected) {
                settingsRepository.setPreferredBackupMode(BackupMode.LOCAL_DEVICE_FOLDER)
            }
            _uiEffects.send(UiEffect.LaunchMultiMediaPicker)
        }
    }

    /**
     * 접근성 권한 없이 사용자가 직접 카카오톡 공유하기를 통해 백업하고자 할 때 세션 시작.
     */
    fun startManualShareBackupSession() {
        _showAccessibilityDisclosure.value = false
        viewModelScope.launch {
            val settings = settingsRepository.getCurrentSettings()
            if (settings.preferredBackupMode == BackupMode.GOOGLE_PHOTOS_CLOUD && !accountState.value.isConnected) {
                settingsRepository.setPreferredBackupMode(BackupMode.LOCAL_DEVICE_FOLDER)
            }
            launchBackupSession(useAccessibilityAutomation = false)
        }
    }

    private suspend fun launchBackupSession(useAccessibilityAutomation: Boolean) {
        val settings = settingsRepository.getCurrentSettings()
        val targetMode = if (settings.preferredBackupMode == BackupMode.GOOGLE_PHOTOS_CLOUD && accountState.value.isConnected) {
            BackupMode.GOOGLE_PHOTOS_CLOUD
        } else {
            BackupMode.LOCAL_DEVICE_FOLDER
        }

        val newJob = backupRepository.createNewBackupJob(
            mode = targetMode,
            duplicatePolicy = settings.duplicatePolicy,
            isTotalCountKnown = false
        )

        _focusedJobId.value = newJob.jobId
        _destination.value = AppDestination.PROGRESS

        if (useAccessibilityAutomation && _isAccessibilityEnabled.value) {
            AutomationRuntimeController.startUserInitiatedSession(
                jobId = newJob.jobId,
                initialMaxBatchSize = settings.maxShareBatchSize
            )
        }

        if (_isKakaoInstalled.value) {
            _uiEffects.send(UiEffect.LaunchKakaoTalkApp)
        } else {
            _uiEffects.send(
                UiEffect.ShowMessageDialog(
                    title = "백업 대기 준비 완료",
                    message = "백업 작업이 준비되었습니다. 카카오톡이나 갤러리에서 사진·동영상을 선택한 뒤 '공유 → 사진·동영상 안전 백업'을 눌러 전달해 주세요."
                )
            )
        }
    }

    /**
     * ShareReceiverActivity에서 공유 Intent로 사진·동영상 배치를 수신했을 때 즉시 호출.
     */
    fun handleIncomingSharedUris(uris: List<Uri>, onHandled: (String) -> Unit = {}) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            val settings = settingsRepository.getCurrentSettings()
            val effectiveMode = if (settings.preferredBackupMode == BackupMode.GOOGLE_PHOTOS_CLOUD && accountState.value.isConnected) {
                BackupMode.GOOGLE_PHOTOS_CLOUD
            } else {
                BackupMode.LOCAL_DEVICE_FOLDER
            }

            val job = backupRepository.getOrCreateTargetJobForIncomingShare(
                fallbackMode = effectiveMode,
                duplicatePolicy = settings.duplicatePolicy,
                batchSize = uris.size
            )
            _focusedJobId.value = job.jobId
            _destination.value = AppDestination.PROGRESS

            val summary = backupRepository.ingestSharedUris(job.jobId, uris)

            if (!summary.storageShortageDetected && summary.pendingDuplicateChoiceCount == 0) {
                BackupUploadWorker.enqueue(
                    context = appContext,
                    jobId = job.jobId,
                    mode = job.mode,
                    wifiOnly = settings.wifiOnlyUpload
                )
            }
            onHandled(job.jobId)
        }
    }

    fun resolveDuplicateChoice(jobId: String, reuploadDuplicates: Boolean) {
        viewModelScope.launch {
            val settings = settingsRepository.getCurrentSettings()
            val job = backupRepository.getJobById(jobId) ?: return@launch
            backupRepository.resolvePendingDuplicateDecisions(jobId, reuploadDuplicates)
            BackupUploadWorker.enqueue(
                context = appContext,
                jobId = jobId,
                mode = job.mode,
                wifiOnly = settings.wifiOnlyUpload,
                replaceExisting = true
            )
        }
    }

    fun pauseCurrentJob(jobId: String) {
        viewModelScope.launch {
            AutomationRuntimeController.pauseSession()
            BackupUploadWorker.cancelForJob(appContext, jobId)
            backupRepository.pauseJob(jobId)
        }
    }

    fun resumePausedJob(jobId: String) {
        viewModelScope.launch {
            val job = backupRepository.getJobById(jobId) ?: return@launch
            val settings = settingsRepository.getCurrentSettings()
            backupRepository.resumeJobState(jobId)
            if (AutomationRuntimeController.state.value.activeJobId == jobId) {
                AutomationRuntimeController.resumeSession()
            }
            BackupUploadWorker.enqueue(
                context = appContext,
                jobId = jobId,
                mode = job.mode,
                wifiOnly = settings.wifiOnlyUpload,
                replaceExisting = true
            )
        }
    }

    fun cancelJob(jobId: String) {
        viewModelScope.launch {
            AutomationRuntimeController.stopImmediately()
            BackupUploadWorker.cancelForJob(appContext, jobId)
            backupRepository.cancelJob(jobId)
            _destination.value = AppDestination.HOME
        }
    }

    fun retryFailedItems(jobId: String) {
        viewModelScope.launch {
            val job = backupRepository.getJobById(jobId) ?: return@launch
            val settings = settingsRepository.getCurrentSettings()
            val resetCount = backupRepository.prepareFailedItemsForRetry(jobId)
            if (resetCount > 0) {
                _focusedJobId.value = jobId
                _destination.value = AppDestination.PROGRESS
                BackupUploadWorker.enqueue(
                    context = appContext,
                    jobId = jobId,
                    mode = job.mode,
                    wifiOnly = settings.wifiOnlyUpload,
                    replaceExisting = true
                )
            } else {
                _uiEffects.send(
                    UiEffect.ShowMessageDialog(
                        title = "재시도 안내",
                        message = "다시 업로드할 수 있는 임시 보관 파일이 없습니다. 카카오톡에서 해당 사진을 다시 공유해 주세요."
                    )
                )
            }
        }
    }

    fun setBackupMode(mode: BackupMode) {
        viewModelScope.launch {
            settingsRepository.setPreferredBackupMode(mode)
        }
    }

    fun setDuplicatePolicy(policy: DuplicatePolicy) {
        viewModelScope.launch {
            settingsRepository.setDuplicatePolicy(policy)
        }
    }

    fun setWifiOnlyUpload(wifiOnly: Boolean) {
        viewModelScope.launch {
            settingsRepository.setWifiOnlyUpload(wifiOnly)
        }
    }

    fun setTempCleanupPolicy(policy: TempFileCleanupPolicy) {
        viewModelScope.launch {
            settingsRepository.setTempCleanupPolicy(policy)
            backupRepository.cleanupVerifiedStagingFiles()
            _stagingBytes.value = stagingFileManager.calculateTotalStagingBytes()
        }
    }

    fun requestOpenGooglePhotos() {
        viewModelScope.launch {
            _uiEffects.send(UiEffect.OpenGooglePhotosApp)
        }
    }

    fun requestLaunchKakaoTalk() {
        viewModelScope.launch {
            _uiEffects.send(UiEffect.LaunchKakaoTalkApp)
        }
    }

    /**
     * 현재 작업에서 사용자 중복 결정을 기다리는 항목 개수를 반환한다.
     */
    fun countPendingDuplicateChoices(items: List<BackupMediaEntity>): Int {
        return items.count {
            it.status == MediaStatus.PENDING &&
                it.failureReason == BackupRepository.DUPLICATE_CHOICE_MARKER
        }
    }

    // =============================================================================================
    // 사진/동영상 전체 화면(톡서랍) 300개씩 저장
    // =============================================================================================

    fun startDrawerBackup() {
        viewModelScope.launch {
            refreshEnvironmentStatus()
            if (!_isAccessibilityEnabled.value) {
                _showAccessibilityDisclosure.value = true
                return@launch
            }
            if (!_isKakaoInstalled.value) {
                _uiEffects.send(UiEffect.ShowMessageDialog("카카오톡이 없어요", "이 휴대폰에서 카카오톡을 찾지 못했어요."))
                return@launch
            }
            drawerStore.clear()
            AutomationRuntimeController.startUserInitiatedSession(
                jobId = DRAWER_JOB_PREFIX + System.currentTimeMillis(),
                initialMaxBatchSize = AutomationRuntimeController.MAX_BATCH_LIMIT
            )
            AutomationRuntimeController.updateDrawer {
                it.copy(
                    stage = AutomationStage.WAITING_FOR_DRAWER_SCREEN,
                    drawerStatusText = "카카오톡에서 '사진/동영상' 전체 화면을 열어 주세요."
                )
            }
            drawerStore.save(AutomationRuntimeController.state.value)
            _destination.value = AppDestination.DRAWER_PROGRESS
            _uiEffects.send(UiEffect.LaunchKakaoTalkApp)
        }
    }

    fun resumeDrawerBackup() {
        viewModelScope.launch {
            refreshEnvironmentStatus()
            if (!_isAccessibilityEnabled.value) {
                _showAccessibilityDisclosure.value = true
                return@launch
            }
            AutomationRuntimeController.resumeSession()
            drawerStore.save(AutomationRuntimeController.state.value)
            _destination.value = AppDestination.DRAWER_PROGRESS
            _uiEffects.send(UiEffect.LaunchKakaoTalkApp)
        }
    }

    fun pauseDrawerBackup() {
        AutomationRuntimeController.pauseSession()
        drawerStore.save(AutomationRuntimeController.state.value)
    }

    /** 그만하고 정리하기: 지금까지 저장된 파일을 옮기고 완료 화면으로. */
    fun finishDrawerBackup() {
        viewModelScope.launch {
            AutomationRuntimeController.pauseSession()
            moveDrawerFilesInternal()
            AutomationRuntimeController.completeDrawerSession("여기까지 저장하고 마쳤어요.")
            drawerStore.save(AutomationRuntimeController.state.value)
            _destination.value = AppDestination.DRAWER_COMPLETE
        }
    }

    fun moveDrawerFilesNow() {
        viewModelScope.launch {
            refreshEnvironmentStatus()
            if (!_hasAllFilesAccess.value) {
                _uiEffects.send(UiEffect.OpenAllFilesAccessSettings)
                return@launch
            }
            val moved = moveDrawerFilesInternal()
            _uiEffects.send(
                UiEffect.ShowMessageDialog(
                    "옮기기 끝",
                    if (moved == null) "옮길 수 없었어요. 잠시 뒤 다시 해 주세요." else "새로 옮긴 사진·동영상: ${moved.moved}개\n옮기지 못한 것: ${moved.failed}개"
                )
            )
        }
    }

    private suspend fun moveDrawerFilesInternal(): DrawerFileMover.MoveResult? {
        val st = AutomationRuntimeController.state.value
        if (st.drawerSessionStartMs <= 0L) return null
        _drawerMoving.value = true
        val r = withContext(Dispatchers.IO) {
            runCatching { drawerMover.moveNewFiles(st.drawerSessionStartMs, drawerStore.folderName) }.getOrNull()
        }
        _drawerMoving.value = false
        if (r != null) {
            AutomationRuntimeController.updateDrawer {
                it.copy(
                    drawerMovedCount = it.drawerMovedCount + r.moved,
                    drawerMoveFailedCount = it.drawerMoveFailedCount + r.failed,
                    drawerMoveSkippedNoPermission = r.skippedNoPermission
                )
            }
            drawerStore.save(AutomationRuntimeController.state.value)
        }
        return r
    }

    fun setDrawerFolderName(name: String) {
        drawerStore.folderName = name
        _drawerFolderName.value = drawerStore.folderName
    }

    fun requestAllFilesAccess() {
        viewModelScope.launch { _uiEffects.send(UiEffect.OpenAllFilesAccessSettings) }
    }

    class Factory(
        private val appContext: Context,
        private val backupRepository: BackupRepository,
        private val settingsRepository: SettingsRepository,
        private val googleAuthManager: GoogleAuthManager,
        private val stagingFileManager: StagingFileManager
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return MainViewModel(
                appContext = appContext,
                backupRepository = backupRepository,
                settingsRepository = settingsRepository,
                googleAuthManager = googleAuthManager,
                stagingFileManager = stagingFileManager
            ) as T
        }
    }
}
