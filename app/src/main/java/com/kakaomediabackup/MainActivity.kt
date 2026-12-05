package com.kakaomediabackup

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kakaomediabackup.data.BackupMode
import com.kakaomediabackup.ui.components.AccessibilityDisclosureDialog
import com.kakaomediabackup.ui.components.BackupPrimaryButton
import com.kakaomediabackup.ui.components.BackupSecondaryButton
import com.kakaomediabackup.ui.components.DuplicateDecisionDialog
import com.kakaomediabackup.ui.screens.BackupCompleteScreen
import com.kakaomediabackup.ui.screens.BackupHistoryScreen
import com.kakaomediabackup.ui.screens.BackupProgressScreen
import com.kakaomediabackup.ui.screens.GuideScreen
import com.kakaomediabackup.ui.screens.MainScreen
import com.kakaomediabackup.ui.screens.DrawerCompleteScreen
import com.kakaomediabackup.ui.screens.DrawerHomeScreen
import com.kakaomediabackup.ui.screens.DrawerProgressScreen
import com.kakaomediabackup.ui.screens.SettingsScreen
import com.kakaomediabackup.ui.theme.BackupDesign
import com.kakaomediabackup.ui.theme.KakaoMediaBackupTheme
import com.kakaomediabackup.viewmodel.AppDestination
import com.kakaomediabackup.viewmodel.MainViewModel
import com.kakaomediabackup.viewmodel.UiEffect

/**
 * 메인 액티비티.
 * - 시안의 하단 탭(홈, 백업 내역, 설정) 및 진행/완료/사용방법 화면 전환 담당
 * - Google Identity Services OAuth 동의 결과 수신
 * - Android 13+ 알림 권한 요청 및 시스템 접근성 설정 연동
 */
