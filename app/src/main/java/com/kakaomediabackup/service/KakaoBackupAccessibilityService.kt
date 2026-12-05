package com.kakaomediabackup.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.graphics.Path
import android.os.Build
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.app.NotificationCompat
import com.kakaomediabackup.MainActivity
import com.kakaomediabackup.R
import com.kakaomediabackup.automation.AutomationRuntimeController
import com.kakaomediabackup.automation.AutomationSafetyDetector
import com.kakaomediabackup.automation.CellSelection
import com.kakaomediabackup.automation.DrawerGridAnalyzer
import com.kakaomediabackup.automation.GridCell
import com.kakaomediabackup.automation.GridInfo
import com.kakaomediabackup.automation.IntRect
import com.kakaomediabackup.automation.ToggleCandidate
import com.kakaomediabackup.automation.ToggleMethod
import com.kakaomediabackup.automation.UiDumpFormatter
import com.kakaomediabackup.automation.UiNode
import com.kakaomediabackup.data.AutomationStage
import com.kakaomediabackup.media.DrawerFileMover
import com.kakaomediabackup.repository.DrawerSessionStore
import com.kakaomediabackup.util.SafeLog
import com.kakaomediabackup.worker.BackupUploadWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/**
 * 카카오톡 '사진/동영상' 전체 화면(톡서랍)에서 사진을 300개씩 골라 카카오톡 저장 버튼으로 내려받는 접근성 서비스.
 *
 * 동작 순서 (700ms마다 화면을 읽는 루프)
 *  WAIT_GRID    : 사용자가 '사진/동영상' 전체 화면을 직접 열 때까지 아무것도 누르지 않고 기다린다.
 *  ENTER_SELECT : 상단 체크 버튼으로 선택 모드를 켠다 (라벨 → 아이콘 줄 → 좌표 순서로 시도).
 *  SELECTING    : 읽는 순서대로 칸을 누르고, 더 없으면 스크롤한다. 300개가 차거나 목록 끝이면 저장.
 *  DOWNLOADING  : 저장 버튼을 누르고 끝날 때까지 기다린 뒤, 새 파일을 전용 폴더로 옮기고 SELECTING으로 돌아간다.
 *
 * 안전 장치
 *  - 사용자가 앱에서 '백업 시작'을 누른 세션(isUserArmed)에서만 움직인다.
 *  - 그리드가 아니면 누르지 않는다. 위험 버튼(삭제·나가기 등)은 절대 누르지 않는다.
 *  - 그리드 위에 겹친 버튼·하단 액션바 영역은 터치 금지. 저장 버튼은 라벨로만 찾고 좌표로 추측하지 않는다.
 *  - 첫 탭은 1개만 누르고 선택 표시가 읽히는지 확인한 뒤 진행한다.
 *  - 예상과 다르면 멈추고 Download/KakaoMediaBackup/ui_dump_*.txt 진단 기록을 남긴다.
 */
class KakaoBackupAccessibilityService : AccessibilityService() {

    private enum class Phase { WAIT_GRID, ENTER_SELECT, SELECTING, DOWNLOADING }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var loopJob: Job? = null
    private val store by lazy { DrawerSessionStore(applicationContext) }
    private val mover by lazy { DrawerFileMover(applicationContext) }

    // ---- 루프 상태 ----
    private var phase = Phase.WAIT_GRID
    private var notKakaoTicks = 0
    private var gridLostTicks = 0
    private var notKakaoSince = 0L
    private var gridLostSince = 0L

    /** 체크 칸을 누르는 방식: 접근성 클릭(빠름) → 안 먹히면 손가락 탭 */
    private enum class ClickMode { UNKNOWN, NODE, GESTURE }
    private var clickMode = ClickMode.UNKNOWN
    private var dumpedGridFirstSeen = false
    private var dumpedSelectModeFirstSeen = false

    private val triedToggleMethods = HashSet<ToggleMethod>()
    private var workedToggleMethod: ToggleMethod? = null
    private var toggleTriedAtMs = 0L
    private var headerSignatureBeforeToggle: String? = null
    private var selectModeAssumed = false

    private var firstTapVerified = false
    private var pendingVerify: PendingVerify? = null
    private var verifyRetries = 0
    private var lastTappedBounds: IntRect? = null
    private var lastActionWasCellTap = false
    private var forceDownloadNext = false

    /** 묶음 저장 직전 마지막 선택 칸의 위치 (그리드 위쪽 기준 상대 좌표) */
    private var anchor: IntRect? = null
    private var batchCount = 0
    private var pendingScroll: PendingScroll? = null
    private var noChangeScrolls = 0
    // GridView의 접근성 스크롤은 한 화면을 통째로 넘겨 선택한 칸이 사라지므로 처음부터 짧게 끌어서 넘긴다
    private var useGestureScroll = true
    private var nudgedBack = false
    /** 직전 차례의 화면 지문. 같아야(화면이 멈춰 있어야) 누른다 — 넘긴 뒤 관성으로 계속 움직이는 중에 누르면 엉뚱한 칸이 눌림 */
    private var lastTickFingerprint: String? = null
    private var backwardRecovery = false

    private var downloadStartedAt = 0L
    private var downloadSawProgress = false
    private var downloadStableTicks = 0
    private var downloadConfirmClicks = 0
    private var downloadBatchCount = 0
    private var downloadIsFinal = false
    @Volatile private var lastSavedToastAt = 0L

    private data class PendingVerify(val bounds: List<IntRect>, val prevCountText: Int?, val prevSelectedVisible: Int, val waitedOnce: Boolean = false)
    private data class PendingScroll(val fingerprint: String, val prevCountText: Int?, val hadSelectedVisible: Boolean, val usedGesture: Boolean)

