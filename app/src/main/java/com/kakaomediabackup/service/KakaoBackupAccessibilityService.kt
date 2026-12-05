package com.kakaomediabackup.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.kakaomediabackup.KakaoMediaBackupApp
import com.kakaomediabackup.R
import com.kakaomediabackup.automation.AutomationRuntimeController
import com.kakaomediabackup.automation.AutomationSafetyDetector
import com.kakaomediabackup.automation.KakaoScreenType
import com.kakaomediabackup.automation.KakaoUiAdapter
import com.kakaomediabackup.automation.KakaoUiAdapterRegistry
import com.kakaomediabackup.automation.NodeLookupResult
import com.kakaomediabackup.automation.RelativePoint
import com.kakaomediabackup.automation.UiNode
import com.kakaomediabackup.data.AutomationStage
import com.kakaomediabackup.util.SafeLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

/**
 * 카카오톡 사진·동영상 자동 수집을 위한 Android AccessibilityService.
 *
 * 안전 보장 규칙:
 * 1. 사용자가 동의하고 '전체 사진·동영상 백업' 버튼을 직접 누른 세션(isUserArmed == true)에서만 작동한다.
 * 2. 잠금/로그인/결제/예상치 못한 앱 화면이 나타나면 즉시 중단하고 사용자에게 안내한다.
 * 3. 삭제/나가기 등 원본 훼손 버튼은 절대 클릭하지 않는다.
 * 4. 모든 수집이 끝나거나 더 이상 새 채팅방·미디어가 없으면 자동으로 수집 세션을 종료한다.
 */