class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels {
        val c = (application as KakaoMediaBackupApp).container
        MainViewModel.Factory(
            appContext = applicationContext,
            backupRepository = c.backupRepository,
            settingsRepository = c.settingsRepository,
            googleAuthManager = c.googleAuthManager,
            stagingFileManager = c.stagingFileManager
        )
    }

    private val authLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        viewModel.onGoogleConsentResult(result.data)
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* 알림 거부 시에도 백업 핵심 기능은 정상 동작 */ }

    private val multiMediaPickerLauncher = registerForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(100)
    ) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.handleIncomingSharedUris(uris)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestNotificationPermissionIfNeeded()
        handleIntentExtras(intent)

        setContent {
            KakaoMediaBackupTheme {
                val destination by viewModel.destination.collectAsStateWithLifecycle()
                val accountState by viewModel.accountState.collectAsStateWithLifecycle()
                val settings by viewModel.settingsState.collectAsStateWithLifecycle()
                val latestJob by viewModel.latestJobState.collectAsStateWithLifecycle()
                val allJobs by viewModel.allJobsState.collectAsStateWithLifecycle()
                val focusedJob by viewModel.focusedJobState.collectAsStateWithLifecycle()
                val focusedMedia by viewModel.focusedJobMediaState.collectAsStateWithLifecycle()
                val automationState by viewModel.automationState.collectAsStateWithLifecycle()
                val isAccessibilityEnabled by viewModel.isAccessibilityEnabled.collectAsStateWithLifecycle()
                val isKakaoInstalled by viewModel.isKakaoInstalled.collectAsStateWithLifecycle()
                val showA11yDisclosure by viewModel.showAccessibilityDisclosure.collectAsStateWithLifecycle()
                val stagingBytes by viewModel.stagingBytes.collectAsStateWithLifecycle()
                val hasAllFilesAccess by viewModel.hasAllFilesAccess.collectAsStateWithLifecycle()
                val drawerFolderName by viewModel.drawerFolderName.collectAsStateWithLifecycle()
                val drawerMoving by viewModel.drawerMoving.collectAsStateWithLifecycle()
                val drawerMode = BuildConfig.ENABLE_ACCESSIBILITY_AUTOMATION

                var dialogEffect by remember { mutableStateOf<UiEffect.ShowMessageDialog?>(null) }

                LaunchedEffect(Unit) {
                    viewModel.uiEffects.collect { effect ->
                        when (effect) {
                            is UiEffect.LaunchAuthConsent -> {
                                val req = IntentSenderRequest.Builder(effect.intentSender).build()
                                authLauncher.launch(req)
                            }
                            UiEffect.OpenAccessibilitySettings -> {
                                openSystemAccessibilitySettings()
                            }
                            UiEffect.LaunchKakaoTalkApp -> {
                                launchKakaoTalk()
                            }
                            UiEffect.OpenGooglePhotosApp -> {
                                openGooglePhotos()
                            }
                            UiEffect.OpenAllFilesAccessSettings -> {
                                openAllFilesAccessSettings()
                            }
                            UiEffect.LaunchMultiMediaPicker -> {
                                multiMediaPickerLauncher.launch(
                                    androidx.activity.result.PickVisualMediaRequest(
                                        ActivityResultContracts.PickVisualMedia.ImageAndVideo
                                    )
                                )
                            }
                            is UiEffect.ShowMessageDialog -> {
                                dialogEffect = effect
                            }
                        }
                    }
                }

                // 뒤로가기 버튼 처리: 보조 화면에서 홈으로 자연스럽게 이동
                BackHandler(enabled = destination != AppDestination.HOME) {
                    viewModel.navigateTo(AppDestination.HOME)
                }

                if (showA11yDisclosure) {
                    AccessibilityDisclosureDialog(
                        onAcceptAndOpenSettings = {
                            viewModel.acceptAccessibilityDisclosureAndOpenSettings()
                        },
                        onUseManualShareInstead = {
                            viewModel.startManualShareBackupSession()
                        },
                        onDismiss = {
                            viewModel.dismissAccessibilityDisclosure()
                        }
                    )
                }

                val pendingDupCount = viewModel.countPendingDuplicateChoices(focusedMedia)
                val activeJobForDup = focusedJob
                if (pendingDupCount > 0 && activeJobForDup != null) {
                    DuplicateDecisionDialog(
                        duplicateCount = pendingDupCount,
                        onSkipDuplicates = {
                            viewModel.resolveDuplicateChoice(
                                jobId = activeJobForDup.jobId,
                                reuploadDuplicates = false
                            )
                        },
                        onReuploadAll = {
                            viewModel.resolveDuplicateChoice(
                                jobId = activeJobForDup.jobId,
                                reuploadDuplicates = true
                            )
                        }
                    )
                }

                dialogEffect?.let { dlg ->
                    AlertDialog(
                        onDismissRequest = { dialogEffect = null },
                        containerColor = BackupDesign.Surface,
                        title = {
                            Text(
                                text = dlg.title,
                                fontSize = 22.sp,
                                fontWeight = FontWeight.Bold
                            )
                        },
                        text = {
                            Text(
                                text = dlg.message,
                                fontSize = 18.sp,
                                lineHeight = 26.sp
                            )
                        },
                        confirmButton = {
                            if (dlg.offerLocalModeFallback) {
                                BackupPrimaryButton(
                                    text = "무료 휴대폰 폴더 저장으로 전환",
                                    onClick = {
                                        viewModel.setBackupMode(BackupMode.LOCAL_DEVICE_FOLDER)
                                        dialogEffect = null
                                    }
                                )
                            } else {
                                BackupPrimaryButton(
                                    text = "확인",
                                    onClick = { dialogEffect = null }
                                )
                            }
                        },
                        dismissButton = if (dlg.offerLocalModeFallback) {
                            {
                                Column {
                                    Spacer(modifier = Modifier.height(8.dp))
                                    BackupSecondaryButton(
                                        text = "닫기",
                                        onClick = { dialogEffect = null }
                                    )
                                }
                            }
                        } else {
                            null
                        }
                    )
                }

                val showBottomBar = !drawerMode && destination in listOf(
                    AppDestination.HOME,
                    AppDestination.HISTORY,
                    AppDestination.SETTINGS
                )

                Scaffold(
                    containerColor = BackupDesign.Background,
                    bottomBar = {
                        if (showBottomBar) {
                            NavigationBar(
                                containerColor = BackupDesign.Surface,
                                tonalElevation = 2.dp
                            ) {
                                NavigationBarItem(
                                    selected = destination == AppDestination.HOME,
                                    onClick = { viewModel.navigateTo(AppDestination.HOME) },
                                    icon = { Icon(Icons.Outlined.Home, contentDescription = null) },
                                    label = {
                                        Text(
                                            text = "홈",
                                            fontSize = 16.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    },
                                    colors = NavigationBarItemDefaults.colors(
                                        indicatorColor = BackupDesign.Primary.copy(alpha = 0.45f)
                                    )
                                )
                                NavigationBarItem(
                                    selected = destination == AppDestination.HISTORY,
                                    onClick = { viewModel.navigateTo(AppDestination.HISTORY) },
                                    icon = { Icon(Icons.Outlined.History, contentDescription = null) },
                                    label = {
                                        Text(
                                            text = "백업 내역",
                                            fontSize = 16.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    },
                                    colors = NavigationBarItemDefaults.colors(
                                        indicatorColor = BackupDesign.Primary.copy(alpha = 0.45f)
                                    )
                                )
                                NavigationBarItem(
                                    selected = destination == AppDestination.SETTINGS,
                                    onClick = { viewModel.navigateTo(AppDestination.SETTINGS) },
                                    icon = { Icon(Icons.Outlined.Settings, contentDescription = null) },
                                    label = {
                                        Text(
                                            text = "설정",
                                            fontSize = 16.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    },
                                    colors = NavigationBarItemDefaults.colors(
                                        indicatorColor = BackupDesign.Primary.copy(alpha = 0.45f)
                                    )
                                )
                            }
                        }
                    }
                ) { innerPadding ->
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                    ) {
                        when (destination) {
                            AppDestination.HOME -> if (drawerMode) DrawerHomeScreen(
                                isAccessibilityEnabled = isAccessibilityEnabled,
                                hasAllFilesAccess = hasAllFilesAccess,
                                folderName = drawerFolderName,
                                session = automationState,
                                onOpenAccessibility = { viewModel.requestAccessibilitySetup() },
                                onOpenAllFilesAccess = { viewModel.requestAllFilesAccess() },
                                onStart = { viewModel.startDrawerBackup() },
                                onResume = { viewModel.resumeDrawerBackup() },
                                onOpenProgress = { viewModel.navigateTo(AppDestination.DRAWER_PROGRESS) },
                                onOpenComplete = { viewModel.navigateTo(AppDestination.DRAWER_COMPLETE) },
                                onOpenGooglePhotos = { viewModel.requestOpenGooglePhotos() },
                                onChangeFolderName = { viewModel.setDrawerFolderName(it) }
                            ) else MainScreen(
                                accountState = accountState,
                                settings = settings,
                                isAccessibilityEnabled = isAccessibilityEnabled,
                                isKakaoInstalled = isKakaoInstalled,
                                latestJob = latestJob,
                                onConnectGoogleClick = { viewModel.startGoogleConnect() },
                                onSwitchBackupMode = { viewModel.setBackupMode(it) },
                                onRequestAccessibilitySetup = { viewModel.requestAccessibilitySetup() },
                                onStartFullBackupClick = { viewModel.onStartFullBackupClicked() },
                                onResumeActiveJobClick = { jobId -> viewModel.openJobById(jobId) },
                                onOpenHistoryClick = { viewModel.navigateTo(AppDestination.HISTORY) },
                                onOpenGuideClick = { viewModel.navigateTo(AppDestination.GUIDE) },
                                onOpenSettingsClick = { viewModel.navigateTo(AppDestination.SETTINGS) },
                                onPickFromGalleryClick = { viewModel.onPickFromDeviceGalleryClicked() }
                            )

                            AppDestination.PROGRESS -> {
                                val job = focusedJob ?: latestJob
                                if (job != null) {
                                    BackupProgressScreen(
                                        job = job,
                                        automationState = automationState,
                                        onPauseClick = { viewModel.pauseCurrentJob(job.jobId) },
                                        onResumeClick = { viewModel.resumePausedJob(job.jobId) },
                                        onCancelBackupClick = { viewModel.cancelJob(job.jobId) },
                                        onReconnectGoogleClick = { viewModel.startGoogleConnect() },
                                        onLaunchKakaoClick = { viewModel.requestLaunchKakaoTalk() }
                                    )
                                } else {
                                    viewModel.navigateTo(AppDestination.HOME)
                                }
                            }

                            AppDestination.COMPLETE -> {
                                val job = focusedJob ?: latestJob
                                if (job != null) {
                                    BackupCompleteScreen(
                                        job = job,
                                        mediaItems = focusedMedia,
                                        onOpenGooglePhotosClick = { viewModel.requestOpenGooglePhotos() },
                                        onRetryFailedClick = { viewModel.retryFailedItems(job.jobId) },
                                        onBackToHomeClick = { viewModel.navigateTo(AppDestination.HOME) }
                                    )
                                } else {
                                    viewModel.navigateTo(AppDestination.HOME)
                                }
                            }

                            AppDestination.DRAWER_PROGRESS -> DrawerProgressScreen(
                                session = automationState,
                                hasAllFilesAccess = hasAllFilesAccess,
                                isMoving = drawerMoving,
                                onGoKakao = { viewModel.requestLaunchKakaoTalk() },
                                onPause = { viewModel.pauseDrawerBackup() },
                                onResume = { viewModel.resumeDrawerBackup() },
                                onFinish = { viewModel.finishDrawerBackup() },
                                onOpenAllFilesAccess = { viewModel.requestAllFilesAccess() },
                                onHome = { viewModel.navigateTo(AppDestination.HOME) }
                            )

                            AppDestination.DRAWER_COMPLETE -> DrawerCompleteScreen(
                                session = automationState,
                                folderName = drawerFolderName,
                                hasAllFilesAccess = hasAllFilesAccess,
                                isMoving = drawerMoving,
                                onOpenGooglePhotos = { viewModel.requestOpenGooglePhotos() },
                                onOpenAllFilesAccess = { viewModel.requestAllFilesAccess() },
                                onMoveNow = { viewModel.moveDrawerFilesNow() },
                                onHome = { viewModel.navigateTo(AppDestination.HOME) }
                            )

                            AppDestination.HISTORY -> BackupHistoryScreen(
                                jobs = allJobs,
                                onOpenJobDetailClick = { viewModel.openJobScreen(it) },
                                onRetryJobFailedClick = { viewModel.retryFailedItems(it) },
                                onBackHomeClick = { viewModel.navigateTo(AppDestination.HOME) }
                            )

                            AppDestination.GUIDE -> GuideScreen(
                                onOpenGooglePhotosAppClick = { viewModel.requestOpenGooglePhotos() },
                                onBackHomeClick = { viewModel.navigateTo(AppDestination.HOME) }
                            )

                            AppDestination.SETTINGS -> SettingsScreen(
                                settings = settings,
                                accountState = accountState,
                                isAccessibilityEnabled = isAccessibilityEnabled,
                                currentStagingBytes = stagingBytes,
                                onSelectBackupMode = { viewModel.setBackupMode(it) },
                                onSelectDuplicatePolicy = { viewModel.setDuplicatePolicy(it) },
                                onToggleWifiOnly = { viewModel.setWifiOnlyUpload(it) },
                                onSelectCleanupPolicy = { viewModel.setTempCleanupPolicy(it) },
                                onConnectGoogleClick = { viewModel.startGoogleConnect() },
                                onDisconnectGoogleClick = { viewModel.disconnectGoogleAccount() },
                                onOpenAccessibilitySettingsClick = { openSystemAccessibilitySettings() },
                                onBackHomeClick = { viewModel.navigateTo(AppDestination.HOME) }
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntentExtras(intent)
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshEnvironmentStatus()
    }

    private fun handleIntentExtras(intent: Intent?) {
        val openJobId = intent?.getStringExtra(EXTRA_OPEN_JOB_ID)
        if (!openJobId.isNullOrBlank()) {
            viewModel.openJobById(openJobId)
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun openSystemAccessibilitySettings() {
        val component = android.content.ComponentName(
            this,
            com.kakaomediabackup.service.KakaoBackupAccessibilityService::class.java
        )
        // 1) 서비스 상세(켜기 스위치) 화면으로 바로 이동 (Android 14+ 공식 액션, 일부 기기는 이전 버전도 지원)
        val detailIntent = Intent("android.settings.ACCESSIBILITY_DETAILS_SETTINGS").apply {
            putExtra(Intent.EXTRA_COMPONENT_NAME, component.flattenToString())
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        // 2) 목록 화면에서 해당 항목을 강조하는 방식 (AOSP/Samsung 일부)
        val listIntent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
            val key = component.flattenToString()
            putExtra(":settings:fragment_args_key", key)
            putExtra(":settings:show_fragment_args", android.os.Bundle().apply {
                putString(":settings:fragment_args_key", key)
            })
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        android.widget.Toast.makeText(
            this,
            "'설치된 앱' → '사진·동영상 자동 백업 도우미' → 스위치를 켜 주세요",
            android.widget.Toast.LENGTH_LONG
        ).show()
        val ok = runCatching { startActivity(detailIntent) }.isSuccess
        if (!ok) runCatching { startActivity(listIntent) }
    }

    private fun openAllFilesAccessSettings() {
        val appIntent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        android.widget.Toast.makeText(this, "'모든 파일 접근 허용' 스위치를 켜 주세요", android.widget.Toast.LENGTH_LONG).show()
        val ok = runCatching { startActivity(appIntent) }.isSuccess
        if (!ok) runCatching { startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    private fun launchKakaoTalk() {
        val launchIntent = packageManager.getLaunchIntentForPackage("com.kakao.talk")
        if (launchIntent != null) {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { startActivity(launchIntent) }
        }
    }

    private fun openGooglePhotos() {
        val photosIntent = packageManager.getLaunchIntentForPackage("com.google.android.apps.photos")
        if (photosIntent != null) {
            photosIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching {
                startActivity(photosIntent)
                return
            }
        }
        val webIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://photos.google.com")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { startActivity(webIntent) }
    }

    companion object {
        const val EXTRA_OPEN_JOB_ID = "extra_open_job_id"
    }
}
