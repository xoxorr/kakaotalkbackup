package com.kakaomediabackup.automation

import com.kakaomediabackup.data.AutomationStage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 사용자가 명시적으로 시작한 자동화 세션 상태만 관리하는 런타임 컨트롤러.
 *
 * - 사용자가 백업 시작 버튼을 누르지 않은 평소에는 접근성 이벤트가 와도 아무 조작도 수행하지 않는다.
 * - 일시정지 / 즉시 중단 시 모든 자동 터치와 스크롤을 그 즉시 멈춘다.
 */
object AutomationRuntimeController {

    data class AutomationSessionState(
        val isUserArmed: Boolean = false,
        val isPaused: Boolean = false,
        val activeJobId: String? = null,
        val stage: AutomationStage = AutomationStage.IDLE,
        val maxBatchSize: Int = 30,
        val selectedInCurrentBatch: Int = 0,
        val completedShareBatches: Int = 0,
        val isMultiSelectActive: Boolean = false,
        val safetyHaltMessage: String? = null,
        // ---- 사진/동영상 전체 화면(톡서랍) 묶음 저장 ----
        val drawerTotalCount: Int? = null,
        val drawerRequestedCount: Int = 0,
        val drawerBatchSelected: Int = 0,
        val drawerBatchesDone: Int = 0,
        val drawerMovedCount: Int = 0,
        val drawerMoveFailedCount: Int = 0,
        val drawerMoveSkippedNoPermission: Boolean = false,
        val drawerStopTag: String? = null,
        val drawerLastDumpPath: String? = null,
        val drawerSessionStartMs: Long = 0L,
        val drawerStatusText: String? = null,
        val drawerFinished: Boolean = false
    )

    private val _state = MutableStateFlow(AutomationSessionState())
    val state: StateFlow<AutomationSessionState> = _state.asStateFlow()

    private val visitedChatRoomKeys = LinkedHashSet<String>()
    private val clickedMediaPositionFingerprints = LinkedHashSet<String>()

    @Synchronized
    fun startUserInitiatedSession(jobId: String, initialMaxBatchSize: Int) {
        visitedChatRoomKeys.clear()
        clickedMediaPositionFingerprints.clear()
        _state.value = AutomationSessionState(
            isUserArmed = true,
            isPaused = false,
            activeJobId = jobId,
            stage = AutomationStage.LAUNCHING_KAKAOTALK,
            maxBatchSize = initialMaxBatchSize.coerceIn(MIN_BATCH_LIMIT, MAX_BATCH_LIMIT),
            selectedInCurrentBatch = 0,
            completedShareBatches = 0,
            isMultiSelectActive = false,
            safetyHaltMessage = null,
            drawerSessionStartMs = System.currentTimeMillis()
        )
    }

    @Synchronized
    fun updateStage(newStage: AutomationStage) {
        if (!_state.value.isUserArmed) return
        _state.value = _state.value.copy(stage = newStage)
    }

    @Synchronized
    fun updateDynamicBatchLimit(detectedLimit: Int) {
        val safe = detectedLimit.coerceIn(MIN_BATCH_LIMIT, MAX_BATCH_LIMIT)
        _state.value = _state.value.copy(maxBatchSize = safe)
    }

    @Synchronized
    fun markMultiSelectActivated(active: Boolean) {
        _state.value = _state.value.copy(isMultiSelectActive = active)
    }

    @Synchronized
    fun recordMediaSelected(fingerprint: String): Int {
        clickedMediaPositionFingerprints.add(fingerprint)
        val next = _state.value.selectedInCurrentBatch + 1
        _state.value = _state.value.copy(selectedInCurrentBatch = next)
        return next
    }

    @Synchronized
    fun hasAlreadyClickedMediaInCurrentView(fingerprint: String): Boolean {
        return fingerprint in clickedMediaPositionFingerprints
    }

    @Synchronized
    fun clearViewFingerprintsAfterScroll() {
        clickedMediaPositionFingerprints.clear()
    }