    override fun onServiceConnected() {
        super.onServiceConnected()
        serviceScope.launch {
            AutomationRuntimeController.state.collect { s ->
                if (s.isUserArmed && !s.isPaused && loopJob?.isActive != true) {
                    loopJob = serviceScope.launch { runLoop() }
                }
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // 화면 판단은 루프가 한다. 여기서는 카카오톡 토스트("저장되었습니다")만 기억한다.
        if (event?.eventType == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED &&
            event.packageName?.toString() == KAKAO_PACKAGE
        ) {
            val text = event.text?.joinToString(" ").orEmpty()
            if (text.contains("저장") || text.contains("다운로드") || text.contains("완료")) {
                lastSavedToastAt = System.currentTimeMillis()
            }
        }
    }

    // =============================================================================================
    // 루프
    // =============================================================================================

    private suspend fun runLoop() {
        resetEngine()
        AutomationRuntimeController.updateDrawer {
            it.copy(
                stage = AutomationStage.WAITING_FOR_DRAWER_SCREEN,
                drawerStatusText = "카카오톡에서 '사진/동영상' 전체 화면을 열어 주세요."
            )
        }
        while (serviceScope.isActive) {
            val s = AutomationRuntimeController.state.value
            if (!s.isUserArmed || s.isPaused) break
            runCatching { tick() }.onFailure { e ->
                SafeLog.e("A11y", "tick failed", e)
                halt("internal_error", "앱 내부 오류로 멈췄어요. '이어서 하기'를 눌러 다시 시도해 주세요.", null, null)
            }
            delay(if (phase == Phase.SELECTING) TICK_FAST_MS else TICK_MS)
        }
    }

    private fun resetEngine() {
        phase = Phase.WAIT_GRID
        notKakaoTicks = 0
        gridLostTicks = 0
        notKakaoSince = 0L
        gridLostSince = 0L
        triedToggleMethods.clear()
        toggleTriedAtMs = 0L
        headerSignatureBeforeToggle = null
        selectModeAssumed = false
        firstTapVerified = false
        pendingVerify = null
        verifyRetries = 0
        lastTappedBounds = null
        lastActionWasCellTap = false
        forceDownloadNext = false
        anchor = null
        batchCount = 0
        pendingScroll = null
        noChangeScrolls = 0
        backwardRecovery = false
        nudgedBack = false
        useGestureScroll = true
        lastTickFingerprint = null
        downloadStableTicks = 0
    }

    private suspend fun tick() {
        val registry = HashMap<String, AccessibilityNodeInfo>()
        val root = UiNode.fromAccessibilityNode(rootInActiveWindow, registry)
        val pkg = root?.packageName.orEmpty()

        if (root == null || pkg != KAKAO_PACKAGE) {
            if (phase == Phase.WAIT_GRID) return
            // 저장 중에는 카카오톡이 시스템 창(권한·알림)을 잠깐 띄울 수 있으므로 1분까지 기다린다
            notKakaoTicks++
            if (notKakaoSince == 0L) notKakaoSince = System.currentTimeMillis()
            if (System.currentTimeMillis() - notKakaoSince >= LEFT_KAKAO_MS) {
                halt("left_kakao", "카카오톡 화면을 1분 넘게 벗어나서 멈췄어요. 카카오톡 '사진/동영상' 화면으로 돌아간 뒤 '이어서 하기'를 눌러 주세요.", root, null)
            }
            return
        }
        notKakaoTicks = 0
        notKakaoSince = 0L

        val dm = resources.displayMetrics
        val screenW = maxOf(dm.widthPixels, root.boundsRight)
        val screenH = maxOf(dm.heightPixels, root.boundsBottom)
        val info = DrawerGridAnalyzer.analyze(root, screenW, screenH, dm.density)

        // ---- 안전 검사 (기다리는 동안에는 아무것도 누르지 않으므로 멈추지 않는다) ----
        if (phase != Phase.WAIT_GRID) {
            when (val v = AutomationSafetyDetector.inspectScreen(root)) {
                is AutomationSafetyDetector.SafetyVerdict.HaltLoginOrLockScreen -> {
                    val tag = if (root.flatten().any { it.isPassword }) "password" else "lock_or_login"
                    halt(tag, v.userMessage, root, info)
                    return
                }
                is AutomationSafetyDetector.SafetyVerdict.HaltPaymentOrSensitiveScreen -> {
                    // 그리드 화면 안의 파일명·채팅방 이름에 같은 단어가 있을 수 있어 그리드가 아닐 때만 멈춘다
                    if (!info.isDrawerGrid) {
                        halt("payment", v.userMessage, root, info)
                        return
                    }
                }
                is AutomationSafetyDetector.SafetyVerdict.SelectionLimitDialogDetected -> {
                    if (phase == Phase.SELECTING || phase == Phase.DOWNLOADING) {
                        v.detectedLimit?.let { limit -> AutomationRuntimeController.updateDynamicBatchLimit(limit) }
                        v.confirmButtonNode?.let { clickNode(it, registry) }
                        forceDownloadNext = true
                        pendingVerify = null
                    }
                    return
                }
                is AutomationSafetyDetector.SafetyVerdict.ExpiredMediaDialogDetected -> {
                    v.confirmButtonNode?.let { clickNode(it, registry) }
                    return
                }
                else -> Unit
            }
        }

        info.totalCount?.let { total ->
            if (total != AutomationRuntimeController.state.value.drawerTotalCount) {
                AutomationRuntimeController.updateDrawer { it.copy(drawerTotalCount = total) }
            }
        }

        when (phase) {
            Phase.WAIT_GRID -> onWaitGrid(root, info)
            Phase.ENTER_SELECT -> onEnterSelect(root, info, registry)
            Phase.SELECTING -> onSelecting(root, info, registry)
            Phase.DOWNLOADING -> onDownloading(root, info, registry)
        }
    }

    // ---------------------------------------------------------------------------------------------

    private fun onWaitGrid(root: UiNode, info: GridInfo) {
        if (!info.isDrawerGrid) {
            setStage(AutomationStage.WAITING_FOR_DRAWER_SCREEN, "카카오톡에서 '사진/동영상' 전체 화면을 열어 주세요.")
            return
        }
        if (!dumpedGridFirstSeen) {
            dumpedGridFirstSeen = true
            writeDump("grid_first_seen", root, info)
        }
        gridLostTicks = 0
        if (info.isSelectMode) {
            phase = Phase.SELECTING
            setStage(AutomationStage.SELECTING_MEDIA_BATCH, "사진을 고르고 있어요.")
        } else {
            phase = Phase.ENTER_SELECT
            triedToggleMethods.clear()
            toggleTriedAtMs = 0L
            setStage(AutomationStage.ENABLING_MULTI_SELECT, "사진 고르기 모드를 켜고 있어요.")
        }
    }

    private suspend fun onEnterSelect(root: UiNode, info: GridInfo, registry: Map<String, AccessibilityNodeInfo>) {
        val now = System.currentTimeMillis()
        if (info.isDrawerGrid) {
            // 화면 윗부분이 바뀐 것만으로 선택 모드라고 짐작하지 않는다 (실기기에서 사진 보기가 열림).
            // 체크 칸·저장 버튼 같은 확실한 단서가 보일 때만 진행한다.
            if (info.isSelectMode) {
                selectModeAssumed = false
                toggleTriedAtMs.takeIf { it > 0 }?.let { lastToggleMethod?.let { m -> workedToggleMethod = m } }
                if (!dumpedSelectModeFirstSeen) {
                    dumpedSelectModeFirstSeen = true
                    writeDump("select_mode_first_seen", root, info)
                }
                toggleTriedAtMs = 0L
                headerSignatureBeforeToggle = null
                phase = Phase.SELECTING
                setStage(AutomationStage.SELECTING_MEDIA_BATCH, "사진을 고르고 있어요.")
                return
            }
        } else {
            if (toggleTriedAtMs > 0) {
                // 누른 버튼이 다른 화면을 열었다 → 뒤로 가서 다음 방법
                performGlobalAction(GLOBAL_ACTION_BACK)
                toggleTriedAtMs = 0L
                headerSignatureBeforeToggle = null
            }
            return
        }
        if (toggleTriedAtMs > 0 && now - toggleTriedAtMs < TOGGLE_SETTLE_MS) return
        toggleTriedAtMs = 0L

        val candidate = pickToggleCandidate(info.toggleCandidates)
        if (candidate == null) {
            halt(
                "no_select_toggle",
                "사진 고르기(체크) 버튼을 찾지 못해 멈췄어요. 카카오톡 화면 위쪽의 체크 버튼을 직접 한 번 누른 다음 '이어서 하기'를 눌러 주세요.",
                root, info
            )
            return
        }
        triedToggleMethods.add(candidate.method)
        lastToggleMethod = candidate.method
        headerSignatureBeforeToggle = headerSignature(root, info)
        val ok = if (candidate.node != null) {
            clickNode(candidate.node, registry)
        } else {
            if (isDangerousPoint(root, candidate.x, candidate.y) || info.cells.any { it.bounds.contains(candidate.x, candidate.y) }) false
            else tap(candidate.x, candidate.y)
        }
        toggleTriedAtMs = if (ok) now else 0L
    }

    private var lastToggleMethod: ToggleMethod? = null

    private fun pickToggleCandidate(candidates: List<ToggleCandidate>): ToggleCandidate? {
        workedToggleMethod?.let { m ->
            if (m !in triedToggleMethods) candidates.firstOrNull { it.method == m }?.let { return it }
        }
        return candidates.firstOrNull { it.method !in triedToggleMethods }
    }

    private suspend fun onSelecting(root: UiNode, info: GridInfo, registry: Map<String, AccessibilityNodeInfo>) {
        if (!info.isDrawerGrid) {
            gridLostTicks++
            if (gridLostSince == 0L) gridLostSince = System.currentTimeMillis()
            if (lastActionWasCellTap && gridLostTicks >= 2) {
                // 칸을 눌렀더니 사진 보기 화면이 열린 경우 (선택 모드가 아니었음)
                performGlobalAction(GLOBAL_ACTION_BACK)
                halt("selection_not_detected", "사진을 눌렀더니 사진 보기 화면이 열려서 멈췄어요. 체크 버튼을 직접 눌러 사진 고르기 모드를 켠 뒤 '이어서 하기'를 눌러 주세요.", root, info)
            } else if (System.currentTimeMillis() - gridLostSince >= LEFT_KAKAO_MS) {
                halt("left_kakao", "'사진/동영상' 화면을 1분 넘게 벗어나서 멈췄어요. 그 화면으로 돌아간 뒤 '이어서 하기'를 눌러 주세요.", root, info)
            }
            return
        }
        gridLostTicks = 0
        gridLostSince = 0L
        lastActionWasCellTap = false

        // ---- 1. 직전 스크롤 결과 확인 ----
        pendingScroll?.let { ps ->
            pendingScroll = null
            if (!checkScrollResult(ps, root, info, registry)) return
        }

        // ---- 2. 직전 탭 결과 확인 ----
        pendingVerify?.let { pv ->
            pendingVerify = null
            if (!verifyTaps(pv, root, info, registry)) return
        }

        val s = AutomationRuntimeController.state.value
        val limit = s.maxBatchSize
        batchCount = info.selectedCountText ?: maxOf(batchCount, info.selectedCells.size)
        val batch = batchCount
        if (batch != s.drawerBatchSelected) AutomationRuntimeController.updateDrawer { it.copy(drawerBatchSelected = batch) }

        if (forceDownloadNext || batch >= limit) {
            forceDownloadNext = false
            startDownload(root, info, registry, final = false)
            return
        }

        // ---- 3. 다음에 누를 칸 ----
        val anchorAbs = anchor?.let { a -> info.gridBounds?.let { g -> IntRect(a.left, a.top + g.top, a.right, a.bottom + g.top) } }
        val next = DrawerGridAnalyzer.nextCellsToSelect(info, anchorAbs, anchorTolerancePx())
        if (anchor != null && !next.startFound) {
            halt(
                "list_moved_after_download",
                "저장 뒤에 목록 위치가 바뀌어서 같은 사진을 두 번 저장하지 않도록 멈췄어요. 아직 저장 안 된 사진이 화면 맨 위에 오도록 올린 뒤 '이어서 하기'를 눌러 주세요.",
                root, info
            )
            return
        }
        if (next.cells.isNotEmpty()) {
            val fp = info.fingerprint()
            if (fp != lastTickFingerprint) {
                lastTickFingerprint = fp
                return
            }
            val remaining = limit - batch
            var toTap: List<GridCell> = if (!firstTapVerified) next.cells.take(1) else next.cells.take(remaining)
            // 이번 탭으로 한도가 딱 차는데 그 칸 뒤에 누를 칸이 화면에 없으면 한 칸 남기고 저장 →
            // 저장 뒤 다음 시작 칸이 항상 같은 화면에 보이게 한다
            if (firstTapVerified && toTap.size == remaining && toTap.size == next.cells.size && remaining > 0) {
                toTap = toTap.dropLast(1)
                if (toTap.isEmpty()) {
                    if (batch > 0) {
                        startDownload(root, info, registry, final = false)
                        return
                    }
                    toTap = next.cells.take(1)
                } else {
                    forceDownloadNext = true
                }
            }
            // 순서를 지키기 위해 안전하지 않은 칸을 만나면 거기서 끊는다
            toTap = toTap.takeWhile { c -> c.tapPoint?.let { (x, y) -> info.isSafeTapPoint(x, y) && !isDangerousPoint(root, x, y) } == true }
            if (toTap.isEmpty()) {
                halt("cell_not_safe", "누를 사진 위에 다른 버튼이 겹쳐 있어서 멈췄어요. 화면을 조금 올린 뒤 '이어서 하기'를 눌러 주세요.", root, info)
                return
            }
            val tapped = tapCells(toTap, registry)
            if (tapped.isEmpty()) return
            lastActionWasCellTap = true
            anchor = null
            pendingVerify = PendingVerify(tapped.map { it.bounds }, info.selectedCountText, info.selectedCells.size)
            setStage(AutomationStage.SELECTING_MEDIA_BATCH, "사진을 고르고 있어요. 이번 묶음 ${batch + toTap.size}개")
            return
        }

        // ---- 4. 화면에 더 누를 칸이 없으면 스크롤 ----
        if (anchor != null) {
            if (next.blockedByUntappable) {
                halt("next_cell_hidden", "다음에 고를 사진이 버튼에 가려져 있어 멈췄어요. 아직 저장 안 된 사진이 화면 맨 위에 오도록 올린 뒤 '이어서 하기'를 눌러 주세요.", root, info)
            } else {
                // 기준 칸 뒤에 아무 칸도 없음 = 목록 끝
                finishSession(root, info, "목록 끝까지 저장했어요.")
            }
            return
        }
        val requestedSoFar = AutomationRuntimeController.state.value.drawerRequestedCount
        val hadSelectedVisible = info.selectedCells.isNotEmpty()
        // 처음(또는 이어서 하기) 맨 윗줄 체크 칸이 화면 위로 잘려 있으면, 건너뛰지 않도록 한 번 살짝 내려서 다시 본다
        if (!hadSelectedVisible && next.blockedByUntappable && batch == 0) {
            if (!nudgedBack) {
                nudgedBack = true
                scrollBackSmall(info)
                lastTickFingerprint = null
                return
            }
            halt("first_row_hidden", "맨 윗줄 사진의 체크 칸이 가려져 있어 멈췄어요. 화면을 손가락으로 조금 내려서 맨 윗줄이 다 보이게 한 뒤 '이어서 하기'를 눌러 주세요.", root, info)
            return
        }
        if (!hadSelectedVisible && (batch > 0 || requestedSoFar > 0) && info.anyCellStateReadable) {
            halt("lost_position", "어디까지 골랐는지 화면에서 확인하지 못해 멈췄어요. 아직 저장 안 된 사진이 화면 맨 위에 오도록 올린 뒤 '이어서 하기'를 눌러 주세요.", root, info)
            return
        }
        setStage(AutomationStage.SCROLLING_FOR_MORE, "다음 사진을 찾고 있어요. 이번 묶음 ${batch}개")
        val used = scrollForward(info, registry)
        if (used == null) {
            onNoMovement(root, info, registry, batch)
            return
        }
        pendingScroll = PendingScroll(info.fingerprint(), info.selectedCountText, hadSelectedVisible, usedGesture = used)
        lastTickFingerprint = null
    }

    /** @return true면 이어서 진행, false면 이번 차례는 여기서 끝 */
    private suspend fun checkScrollResult(ps: PendingScroll, root: UiNode, info: GridInfo, registry: Map<String, AccessibilityNodeInfo>): Boolean {
        if (info.fingerprint() == ps.fingerprint) {
            val batch = info.selectedCountText ?: info.selectedCells.size
            onNoMovement(root, info, registry, batch)
            return false
        }
        noChangeScrolls = 0
        if (ps.prevCountText != null && info.selectedCountText != null && ps.prevCountText != info.selectedCountText) {
            halt("selection_changed_by_scroll", "화면을 넘기는 동안 선택 개수가 바뀌어서 멈췄어요.", root, info)
            return false
        }
        if (ps.hadSelectedVisible && info.selectedCells.isEmpty() && info.anyCellStateReadable) {
            if (!ps.usedGesture && !backwardRecovery) {
                // 한 번에 너무 많이 넘어감 → 되돌리고 이후로는 짧게 끌어서 넘긴다
                backwardRecovery = true
                useGestureScroll = true
                info.scrollContainer?.let { sc -> registry[sc.nodeKey]?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) }
                return false
            }
            halt("scroll_overshoot", "화면이 너무 많이 넘어가서 사진을 건너뛸 수 있어 멈췄어요. 아직 저장 안 된 사진이 화면 맨 위에 오도록 올린 뒤 '이어서 하기'를 눌러 주세요.", root, info)
            return false
        }
        backwardRecovery = false
        return true
    }

    private suspend fun onNoMovement(root: UiNode, info: GridInfo, registry: Map<String, AccessibilityNodeInfo>, batch: Int) {
        noChangeScrolls++
        if (noChangeScrolls < NO_CHANGE_SCROLLS_FOR_END) return
        noChangeScrolls = 0
        if (batch > 0) startDownload(root, info, registry, final = true)
        else finishSession(root, info, "목록 끝까지 저장했어요.")
    }

    /** @return true면 이어서 진행 */
    private suspend fun verifyTaps(pv: PendingVerify, root: UiNode, info: GridInfo, registry: Map<String, AccessibilityNodeInfo>): Boolean {
        val tapped = pv.bounds.map { b -> info.cells.firstOrNull { it.bounds == b } }
        val states = tapped.map { it?.selection ?: CellSelection.UNKNOWN }
        val cur = info.selectedCountText
        if (pv.prevCountText != null && cur != null && cur < pv.prevCountText) {
            halt("selection_decreased", "선택 개수가 오히려 줄어서 멈췄어요.", root, info)
            return false
        }
        val allSelected = states.all { it == CellSelection.SELECTED }
        val countExact = pv.prevCountText != null && cur != null && cur == pv.prevCountText + pv.bounds.size
        if (allSelected && (cur == null || pv.prevCountText == null || countExact)) {
            if (cur == null) batchCount += pv.bounds.size
            verifyRetries = 0
            if (clickMode == ClickMode.UNKNOWN) clickMode = lastClickModeUsed
            firstTapVerified = true
            selectModeAssumed = false
            return true
        }
        // 화면 갱신이 늦을 수 있으니 다시 누르기 전에 한 번 더 읽는다 (늦게 반영된 칸을 다시 누르면 선택이 풀림)
        if (!pv.waitedOnce) {
            pendingVerify = pv.copy(waitedOnce = true)
            return false
        }
        // 접근성 클릭이 먹히지 않음 → 손가락 탭으로 바꾸고 안 눌린 칸을 다시 누른다 (재시도 횟수에 넣지 않음)
        val noneRegistered = states.none { it == CellSelection.SELECTED } && (cur == null || pv.prevCountText == null || cur == pv.prevCountText)
        if (noneRegistered && lastClickModeUsed == ClickMode.NODE) {
            clickMode = ClickMode.GESTURE
            val retried = tapCells(tapped.filterNotNull(), registry)
            pendingVerify = PendingVerify(retried.map { it.bounds }, cur, info.selectedCells.size)
            lastActionWasCellTap = true
            return false
        }
        if (states.all { it == CellSelection.UNKNOWN }) {
            val countGrew = (pv.prevCountText != null && cur != null && cur > pv.prevCountText) ||
                (pv.prevCountText == null && cur != null && cur > 0)
            if (countGrew) {
                halt("cell_state_unreadable", "선택 개수는 늘었지만 어느 사진이 선택됐는지 화면에서 읽을 수 없어 멈췄어요.", root, info)
            } else {
                halt("selection_not_detected", "사진을 눌렀지만 선택됐는지 확인하지 못해 멈췄어요.", root, info)
            }
            return false
        }
        val confirmed = states.count { it == CellSelection.SELECTED }
        if (cur == null) batchCount += confirmed
        // 화면의 '선택됨, N개'가 정확히 누른 만큼만 늘었는지 (다른 칸이 눌렸거나 풀렸으면 멈춤)
        if (pv.prevCountText != null && cur != null && cur != pv.prevCountText + confirmed) {
            halt("count_mismatch", "선택 개수가 누른 개수와 달라서 멈췄어요(화면이 움직이는 중에 눌렸을 수 있어요). 카카오톡에서 '취소'를 눌러 선택을 모두 푼 뒤, 아직 저장 안 된 사진이 맨 위에 오게 하고 '이어서 하기'를 눌러 주세요.", root, info)
            return false
        }
        val notSelectedCells = tapped.filterIndexed { i, c -> c != null && states[i] == CellSelection.UNSELECTED }.filterNotNull()
        if (notSelectedCells.isNotEmpty()) {
            if (confirmed == 0 && !firstTapVerified || verifyRetries >= 1) {
                halt("selection_not_detected", "사진을 눌렀지만 선택 표시가 생기지 않아 멈췄어요.", root, info)
                return false
            }
            // 중간에 안 눌린 칸만 바로 다시 누른다 (뒤 칸이 이미 선택돼 있어 '마지막 선택 다음'으로는 다시 오지 않음)
            verifyRetries++
            firstTapVerified = true
            val retried = tapCells(notSelectedCells, registry)
            pendingVerify = PendingVerify(retried.map { it.bounds }, cur, info.selectedCells.size)
            lastActionWasCellTap = true
            return false
        }
        verifyRetries = 0
        if (clickMode == ClickMode.UNKNOWN) clickMode = lastClickModeUsed
        if (!firstTapVerified) {
            firstTapVerified = true
            selectModeAssumed = false
        }
        return true
    }

    private var lastClickModeUsed = ClickMode.GESTURE

    /**
     * 체크 칸 누르기. 체크 칸 노드가 있으면 접근성 클릭(손가락 움직임이 없어 빠르고 화면이 움직여도 정확함),
     * 그게 안 먹히는 기기면 손가락 탭.
     */
    private suspend fun tapCells(cells: List<GridCell>, registry: Map<String, AccessibilityNodeInfo>): List<GridCell> {
        val done = ArrayList<GridCell>()
        for ((i, c) in cells.withIndex()) {
            val st = AutomationRuntimeController.state.value
            if (!st.isUserArmed || st.isPaused) break
            val viaNode = clickMode != ClickMode.GESTURE &&
                c.checkNode?.let { n -> !AutomationSafetyDetector.isDestructiveNode(n) && registry[n.nodeKey]?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true } == true
            if (viaNode) {
                lastClickModeUsed = ClickMode.NODE
                if (i < cells.lastIndex) delay(NODE_CLICK_INTERVAL_MS)
            } else {
                val (x, y) = c.tapPoint ?: break
                if (!tap(x, y)) break
                lastClickModeUsed = ClickMode.GESTURE
                if (i < cells.lastIndex) delay(TAP_INTERVAL_MS)
            }
            done.add(c)
            lastTappedBounds = c.bounds
        }
        return done
    }

    // ---------------------------------------------------------------------------------------------
    // 저장
    // ---------------------------------------------------------------------------------------------

    private suspend fun startDownload(root: UiNode, info: GridInfo, registry: Map<String, AccessibilityNodeInfo>, final: Boolean) {
        val btn = info.downloadButton
        if (btn == null) {
            halt("no_download_button", "카카오톡의 저장(다운로드) 버튼을 찾지 못해 멈췄어요. 선택된 사진은 그대로 있으니 아래쪽 저장 버튼을 직접 눌러 주셔도 됩니다.", root, info)
            return
        }
        val count = info.selectedCountText ?: maxOf(info.selectedCells.size, batchCount)
        if (count <= 0) {
            if (final) finishSession(root, info, "목록 끝까지 저장했어요.")
            return
        }
        val last = info.selectedCells.lastOrNull()?.bounds ?: lastTappedBounds
        val gridTop = info.gridBounds?.top ?: 0
        anchor = last?.let { IntRect(it.left, it.top - gridTop, it.right, it.bottom - gridTop) }
        downloadBatchCount = count
        downloadIsFinal = final
        downloadStartedAt = System.currentTimeMillis()
        downloadSawProgress = false
        downloadStableTicks = 0
        downloadConfirmClicks = 0
        lastSavedToastAt = 0L
        if (!clickNode(btn, registry)) {
            halt("no_download_button", "저장 버튼을 누르지 못해 멈췄어요.", root, info)
            return
        }
        phase = Phase.DOWNLOADING
        setStage(AutomationStage.DOWNLOADING_BATCH, "카카오톡이 사진 ${count}개를 휴대폰에 저장하고 있어요.")
    }

    private suspend fun onDownloading(root: UiNode, info: GridInfo, registry: Map<String, AccessibilityNodeInfo>) {
        val now = System.currentTimeMillis()
        val elapsed = now - downloadStartedAt
        if (elapsed > DOWNLOAD_TIMEOUT_MS) {
            halt("download_timeout", "저장이 30분 넘게 끝나지 않아 멈췄어요.", root, info)
            return
        }
        if (!info.isDrawerGrid) {
            val labels = root.flatten().map { DrawerGridAnalyzer.labelOf(it) }
            val progressVisible = root.flatten().any { it.className.contains("ProgressBar") } ||
                labels.any { l -> l.contains("저장 중") || l.contains("다운로드 중") || l.contains("%") }
            if (progressVisible) {
                downloadSawProgress = true
                downloadStableTicks = 0
                return
            }
            // "N개를 저장할까요?" 같은 확인 창: 저장/확인 버튼만 누른다 (데이터 요금 경고는 누르지 않음)
            val aboutSaving = labels.any { it.contains("저장") || it.contains("다운로드") }
            val dataWarning = labels.any { l -> DATA_WARNING_WORDS.any { l.contains(it) } }
            if (aboutSaving && !dataWarning && downloadConfirmClicks < 2) {
                val confirm = root.flatten().firstOrNull { n ->
                    n.isVisibleToUser && !AutomationSafetyDetector.isDestructiveNode(n) &&
                        (n.isClickable || n.className.contains("Button")) &&
                        DrawerGridAnalyzer.labelOf(n) in CONFIRM_LABELS
                }
                if (confirm != null) {
                    downloadConfirmClicks++
                    clickNode(confirm, registry)
                    return
                }
            }
            if (elapsed > DOWNLOAD_CONFIRM_MS && !downloadSawProgress) {
                halt("download_not_confirmed", "저장 버튼을 눌렀지만 저장이 시작됐는지 확인하지 못해 멈췄어요.", root, info)
            }
            return
        }
        if (info.hasProgressIndicator) {
            downloadSawProgress = true
            downloadStableTicks = 0
            return
        }
        val remainingSelected = info.selectedCountText ?: info.selectedCells.size
        val cleared = remainingSelected == 0 || !info.isSelectMode
        val toastSeen = lastSavedToastAt >= downloadStartedAt
        if (!(cleared || downloadSawProgress || toastSeen)) {
            if (elapsed > DOWNLOAD_CONFIRM_MS) {
                halt("download_not_confirmed", "저장 버튼을 눌렀지만 1분 동안 아무 변화가 없어 멈췄어요.", root, info)
            }
            return
        }
        downloadStableTicks++
        // 선택이 풀렸으면 금방 끝난 것으로 보고, 진행 표시·토스트만 있고 선택이 남아 있으면 15초 더 기다린다
        val neededTicks = if (cleared) DOWNLOAD_STABLE_TICKS else DOWNLOAD_STABLE_TICKS_NOT_CLEARED
        if (downloadStableTicks < neededTicks || elapsed < DOWNLOAD_MIN_MS) return

        // ---- 묶음 저장 끝 ----
        AutomationRuntimeController.updateDrawer {
            it.copy(
                drawerRequestedCount = it.drawerRequestedCount + downloadBatchCount,
                drawerBatchesDone = it.drawerBatchesDone + 1,
                drawerBatchSelected = 0
            )
        }
        batchCount = 0
        persist()
        updateNotification()
        moveNewFiles(waitMs = 0L)

        if (!cleared) {
            halt("selection_kept_after_download", "저장은 됐지만 카카오톡이 선택을 풀지 않아 멈췄어요. 선택을 직접 해제한 뒤 '이어서 하기'를 눌러 주세요.", root, info)
            return
        }
        val st = AutomationRuntimeController.state.value
        val total = st.drawerTotalCount
        if (downloadIsFinal || (total != null && st.drawerRequestedCount >= total)) {
            finishSession(root, info, "전부 저장했어요.")
            return
        }
        firstTapVerified = false // 묶음마다 첫 탭을 다시 확인
        if (info.isSelectMode) {
            phase = Phase.SELECTING
            setStage(AutomationStage.SELECTING_MEDIA_BATCH, "다음 묶음을 고르고 있어요.")
        } else {
            phase = Phase.ENTER_SELECT
            triedToggleMethods.clear()
            toggleTriedAtMs = 0L
            setStage(AutomationStage.ENABLING_MULTI_SELECT, "다음 묶음을 위해 사진 고르기 모드를 켜고 있어요.")
        }
    }

    // ---------------------------------------------------------------------------------------------
    // 끝내기 / 멈추기
    // ---------------------------------------------------------------------------------------------

    private suspend fun finishSession(root: UiNode?, info: GridInfo?, message: String) {
        setStage(AutomationStage.MOVING_FILES, "저장된 사진을 백업 폴더로 옮기고 있어요.")
        moveNewFiles(waitMs = FINAL_MOVE_WAIT_MS)
        moveNewFiles(waitMs = FINAL_MOVE_WAIT_MS) // 늦게 끝난 파일까지 한 번 더
        AutomationRuntimeController.completeDrawerSession(message)
        persist()
        updateNotification()
        bringAppToFront()
    }

    private fun halt(tag: String, message: String, root: UiNode?, info: GridInfo?) {
        val path = writeDump(tag, root, info)
        AutomationRuntimeController.stopDrawerBySafety(tag, message, path)
        persist()
        updateNotification()
        // 앞선 묶음에서 저장된 파일은 지금 옮겨 둔다
        serviceScope.launch { moveNewFiles(waitMs = 0L) }
        bringAppToFront()
    }

    private suspend fun moveNewFiles(waitMs: Long) {
        if (waitMs > 0) delay(waitMs)
        val st = AutomationRuntimeController.state.value
        if (st.drawerSessionStartMs <= 0L) return
        val folder = store.folderName
        val result = withContext(Dispatchers.IO) { runCatching { mover.moveNewFiles(st.drawerSessionStartMs, folder) }.getOrNull() } ?: return
        AutomationRuntimeController.updateDrawer {
            it.copy(
                drawerMovedCount = it.drawerMovedCount + result.moved,
                drawerMoveFailedCount = it.drawerMoveFailedCount + result.failed,
                drawerMoveSkippedNoPermission = result.skippedNoPermission
            )
        }
        persist()
    }

    private fun persist() = runCatching { store.save(AutomationRuntimeController.state.value) }

    private fun setStage(stage: AutomationStage, status: String) {
        val s = AutomationRuntimeController.state.value
        if (s.stage == stage && s.drawerStatusText == status) return
        AutomationRuntimeController.updateDrawer { it.copy(stage = stage, drawerStatusText = status) }
        if (stage == AutomationStage.DOWNLOADING_BATCH || stage == AutomationStage.WAITING_FOR_DRAWER_SCREEN) updateNotification()
    }

    private fun bringAppToFront() {
        runCatching {
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }
    }

    private fun writeDump(tag: String, root: UiNode?, info: GridInfo?): String? {
        val s = AutomationRuntimeController.state.value
        val dm = resources.displayMetrics
        val kakaoVersion = runCatching { packageManager.getPackageInfo(KAKAO_PACKAGE, 0).versionName }.getOrNull()
        val header = listOf(
            "tag=$tag",
            "time=${java.util.Date()}",
            "device=${Build.MANUFACTURER} ${Build.MODEL} sdk=${Build.VERSION.SDK_INT}",
            "screen=${dm.widthPixels}x${dm.heightPixels} density=${dm.density}",
            "kakao=$kakaoVersion",
            "phase=$phase stage=${s.stage} limit=${s.maxBatchSize} batch=${s.drawerBatchSelected} requested=${s.drawerRequestedCount} total=${s.drawerTotalCount}",
            "firstTapVerified=$firstTapVerified selectModeAssumed=$selectModeAssumed toggleTried=$triedToggleMethods worked=$workedToggleMethod gesture=$useGestureScroll anchor=$anchor",
            "analyzer: ${info?.summary() ?: "(없음)"}",
            "cells: " + (info?.cells?.joinToString(" ") { "${it.row}.${it.column}:${it.selection.name.take(1)}:${"%.2f".format(it.visibleFraction)}:${it.bounds}" } ?: "")
        )
        return DiagnosticDumpWriter.write(applicationContext, tag, UiDumpFormatter.format(root, header))
    }

    // ---------------------------------------------------------------------------------------------
    // 조작
    // ---------------------------------------------------------------------------------------------

    private fun headerSignature(root: UiNode, info: GridInfo): String {
        val cellKeys = HashSet<String>()
        info.cells.forEach { c -> c.node.flatten().forEach { cellKeys.add(it.nodeKey) } }
        return root.flatten()
            .filter { it.nodeKey !in cellKeys && it.isVisibleToUser }
            .joinToString("|") { "${DrawerGridAnalyzer.labelOf(it).take(16)}:${it.isClickable}:${it.boundsLeft / 8}:${it.boundsTop / 8}" }
            .hashCode().toString()
    }

    private fun isDangerousPoint(root: UiNode, x: Float, y: Float): Boolean =
        root.flatten().any { n ->
            n.isVisibleToUser && (n.isClickable || n.className.contains("Button")) &&
                IntRect.of(n).contains(x, y) && AutomationSafetyDetector.isDestructiveNode(n)
        }

    private fun anchorTolerancePx(): Int = maxOf(10, (4 * resources.displayMetrics.density).toInt())

    private fun clickNode(node: UiNode, registry: Map<String, AccessibilityNodeInfo>): Boolean {
        if (AutomationSafetyDetector.isDestructiveNode(node)) {
            SafeLog.w("A11y", "Blocked destructive node click")
            return false
        }
        val real = registry[node.nodeKey]
        if (real != null && real.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        return false
    }

    private suspend fun tap(x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, TAP_DURATION_MS))
            .build()
        return dispatchAndAwait(gesture)
    }

