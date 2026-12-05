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
        val safetyHaltMessage: String? = null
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
            maxBatchSize = initialMaxBatchSize.coerceIn(5, 100),
            selectedInCurrentBatch = 0,
            completedShareBatches = 0,
            isMultiSelectActive = false,
            safetyHaltMessage = null
        )
    }

    @Synchronized
    fun updateStage(newStage: AutomationStage) {
        if (!_state.value.isUserArmed) return
        _state.value = _state.value.copy(stage = newStage)
    }

    @Synchronized
    fun updateDynamicBatchLimit(detectedLimit: Int) {
        val safe = detectedLimit.coerceIn(5, 100)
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

    @Synchronized
    fun resumeSession() {
        if (!_state.value.isUserArmed) return
        _state.value = _state.value.copy(
            isPaused = false,
            stage = AutomationStage.LAUNCHING_KAKAOTALK,
            safetyHaltMessage = null
        )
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

    fun isActivelyCollectingForJob(jobId: String): Boolean {
        val s = _state.value
        return s.isUserArmed && !s.isPaused && s.activeJobId == jobId
    }
}