class KakaoBackupAccessibilityService : AccessibilityService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val lastActionEpochMs = AtomicLong(0L)
    private var consecutiveUnknownOrStallCount = 0
    private var consecutiveEmptyScrollCount = 0
    private var moreMenuClickCount = 0

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val session = AutomationRuntimeController.state.value
        if (!session.isUserArmed || session.isPaused) return

        val now = System.currentTimeMillis()
        if (now - lastActionEpochMs.get() < MIN_ACTION_INTERVAL_MS) return

        val rootInfo = rootInActiveWindow ?: return
        val nodeRegistry = HashMap<String, AccessibilityNodeInfo>()
        val snapshot = UiNode.fromAccessibilityNode(rootInfo, nodeRegistry) ?: return

        // 본인 앱이 포그라운드에 있는 동안에는 조작하지 않음
        if (snapshot.packageName == packageName) return

        lastActionEpochMs.set(now)

        // 1. 안전 검사 우선 수행
        when (val safety = AutomationSafetyDetector.inspectScreen(snapshot)) {
            is AutomationSafetyDetector.SafetyVerdict.HaltLoginOrLockScreen -> {
                haltAndPersistReason(session.activeJobId, safety.userMessage)
                return
            }
            is AutomationSafetyDetector.SafetyVerdict.HaltPaymentOrSensitiveScreen -> {
                haltAndPersistReason(session.activeJobId, safety.userMessage)
                return
            }
            is AutomationSafetyDetector.SafetyVerdict.HaltUnexpectedApp -> {
                val pkg = safety.packageName
                val isSystemOverlay = pkg.startsWith("com.android.") ||
                    pkg.startsWith("com.samsung.") ||
                    pkg.startsWith("com.sec.") ||
                    pkg.startsWith("com.google.android.inputmethod") ||
                    pkg == "com.google.android.googlequicksearchbox"
                if (isSystemOverlay) {
                    // 상태바·키보드·런처 등 시스템 창은 잠깐 나타날 수 있으므로 건너뛰고 다음 이벤트를 기다림
                    consecutiveUnknownOrStallCount++
                    if (consecutiveUnknownOrStallCount >= MAX_CONSECUTIVE_UNKNOWN_SCREENS) {
                        haltAndPersistReason(session.activeJobId, "${safety.userMessage} (화면: $pkg)")
                    }
                } else {
                    haltAndPersistReason(session.activeJobId, "${safety.userMessage} (화면: $pkg)")
                }
                return
            }
            is AutomationSafetyDetector.SafetyVerdict.SelectionLimitDialogDetected -> {
                safety.detectedLimit?.let { limit ->
                    AutomationRuntimeController.updateDynamicBatchLimit(limit)
                    persistDetectedLimit(limit)
                }
                safety.confirmButtonNode?.let { performClickOnNode(it, nodeRegistry) }
                return
            }
            is AutomationSafetyDetector.SafetyVerdict.ExpiredMediaDialogDetected -> {
                safety.confirmButtonNode?.let { performClickOnNode(it, nodeRegistry) }
                return
            }
            AutomationSafetyDetector.SafetyVerdict.SafeToProceed -> Unit
        }

        val adapter = resolveCurrentKakaoAdapter()
        val screenType = adapter.detectCurrentScreenType(snapshot)

        when (screenType) {
            KakaoScreenType.SYSTEM_SHARE_CHOOSER -> {
                consecutiveUnknownOrStallCount = 0
                handleSystemShareChooser(snapshot, adapter, nodeRegistry)
            }
            KakaoScreenType.MEDIA_ARCHIVE_GRID -> {
                consecutiveUnknownOrStallCount = 0
                handleMediaArchiveGrid(snapshot, adapter, nodeRegistry)
            }
            KakaoScreenType.CHAT_DRAWER_MENU -> {
                consecutiveUnknownOrStallCount = 0
                handleChatDrawerMenu(snapshot, adapter, nodeRegistry)
            }
            KakaoScreenType.CHAT_ROOM_CONVERSATION -> {
                consecutiveUnknownOrStallCount = 0
                handleChatRoomConversation(snapshot, adapter, nodeRegistry)
            }
            KakaoScreenType.MAIN_CHAT_TAB -> {
                consecutiveUnknownOrStallCount = 0
                handleMainChatTab(snapshot, adapter, nodeRegistry)
            }
            KakaoScreenType.MAIN_OTHER_TAB -> {
                consecutiveUnknownOrStallCount = 0
                AutomationRuntimeController.updateStage(AutomationStage.SELECTING_CHATROOM)
                executeLookupAction(adapter.findChatListTabAction(snapshot), nodeRegistry)
            }
            KakaoScreenType.UNKNOWN -> {
                consecutiveUnknownOrStallCount++
                if (consecutiveUnknownOrStallCount >= MAX_CONSECUTIVE_UNKNOWN_SCREENS) {
                    haltAndPersistReason(
                        session.activeJobId,
                        "예상하지 못한 카카오톡 화면 구조가 계속 나타나 안전을 위해 자동 선택을 멈추었습니다. 채팅방의 '사진/동영상 모아보기'에서 직접 공유하기를 눌러 백업하실 수도 있습니다."
                    )
                }
            }
        }
    }

    private fun handleMainChatTab(
        root: UiNode,
        adapter: KakaoUiAdapter,
        registry: Map<String, AccessibilityNodeInfo>
    ) {
        AutomationRuntimeController.updateStage(AutomationStage.SELECTING_CHATROOM)
        val visited = AutomationRuntimeController.getVisitedChatRooms()
        val nextRoom = adapter.findNextChatRoomEntry(root, visited)
        if (nextRoom != null) {
            consecutiveEmptyScrollCount = 0
            AutomationRuntimeController.markChatRoomVisited(nextRoom.roomKeyHash)
            performClickOnNode(nextRoom.node, registry)
            return
        }

        val scrollable = adapter.findScrollableContainer(root)
        if (scrollable != null && consecutiveEmptyScrollCount < MAX_EMPTY_SCROLLS) {
            consecutiveEmptyScrollCount++
            performScrollForward(scrollable, registry)
        } else {
            // 모든 채팅방 탐색 완료 -> 자동화 종료 및 본 앱 복귀
            AutomationRuntimeController.completeAutomationSession()
            finalizeActiveJobIfIdle()
        }
    }

    private fun handleChatRoomConversation(
        root: UiNode,
        adapter: KakaoUiAdapter,
        registry: Map<String, AccessibilityNodeInfo>
    ) {
        AutomationRuntimeController.updateStage(AutomationStage.OPENING_CHAT_MENU)
        executeLookupAction(adapter.findChatRoomDrawerMenuButton(root), registry)
    }

    private fun handleChatDrawerMenu(
        root: UiNode,
        adapter: KakaoUiAdapter,
        registry: Map<String, AccessibilityNodeInfo>
    ) {
        AutomationRuntimeController.updateStage(AutomationStage.ENTERING_MEDIA_ARCHIVE)
        val mediaEntry = adapter.findMediaArchiveEntryInDrawer(root)
        if (mediaEntry is NodeLookupResult.NotFound) {
            // 이 채팅방에 사진·동영상이 없는 경우 뒤로가기로 다음 채팅방 이동
            performGlobalAction(GLOBAL_ACTION_BACK)
        } else {
            executeLookupAction(mediaEntry, registry)
        }
    }

    private fun handleMediaArchiveGrid(
        root: UiNode,
        adapter: KakaoUiAdapter,
        registry: Map<String, AccessibilityNodeInfo>
    ) {
        val currentSession = AutomationRuntimeController.state.value

        // 1. 다중 선택 모드가 아직 켜지지 않았으면 활성화
        if (!currentSession.isMultiSelectActive) {
            val toggle = adapter.findMultiSelectToggleButton(root)
            if (toggle !is NodeLookupResult.NotFound) {
                AutomationRuntimeController.updateStage(AutomationStage.ENABLING_MULTI_SELECT)
                AutomationRuntimeController.markMultiSelectActivated(true)
                executeLookupAction(toggle, registry)
                return
            }
            AutomationRuntimeController.markMultiSelectActivated(true)
        }

        // 2. 배치 최대 개수에 도달했으면 공유 버튼 클릭
        if (currentSession.selectedInCurrentBatch >= currentSession.maxBatchSize) {
            triggerShareCurrentSelection(root, adapter, registry)
            return
        }

        // 3. 화면 내 미선택 미디어 항목 선택
        val selectableItems = adapter.findSelectableMediaGridItems(root).filter { item ->
            val fp = "${item.boundsLeft}_${item.boundsTop}_${item.boundsRight}_${item.boundsBottom}"
            !AutomationRuntimeController.hasAlreadyClickedMediaInCurrentView(fp)
        }

        if (selectableItems.isNotEmpty()) {
            consecutiveEmptyScrollCount = 0
            AutomationRuntimeController.updateStage(AutomationStage.SELECTING_MEDIA_BATCH)
            val nextItem = selectableItems.first()
            val fp = "${nextItem.boundsLeft}_${nextItem.boundsTop}_${nextItem.boundsRight}_${nextItem.boundsBottom}"
            val newCount = AutomationRuntimeController.recordMediaSelected(fp)
            performClickOnNode(nextItem, registry)

            if (newCount >= currentSession.maxBatchSize) {
                // 다음 이벤트에서 즉시 공유 실행
                AutomationRuntimeController.updateStage(AutomationStage.SHARING_SELECTED_BATCH)
            }
            return
        }

        // 4. 현재 화면에서 더 선택할 항목이 없으면 스크롤하여 다음 미디어 탐색
        val scrollable = adapter.findScrollableContainer(root)
        if (scrollable != null && consecutiveEmptyScrollCount < MAX_EMPTY_SCROLLS) {
            consecutiveEmptyScrollCount++
            AutomationRuntimeController.updateStage(AutomationStage.SCROLLING_FOR_MORE)
            AutomationRuntimeController.clearViewFingerprintsAfterScroll()
            val scrolled = performScrollForward(scrollable, registry)
            if (scrolled) return
        }

        // 5. 스크롤 끝에 도달했을 때 선택된 항목이 남아있으면 공유, 없으면 채팅방 목록으로 복귀
        if (currentSession.selectedInCurrentBatch > 0) {
            triggerShareCurrentSelection(root, adapter, registry)
        } else {
            consecutiveEmptyScrollCount = 0
            AutomationRuntimeController.markMultiSelectActivated(false)
            performGlobalAction(GLOBAL_ACTION_BACK)
        }
    }

    private fun triggerShareCurrentSelection(
        root: UiNode,
        adapter: KakaoUiAdapter,
        registry: Map<String, AccessibilityNodeInfo>
    ) {
        AutomationRuntimeController.updateStage(AutomationStage.SHARING_SELECTED_BATCH)
        val shareLookup = adapter.findShareButtonInMediaArchive(root)
        if (shareLookup is NodeLookupResult.NotFound) {
            val session = AutomationRuntimeController.state.value
            haltAndPersistReason(
                session.activeJobId,
                "카카오톡 모아보기 화면에서 '공유' 버튼을 안전하게 찾을 수 없어 자동 조작을 멈추었습니다. 화면 왼쪽 아래 공유 버튼을 눌러 '${getString(R.string.share_target_label)}'을 선택해 주세요."
            )
            return
        }
        executeLookupAction(shareLookup, registry)
    }

    private fun handleSystemShareChooser(
        root: UiNode,
        adapter: KakaoUiAdapter,
        registry: Map<String, AccessibilityNodeInfo>
    ) {
        AutomationRuntimeController.updateStage(AutomationStage.SELECTING_SHARE_TARGET)
        val labels = listOf(
            getString(R.string.share_target_label),
            getString(R.string.app_name),
            "카카오톡 사진 백업"
        )
        val targetAppNode = adapter.findOurAppInSystemShareSheet(root, labels)
        if (targetAppNode != null) {
            moreMenuClickCount = 0
            AutomationRuntimeController.onBatchSharedToOurApp()
            performClickOnNode(targetAppNode, registry)
            return
        }

        // 공유 시트에 우리 앱이 바로 안 보이면 '더보기'를 눌러 전체 앱 목록을 펼침
        val moreNode = root.flatten().firstOrNull { n ->
            n.isVisibleToUser && !AutomationSafetyDetector.isDestructiveNode(n) &&
                listOf(n.text, n.contentDescription).any { s ->
                    val v = s?.trim().orEmpty()
                    v == "더보기" || v == "더 보기" || v.equals("More", ignoreCase = true) ||
                        v == "앱 더보기" || v == "다른 앱"
                }
        }
        if (moreNode != null && moreMenuClickCount < 2) {
            moreMenuClickCount++
            performClickOnNode(moreNode, registry)
            return
        }

        // 공유 시트에서 우리 앱 아이콘이 아래쪽에 있을 경우 1~2회 스크롤
        val scrollable = adapter.findScrollableContainer(root)
        if (scrollable != null && consecutiveEmptyScrollCount < 2) {
            consecutiveEmptyScrollCount++
            performScrollForward(scrollable, registry)
        }
    }

    private fun executeLookupAction(
        lookup: NodeLookupResult,
        registry: Map<String, AccessibilityNodeInfo>
    ) {
        when (lookup) {
            is NodeLookupResult.FoundNode -> performClickOnNode(lookup.node, registry)
            is NodeLookupResult.FallbackRelativeGesture -> dispatchRelativeTap(lookup.relativePoint)
            NodeLookupResult.NotFound -> Unit
        }
    }

    private fun performClickOnNode(
        node: UiNode,
        registry: Map<String, AccessibilityNodeInfo>
    ): Boolean {
        if (AutomationSafetyDetector.isDestructiveNode(node)) {
            SafeLog.w("A11y", "Blocked destructive node click")
            return false
        }
        val realNode = registry[node.nodeKey]
        if (realNode != null && realNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            return true
        }
        // 노드 직접 클릭이 실패할 경우 해당 노드의 화면상 중심 좌표에 제스처 탭 수행
        if (node.width > 0 && node.height > 0) {
            return dispatchTapCoordinates(node.centerX, node.centerY)
        }
        return false
    }

    private fun performScrollForward(
        scrollable: UiNode,
        registry: Map<String, AccessibilityNodeInfo>
    ): Boolean {
        val realNode = registry[scrollable.nodeKey]
        if (realNode != null && realNode.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) {
            return true
        }
        // 상대 좌표 기반 위로 스와이프 폴백
        val dm = resources.displayMetrics
        val centerX = dm.widthPixels * 0.5f
        val startY = dm.heightPixels * 0.75f
        val endY = dm.heightPixels * 0.28f
        val path = Path().apply {
            moveTo(centerX, startY)
            lineTo(centerX, endY)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 320L))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    private fun dispatchRelativeTap(point: RelativePoint): Boolean {
        val dm = resources.displayMetrics
        val (x, y) = point.toScreenPoint(dm.widthPixels, dm.heightPixels)
        return dispatchTapCoordinates(x, y)
    }

    private fun dispatchTapCoordinates(x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 80L))
            .build()
        return dispatchGesture(gesture, null, null)
    }

    private fun resolveCurrentKakaoAdapter(): KakaoUiAdapter {
        val versionName = runCatching {
            packageManager.getPackageInfo("com.kakao.talk", 0).versionName
        }.getOrNull()
        return KakaoUiAdapterRegistry.resolveAdapter(versionName)
    }

    private fun haltAndPersistReason(jobId: String?, message: String) {
        AutomationRuntimeController.stopBySafetyGuard(message)
        if (!jobId.isNullOrBlank()) {
            val app = applicationContext as? KakaoMediaBackupApp ?: return
            serviceScope.launch {
                app.container.backupRepository.pauseJob(jobId, message)
            }
        }
    }

    private fun persistDetectedLimit(limit: Int) {
        val app = applicationContext as? KakaoMediaBackupApp ?: return
        serviceScope.launch {
            app.container.settingsRepository.updateDetectedMaxShareBatchSize(limit)
        }
    }

    private fun finalizeActiveJobIfIdle() {
        val jobId = AutomationRuntimeController.state.value.activeJobId ?: return
        val app = applicationContext as? KakaoMediaBackupApp ?: return
        serviceScope.launch {
            val settings = app.container.settingsRepository.getCurrentSettings()
            val job = app.container.backupRepository.getJobById(jobId) ?: return@launch
            com.kakaomediabackup.worker.BackupUploadWorker.enqueue(
                context = applicationContext,
                jobId = jobId,
                mode = job.mode,
                wifiOnly = settings.wifiOnlyUpload
            )
        }
    }

    override fun onInterrupt() {
        AutomationRuntimeController.pauseSession()
    }

    override fun onDestroy() {
        AutomationRuntimeController.stopImmediately()
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val MIN_ACTION_INTERVAL_MS = 650L
        private const val MAX_CONSECUTIVE_UNKNOWN_SCREENS = 8
        private const val MAX_EMPTY_SCROLLS = 4
    }
}