    /** @return 사용한 방식(true=끌기, false=접근성 스크롤), 넘길 수 없으면 null */
    private suspend fun scrollForward(info: GridInfo, registry: Map<String, AccessibilityNodeInfo>): Boolean? {
        if (!useGestureScroll) {
            val real = info.scrollContainer?.let { registry[it.nodeKey] }
            if (real != null) {
                return if (real.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) false else null
            }
        }
        // 짧게 끌기: 터치 금지 영역을 피한 그리드 안쪽에서 보이는 높이의 절반만큼.
        // 사진 위가 아니라 칸 사이 틈에서 끌어 사진이 눌리지 않게 한다.
        val grid = info.gridBounds ?: return null
        val safeBottom = info.noTouchZones.filter { it.width > grid.width * 0.5f && it.top > grid.centerY }.minOfOrNull { it.top } ?: grid.bottom
        val usable = (safeBottom - grid.top).coerceAtLeast(1)
        // 마지막 선택 칸이 그리드 맨 위(약간 아래)에 오도록 최대한 많이 넘긴다 → 이어가기 기준은 화면에 남는다
        val lastSel = info.selectedCells.lastOrNull()?.bounds
        val margin = 24 * resources.displayMetrics.density
        val wanted = lastSel?.let { it.top - grid.top - margin } ?: (usable * 0.6f)
        val distance = wanted.coerceIn(usable * 0.2f, usable * 0.85f)
        val startY = grid.top + usable * 0.92f
        val endY = startY - distance
        val x = columnGapX(info) ?: (grid.left + grid.width * 0.5f)
        if (!info.isSafeTapPoint(x, startY)) return null
        return if (dragAndHold(x, startY, endY)) true else null
    }