    @Synchronized
    fun onBatchSharedToOurApp() {
        if (!_state.value.isUserArmed) return
        _state.value = _state.value.copy(
            selectedInCurrentBatch = 0,
            completedShareBatches = _state.value.completedShareBatches + 1,
            isMultiSelectActive = false,
            stage = AutomationStage.ENTERING_MEDIA_ARCHIVE
        )
    }

    @Synchronized
    fun markChatRoomVisited(roomKeyHash: String) {
        visitedChatRoomKeys.add(roomKeyHash)
    }

    @Synchronized
    fun getVisitedChatRooms(): Set<String> = visitedChatRoomKeys.toSet()

    @Synchronized
    fun pauseSession() {
        if (!_state.value.isUserArmed) return
        _state.value = _state.value.copy(
            isPaused = true,
            stage = AutomationStage.PAUSED
        )
    }

    /**
     * 일시정지 또는 안전 정지 뒤 '이어서 계속하기'.
     * 안전 정지 후에는 isUserArmed=false이므로, 같은 작업(activeJobId)이 남아 있으면 다시 무장한다.
     */
    @Synchronized
    fun resumeSession() {
        val s = _state.value
        if (!s.isUserArmed && s.activeJobId == null) return
        if (s.drawerFinished) return
        _state.value = s.copy(
            isUserArmed = true,
            isPaused = false,
            stage = AutomationStage.WAITING_FOR_DRAWER_SCREEN,
            safetyHaltMessage = null,
            drawerStopTag = null,
            drawerBatchSelected = 0
        )
    }

    @Synchronized
    fun updateDrawer(transform: (AutomationSessionState) -> AutomationSessionState) {
        _state.value = transform(_state.value)
    }

    @Synchronized
    fun stopDrawerBySafety(tag: String, userMessage: String, dumpPath: String?) {
        _state.value = _state.value.copy(
            isUserArmed = false,
            isPaused = false,
            stage = AutomationStage.STOPPED_BY_SAFETY,
            safetyHaltMessage = userMessage,
            drawerStopTag = tag,
            drawerLastDumpPath = dumpPath ?: _state.value.drawerLastDumpPath
        )
    }

    @Synchronized
    fun completeDrawerSession(statusText: String) {
        _state.value = _state.value.copy(
            isUserArmed = false,
            isPaused = false,
            stage = AutomationStage.COMPLETED,
            drawerFinished = true,
            drawerStatusText = statusText
        )
    }

    /** 앱이 다시 시작됐을 때 저장해 둔 지난 세션 숫자를 복원한다 (자동화는 켜지 않음). */
    @Synchronized
    fun restoreDrawerSnapshot(restored: AutomationSessionState) {
        if (_state.value.activeJobId != null) return
        _state.value = restored.copy(isUserArmed = false, isPaused = false)
    }

    @Synchronized
    fun stopBySafetyGuard(userMessage: String) {
        _state.value = _state.value.copy(
            isUserArmed = false,
            isPaused = false,
            stage = AutomationStage.STOPPED_BY_SAFETY,
            safetyHaltMessage = userMessage
        )
    }

    @Synchronized
    fun completeAutomationSession() {
        _state.value = _state.value.copy(
            isUserArmed = false,
            isPaused = false,
            stage = AutomationStage.COMPLETED
        )
    }

    @Synchronized
    fun stopImmediately() {
        visitedChatRoomKeys.clear()
        clickedMediaPositionFingerprints.clear()
        _state.value = AutomationSessionState(
            isUserArmed = false,
            isPaused = false,
            activeJobId = null,
            stage = AutomationStage.IDLE
        )
    }

    const val MIN_BATCH_LIMIT = 5
    const val MAX_BATCH_LIMIT = 300

    fun isActivelyCollectingForJob(jobId: String): Boolean {
        val s = _state.value
        return s.isUserArmed && !s.isPaused && s.activeJobId == jobId
    }
}