    /** 끌고 나서 손가락을 잠깐 멈춘 뒤 뗀다 → 관성(플링) 없이 끈 만큼만 넘어감 */
    private suspend fun dragAndHold(x: Float, startY: Float, endY: Float): Boolean {
        val move = Path().apply {
            moveTo(x, startY)
            lineTo(x, endY)
        }
        val s1 = GestureDescription.StrokeDescription(move, 0L, SWIPE_DURATION_MS, true)
        if (!dispatchAndAwait(GestureDescription.Builder().addStroke(s1).build())) return false
        val hold = Path().apply { moveTo(x, endY) }
        val s2 = s1.continueStroke(hold, 0L, SWIPE_HOLD_MS, false)
        return dispatchAndAwait(GestureDescription.Builder().addStroke(s2).build())
    }

    /** 첫째·둘째 열 사이 틈의 x 좌표 (틈이 3px 이상일 때) */
    private fun columnGapX(info: GridInfo): Float? {
        val row = info.cells.groupBy { it.row }.values.firstOrNull { it.size >= 2 } ?: return null
        val a = row[0].bounds
        val b = row[1].bounds
        return if (b.left - a.right >= 3) (a.right + b.left) / 2f else null
    }

    /** 위로 살짝(보이는 높이의 25%) 되돌리기 */
    private suspend fun scrollBackSmall(info: GridInfo): Boolean {
        val grid = info.gridBounds ?: return false
        val x = columnGapX(info) ?: (grid.left + grid.width * 0.5f)
        val startY = grid.top + grid.height * 0.30f
        val endY = startY + grid.height * 0.25f
        if (!info.isSafeTapPoint(x, startY)) return false
        return dragAndHold(x, startY, endY)
    }

    private suspend fun dispatchAndAwait(gesture: GestureDescription): Boolean = suspendCancellableCoroutine { cont ->
        val ok = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                if (cont.isActive) cont.resume(true)
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                if (cont.isActive) cont.resume(false)
            }
        }, null)
        if (!ok && cont.isActive) cont.resume(false)
    }

    private fun updateNotification() {
        runCatching {
            BackupUploadWorker.ensureNotificationChannel(applicationContext)
            val nm = getSystemService(NotificationManager::class.java) ?: return
            val s = AutomationRuntimeController.state.value
            val open = PendingIntent.getActivity(
                this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val totalText = s.drawerTotalCount?.let { " / 전체 ${it}개" } ?: ""
            val title = when (s.stage) {
                AutomationStage.COMPLETED -> "카톡 사진 저장을 마쳤어요"
                AutomationStage.STOPPED_BY_SAFETY -> "카톡 사진 저장이 멈췄어요"
                else -> "카톡 사진을 저장하고 있어요"
            }
            val n = NotificationCompat.Builder(this, BackupUploadWorker.CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_cloud_backup)
                .setContentTitle(title)
                .setContentText("저장 요청 ${s.drawerRequestedCount}개$totalText · 폴더로 옮김 ${s.drawerMovedCount}개")
                .setOngoing(s.isUserArmed)
                .setOnlyAlertOnce(true)
                .setContentIntent(open)
                .build()
            nm.notify(DRAWER_NOTIFICATION_ID, n)
        }
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        AutomationRuntimeController.stopImmediately()
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        const val KAKAO_PACKAGE = "com.kakao.talk"
        private const val TICK_MS = 700L
        private const val TICK_FAST_MS = 220L // 사진 고르는 동안
        private const val TAP_INTERVAL_MS = 60L
        private const val TAP_DURATION_MS = 40L
        private const val NODE_CLICK_INTERVAL_MS = 15L
        private const val SWIPE_DURATION_MS = 380L
        private const val SWIPE_HOLD_MS = 120L // 끝에서 멈춰 관성 제거
        private const val TOGGLE_SETTLE_MS = 1_400L
        private const val LEFT_KAKAO_MS = 60_000L
        private const val NO_CHANGE_SCROLLS_FOR_END = 3
        private const val DOWNLOAD_STABLE_TICKS = 4
        private const val DOWNLOAD_STABLE_TICKS_NOT_CLEARED = 22 // 약 15초
        private const val DOWNLOAD_MIN_MS = 3_000L
        private const val DOWNLOAD_CONFIRM_MS = 60_000L
        private const val DOWNLOAD_TIMEOUT_MS = 30 * 60_000L
        private const val FINAL_MOVE_WAIT_MS = 4_000L
        private const val DRAWER_NOTIFICATION_ID = 4103
        private val CONFIRM_LABELS = setOf("저장", "확인", "다운로드", "내려받기", "계속", "저장하기")
        private val DATA_WARNING_WORDS = listOf("데이터", "요금", "LTE", "5G", "모바일 네트워크")
    }
}
