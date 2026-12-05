package com.kakaomediabackup.automation

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 안드로이드 의존성이 없는 정수 사각형. (android.graphics.Rect는 단위 테스트에서 동작하지 않으므로 직접 정의)
 */
data class IntRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
    val area: Long get() = width.toLong() * height.toLong()
    val centerX: Float get() = left + width / 2f
    val centerY: Float get() = top + height / 2f
    val isEmpty: Boolean get() = width <= 0 || height <= 0

    fun contains(x: Float, y: Float): Boolean = x >= left && x < right && y >= top && y < bottom

    fun containsRect(o: IntRect, slack: Int = 0): Boolean =
        o.left >= left - slack && o.top >= top - slack && o.right <= right + slack && o.bottom <= bottom + slack

    fun intersect(o: IntRect): IntRect? {
        val l = max(left, o.left)
        val t = max(top, o.top)
        val r = min(right, o.right)
        val b = min(bottom, o.bottom)
        return if (r > l && b > t) IntRect(l, t, r, b) else null
    }

    fun intersects(o: IntRect): Boolean = intersect(o) != null

    override fun toString(): String = "[$left,$top][$right,$bottom]"

    companion object {
        fun of(node: UiNode) = IntRect(node.boundsLeft, node.boundsTop, node.boundsRight, node.boundsBottom)
    }
}

enum class CellSelection { SELECTED, UNSELECTED, UNKNOWN }

/**
 * 그리드의 사진/동영상 한 칸.
 * @param bounds 화면에 실제로 보이는 영역(리사이클러뷰에 잘린 영역)
 * @param visibleFraction 정상 칸 높이 대비 보이는 비율
 * @param safeFraction 터치 금지 영역을 뺀 뒤 보이는 비율
 * @param tapPoint 안전하게 누를 수 있는 좌표 (없으면 null)
 */
data class GridCell(
    val node: UiNode,
    val bounds: IntRect,
    val row: Int,
    val column: Int,
    val selection: CellSelection,
    val visibleFraction: Float,
    val safeFraction: Float,
    val tapPoint: Pair<Float, Float>?,
    val tapOnCheck: Boolean = false,
    /** 체크 칸 노드 (접근성 클릭용) */
    val checkNode: UiNode? = null,
    val label: String
) {
    val isTappable: Boolean
        get() = tapPoint != null && (tapOnCheck || (visibleFraction >= MIN_TAP_FRACTION && safeFraction >= MIN_TAP_FRACTION))

    companion object {
        const val MIN_TAP_FRACTION = 0.4f
    }
}

enum class ToggleMethod { LABEL, ICON_ROW, COORDINATE }

data class ToggleCandidate(
    val method: ToggleMethod,
    val node: UiNode?,
    val x: Float,
    val y: Float
)

/**
 * '사진/동영상' 전체 화면 한 장면의 분석 결과.
 */
data class GridInfo(
    val isDrawerGrid: Boolean,
    val reason: String,
    val screenWidth: Int,
    val screenHeight: Int,
    val gridBounds: IntRect?,
    val scrollContainer: UiNode?,
    val cells: List<GridCell>,
    val columns: Int,
    val nominalCellHeight: Int,
    val selectedCountText: Int?,
    val totalCount: Int?,
    val isSelectMode: Boolean,
    val downloadButton: UiNode?,
    val toggleCandidates: List<ToggleCandidate>,
    val noTouchZones: List<IntRect>,
    val hasProgressIndicator: Boolean,
    val titleFound: Boolean
) {
    val selectedCells: List<GridCell> get() = cells.filter { it.selection == CellSelection.SELECTED }
    val anyCellStateReadable: Boolean get() = cells.any { it.selection != CellSelection.UNKNOWN }

    /** 화면 좌표가 그리드 안이고, 겹친 버튼·하단 액션바 같은 터치 금지 영역이 아닐 때만 true. */
    fun isSafeTapPoint(x: Float, y: Float): Boolean {
        val grid = gridBounds ?: return false
        if (!grid.contains(x, y)) return false
        return noTouchZones.none { it.contains(x, y) }
    }

    /** 화면 지문: 스크롤해도 바뀌지 않으면 목록 끝으로 본다. */
    fun fingerprint(): String = cells.joinToString("|") { "${it.bounds.top}:${it.bounds.left}:${it.label.take(12)}" }

    fun summary(): String = buildString {
        append("grid=").append(isDrawerGrid).append(" reason=").append(reason)
        append(" cells=").append(cells.size).append(" cols=").append(columns)
        append(" cellH=").append(nominalCellHeight)
        append(" selectMode=").append(isSelectMode)
        append(" selectedText=").append(selectedCountText)
        append(" selectedCells=").append(selectedCells.size)
        append(" unknownCells=").append(cells.count { it.selection == CellSelection.UNKNOWN })
        append(" total=").append(totalCount)
        append(" title=").append(titleFound)
        append(" download=").append(downloadButton?.let { "${it.text ?: it.contentDescription}@${IntRect.of(it)}" })
        append(" toggles=").append(toggleCandidates.joinToString { "${it.method}(${it.x.toInt()},${it.y.toInt()})" })
        append(" noTouch=").append(noTouchZones.joinToString())
        append(" progress=").append(hasProgressIndicator)
        append(" gridBounds=").append(gridBounds)
    }
}

/**
 * 카카오톡 '사진/동영상' 전체 화면(톡서랍)을 해석하는 순수 함수 모음.
 *
 * 원칙
 * - 고정 픽셀 값을 쓰지 않는다. 모든 기준은 화면 크기 대비 비율이나 dp(밀도)로 계산한다.
 * - 리소스 ID를 추측하지 않는다. 화면 모양(정사각형 칸이 가로로 2개 이상 반복)과 문구 단서로 판단한다.
 * - 저장 버튼은 문구(라벨)로만 찾는다. 좌표로 추측하지 않는다.
 */
object DrawerGridAnalyzer {

    private val titleRegex = Regex("사진\\s*[/·ㆍ,및&]?\\s*동영상")
    private val totalWithSizeRegex = Regex("([\\d,]+)\\s*개\\s*[/|·ㆍ]?\\s*[\\d.,]+\\s*(GB|MB|KB|TB)", RegexOption.IGNORE_CASE)
    private val bareCountRegex = Regex("^\\s*([\\d,]+)\\s*개\\s*$")
    private val selectedCountRegexes = listOf(
        Regex("([\\d,]+)\\s*개\\s*(?:항목\\s*)?선택"),
        // 실기기(카카오톡 26.10): 툴바 #toolbar_default_right_count_text d="선택됨, 47개"
        Regex("선택됨\\s*[,:]?\\s*([\\d,]+)\\s*개"),
        Regex("선택(?:됨|한\\s*항목|\\s*항목)?\\s*[:(]?\\s*([\\d,]+)\\s*(?:개|\\))"),
        Regex("^\\s*([\\d,]+)\\s*/\\s*\\d{2,4}\\s*$"),
        Regex("([\\d,]+)\\s*selected", RegexOption.IGNORE_CASE)
    )
    private val downloadLabelRegex = Regex(
        "^(사진\\s*|파일\\s*|기기에\\s*|휴대폰에\\s*|폰에\\s*|모두\\s*|전체\\s*|선택\\s*항목\\s*)?(저장|다운로드|내려받기|내려\\s*받기)(하기)?$"
    )
    private val selectToggleLabels = setOf("선택", "선택하기", "편집", "관리", "선택 모드", "여러 개 선택", "select", "edit")
    private val selectModeLabels = listOf("전체 선택", "선택 해제", "전체 해제", "선택 취소", "모두 선택")
    private val selectedWords = listOf("선택됨", "선택 됨", "selected", "checked", "선택 해제")
    private val unselectedWords = listOf("선택 안 됨", "선택 안됨", "선택되지 않음", "선택 안 함", "not selected", "unchecked")
    private val progressWords = listOf("저장 중", "저장중", "다운로드 중", "다운로드중", "내려받는 중", "준비 중")

    /**
     * @param density 화면 밀도(1dp = density px). 접근성 서비스에서는 resources.displayMetrics.density.
     */
    fun analyze(root: UiNode, screenWidth: Int, screenHeight: Int, density: Float): GridInfo {
        val all = ArrayList<UiNode>()
        val parent = HashMap<String, UiNode>()
        fun walk(n: UiNode, p: UiNode?) {
            all.add(n)
            if (p != null) parent[n.nodeKey] = p
            n.children.forEach { walk(it, n) }
        }
        walk(root, null)
        val visible = all.filter { it.isVisibleToUser && it.width > 0 && it.height > 0 }

        val headerLimit = (screenHeight * 0.20f).toInt()
        val titleNode = visible.firstOrNull { n ->
            n.boundsTop < headerLimit && labelOf(n).let { it.isNotEmpty() && it.length <= 20 && titleRegex.containsMatchIn(it) }
        }

        // 1. 세로 스크롤 영역들 (실기기: 바깥 ScrollView 안에 GridView가 들어 있음)
        val scrollables = visible
            .filter { it.isScrollable && it.height > screenHeight * 0.25f && it.width > screenWidth * 0.5f }
        val outerScroll = scrollables.maxByOrNull { IntRect.of(it).area }
        val searchArea = outerScroll?.let { IntRect.of(it) } ?: IntRect(0, (screenHeight * 0.10f).toInt(), screenWidth, screenHeight)
        // 스크롤 영역이 있으면 그 안의 노드만 칸 후보 (위에 겹친 버튼·하단 액션바 제외)
        val inAnyScroll = HashSet<String>()
        scrollables.forEach { sc -> sc.flatten().forEach { inAnyScroll.add(it.nodeKey) } }
        val scrollableKeys = scrollables.map { it.nodeKey }.toSet()

        // 2. 칸 후보: 화면 폭의 12~62%, 정사각형에 가까움
        val minW = screenWidth * 0.12f
        val maxW = screenWidth * 0.62f
        val raw = visible.filter { n ->
            val r = IntRect.of(n)
            r.width >= minW && r.width <= maxW &&
                searchArea.containsRect(r, slack = 2) &&
                n.nodeKey !in scrollableKeys &&
                (scrollables.isEmpty() || n.nodeKey in inAnyScroll) &&
                !n.isScrollable &&
                isCellLike(n)
        }
        val cellsRaw = pickDominantWidthGroup(raw)

        // 3. 같은 자리의 겹친 노드(아이템 FrameLayout과 안쪽 ImageView 등)는 하나로 합친다
        val merged = mergeNested(cellsRaw)

        // 칸을 직접 담고 있는 가장 작은 스크롤 영역 = 그리드 (스크롤·터치 금지 기준)
        val mergedKeys = merged.map { it.nodeKey }.toSet()
        val scroll = scrollables
            .filter { sc -> sc.flatten().any { it.nodeKey in mergedKeys } }
            .minByOrNull { IntRect.of(it).area } ?: outerScroll
        val scrollRect = scroll?.let { IntRect.of(it) }
        val scrollDescendants = HashSet<String>()
        scroll?.flatten()?.forEach { scrollDescendants.add(it.nodeKey) }

        val nominalW = merged.map { it.width }.sorted().let { if (it.isEmpty()) 0 else it[it.size / 2] }
        val nominalH = merged.map { it.height }.maxOrNull() ?: 0
        val effectiveNominalH = if (nominalH > 0) max(nominalH, (nominalW * 0.6f).toInt()) else 0

        // 4. 줄 묶기
        val rowTol = max(4, (effectiveNominalH * 0.2f).toInt())
        val sortedByTop = merged.sortedWith(compareBy({ it.boundsTop }, { it.boundsLeft }))
        val rows = ArrayList<MutableList<UiNode>>()
        for (n in sortedByTop) {
            val row = rows.lastOrNull()
            // top 기준으로만 묶는다. (위가 잘린 줄은 모두 그리드 위쪽에서 top이 같고, 아래가 잘린 줄도 top은 같다.
            // bottom까지 보면 아래가 잘린 다음 줄 칸이 윗줄에 섞여 순서가 꼬인다 — 실기기에서 확인)
            if (row != null && abs(row[0].boundsTop - n.boundsTop) <= rowTol) {
                row.add(n)
            } else {
                rows.add(mutableListOf(n))
            }
        }
        rows.forEach { r -> r.sortBy { it.boundsLeft } }
        val columns = rows.maxOfOrNull { it.size } ?: 0

        // 5. 화면 문구 단서
        val labels = visible.map { it to labelOf(it) }.filter { it.second.isNotEmpty() }
        val totalCount = findTotalCount(labels, headerLimit = (screenHeight * 0.35f).toInt())
        val cellRects = merged.map { IntRect.of(it) }
        fun insideAnyCell(n: UiNode): Boolean {
            val r = IntRect.of(n)
            return cellRects.any { it.containsRect(r, slack = 2) }
        }
        val selectedCountText = findSelectedCount(labels.filter { !insideAnyCell(it.first) })
        val hasSelectModeWords = labels.any { (n, l) -> !insideAnyCell(n) && selectModeLabels.any { l.contains(it) } }

        // 6. 저장 버튼 (라벨로만)
        val downloadButton = findDownloadButton(visible, parent, cellRects, screenWidth, screenHeight)

        // 7. 그리드 영역 / 터치 금지 영역
        val gridBounds: IntRect? = when {
            scrollRect != null -> scrollRect
            cellRects.isNotEmpty() -> IntRect(
                cellRects.minOf { it.left }, cellRects.minOf { it.top },
                cellRects.maxOf { it.right }, cellRects.maxOf { it.bottom }
            )
            else -> null
        }
        val noTouch = ArrayList<IntRect>()
        if (gridBounds != null) {
            for (n in visible) {
                if (!(n.isClickable || n.className.contains("Button"))) continue
                if (n === scroll || n === root) continue
                if (n.nodeKey in scrollDescendants) continue // 그리드 안의 칸과 그 자식
                val r = IntRect.of(n)
                if (r.area > gridBounds.area * 0.8) continue // 화면 전체를 덮는 래퍼
                if (r.intersects(gridBounds)) noTouch.add(r)
            }
            downloadButton?.let { btn ->
                // 하단 액션바: 저장 버튼이 있는 줄 전체(가로 전체)를 터치 금지로 둔다
                val barTop = btn.boundsTop - (8 * density).toInt()
                noTouch.add(IntRect(0, barTop, screenWidth, screenHeight))
            }
        }

        val selectModeByCells = merged.any { cellHasCheckable(it) }
        val isSelectMode = selectedCountText != null || hasSelectModeWords || downloadButton != null || selectModeByCells

        // 8. 칸 정보 완성
        // 실기기(카카오톡 26.10): 선택 모드에서 사진 가운데를 누르면 사진 보기가 열리고,
        // 오른쪽 위 체크 칸(#check_area / CheckBox)을 눌러야 선택된다. 체크 칸이 있으면 반드시 그곳만 누른다.
        val gridHasChecks = merged.any { findCheckTarget(it) != null }
        fun safePoint(x: Float, y: Float) = gridBounds?.contains(x, y) == true && noTouch.none { it.contains(x, y) }
        val cells = ArrayList<GridCell>()
        rows.forEachIndexed { ri, row ->
            row.forEachIndexed { ci, n ->
                val r = IntRect.of(n)
                val vis = if (effectiveNominalH > 0) (r.height.toFloat() / effectiveNominalH).coerceAtMost(1f) else 1f
                val safeArea = safeVisibleRect(r, noTouch)
                val safeFrac = if (effectiveNominalH > 0 && safeArea != null) (safeArea.height.toFloat() / effectiveNominalH).coerceAtMost(1f) else 0f
                val check = findCheckTarget(n)
                val tap: Pair<Float, Float>? = if (gridHasChecks) {
                    check?.let { c ->
                        val cr = IntRect.of(c)
                        // 체크 칸이 잘리지 않고(거의 정사각형) 그리드 안·터치 금지 밖에 있을 때만
                        val notClipped = cr.width > 0 && cr.height >= cr.width * 0.8f
                        val inside = gridBounds?.containsRect(cr, slack = 1) == true
                        if (notClipped && inside && safePoint(cr.centerX, cr.centerY)) cr.centerX to cr.centerY else null
                    }
                } else {
                    safeArea?.let { s -> (s.centerX to s.centerY).takeIf { safePoint(it.first, it.second) } }
                }
                cells.add(
                    GridCell(
                        node = n,
                        bounds = r,
                        row = ri,
                        column = ci,
                        selection = readSelection(n, isSelectMode),
                        visibleFraction = vis,
                        safeFraction = safeFrac,
                        tapPoint = tap,
                        tapOnCheck = gridHasChecks,
                        checkNode = if (gridHasChecks && tap != null) check else null,
                        label = labelOf(n).ifEmpty { n.flatten().firstNotNullOfOrNull { c -> labelOf(c).takeIf { it.isNotEmpty() } }.orEmpty() }
                    )
                )
            }
        }

        val hasProgress = visible.any { n ->
            (n.className.contains("ProgressBar") && !insideAnyCell(n)) ||
                labelOf(n).let { l -> progressWords.any { l.contains(it) } }
        }

        // 9. 그리드 판정: 한 줄에 2칸 이상 + (제목 / 전체 개수 / 선택 모드 단서)
        val hasMultiColumnRow = rows.any { it.size >= 2 }
        val cluesOk = titleNode != null || totalCount != null || isSelectMode
        val reason = when {
            !hasMultiColumnRow -> "no_multi_column_row"
            !cluesOk -> "no_title_or_count_or_select_clue"
            else -> "ok"
        }
        val isGrid = reason == "ok"

        val toggles = if (isGrid) findToggleCandidates(visible, titleNode, screenWidth, screenHeight, density, gridBounds, cellRects.minOfOrNull { it.top } ?: 0) else emptyList()

        return GridInfo(
            isDrawerGrid = isGrid,
            reason = reason,
            screenWidth = screenWidth,
            screenHeight = screenHeight,
            gridBounds = gridBounds,
            scrollContainer = scroll,
            cells = cells,
            columns = columns,
            nominalCellHeight = effectiveNominalH,
            selectedCountText = selectedCountText,
            totalCount = totalCount,
            isSelectMode = isSelectMode,
            downloadButton = downloadButton,
            toggleCandidates = toggles,
            noTouchZones = noTouch,
            hasProgressIndicator = hasProgress,
            titleFound = titleNode != null
        )
    }

    /**
     * 다음에 누를 칸들을 읽는 순서로 돌려준다.
     * - anchor(묶음 저장 직전 마지막 선택 칸의 위치)가 있으면 그 다음 칸부터
     * - 화면에 이미 선택된 칸이 있으면 마지막 선택 칸 다음부터 (중복 선택 방지)
     * - 둘 다 없으면 처음 보이는 칸부터
     * 누를 수 없는 칸(가려짐·잘림)을 만나면 거기서 멈춘다. 순서를 건너뛰면 사진이 빠지기 때문이다.
     */
    fun nextCellsToSelect(info: GridInfo, anchor: IntRect?, anchorTolerancePx: Int): NextSelection {
        val cells = info.cells
        if (cells.isEmpty()) return NextSelection(emptyList(), startFound = false, blockedByUntappable = false)
        val startIndex: Int = if (anchor != null) {
            val idx = cells.indexOfFirst { c ->
                abs(c.bounds.left - anchor.left) <= anchorTolerancePx && abs(c.bounds.bottom - anchor.bottom) <= anchorTolerancePx
            }
            if (idx < 0) return NextSelection(emptyList(), startFound = false, blockedByUntappable = false)
            idx + 1
        } else {
            val lastSel = cells.indexOfLast { it.selection == CellSelection.SELECTED }
            if (lastSel >= 0) lastSel + 1 else cells.indexOfFirst { it.visibleFraction >= GridCell.MIN_TAP_FRACTION }.coerceAtLeast(0)
        }
        val out = ArrayList<GridCell>()
        var blocked = false
        for (i in startIndex until cells.size) {
            val c = cells[i]
            if (c.selection == CellSelection.SELECTED) continue
            if (!c.isTappable) {
                blocked = true
                break
            }
            out.add(c)
        }
        return NextSelection(out, startFound = true, blockedByUntappable = blocked)
    }

    data class NextSelection(
        val cells: List<GridCell>,
        val startFound: Boolean,
        val blockedByUntappable: Boolean
    )

    // ---------------------------------------------------------------------------------------------

    fun labelOf(n: UiNode): String {
        val t = n.text?.trim().orEmpty()
        val d = n.contentDescription?.trim().orEmpty()
        return when {
            t.isNotEmpty() && d.isNotEmpty() && t != d -> "$t $d"
            t.isNotEmpty() -> t
            else -> d
        }
    }

    private fun isCellLike(n: UiNode): Boolean {
        val w = n.width.toFloat()
        val h = n.height.toFloat()
        if (w <= 0f) return false
        val ratio = h / w
        // 위·아래가 잘린 칸도 받아들이되(ratio 작음), 세로로 긴 것은 칸이 아니다
        if (ratio > 1.7f) return false
        if (ratio < 0.08f) return false
        return n.isClickable || n.isCheckable || n.className.endsWith("ImageView") || n.className.endsWith("FrameLayout") ||
            n.className.endsWith("ConstraintLayout") || n.className.endsWith("RelativeLayout") || n.className.endsWith("View")
    }

    private fun pickDominantWidthGroup(nodes: List<UiNode>): List<UiNode> {
        if (nodes.isEmpty()) return emptyList()
        val groups = ArrayList<MutableList<UiNode>>()
        for (n in nodes.sortedBy { it.width }) {
            val g = groups.lastOrNull()
            if (g != null && abs(g[0].width - n.width) <= max(3, (g[0].width * 0.04f).toInt())) g.add(n) else groups.add(mutableListOf(n))
        }
        // 서로 다른 칸 위치 수가 가장 많은 묶음 (같은 칸의 겹친 노드는 한 번만 센다)
        return groups.maxByOrNull { g -> g.map { (it.boundsLeft / 4) to (it.boundsBottom / 4) }.toSet().size } ?: emptyList()
    }

    private fun mergeNested(nodes: List<UiNode>): List<UiNode> {
        val result = ArrayList<UiNode>()
        for (n in nodes.sortedByDescending { score(it) }) {
            val r = IntRect.of(n)
            val dup = result.any { o ->
                val or = IntRect.of(o)
                val sameColumn = abs(or.left - r.left) < r.width * 0.15f && abs(or.right - r.right) < r.width * 0.15f
                val samePlace = abs(or.centerX - r.centerX) < r.width * 0.15f && abs(or.bottom - r.bottom) < max(4f, r.width * 0.15f) &&
                    abs(or.top - r.top) < max(4f, r.width * 0.15f)
                // 칸 안의 그림자 띠(#top_gradient) 같은 안쪽 노드, 또는 이미 고른 칸을 감싸는 바깥 노드
                samePlace || (sameColumn && (or.containsRect(r, slack = 2) || r.containsRect(or, slack = 2)))
            }
            if (!dup) result.add(n)
        }
        return result
    }

    private fun score(n: UiNode): Int {
        var s = 0
        if (n.isClickable) s += 4
        if (n.isCheckable) s += 2
        if (n.children.isNotEmpty()) s += 1
        return s * 100000 + n.width // 같은 점수면 큰 노드(바깥 아이템) 우선
    }

    private fun cellHasCheckable(n: UiNode): Boolean = n.flatten().any { it.isCheckable }

    /** 칸 안의 체크 칸: 누를 수 있는 #check… 영역 우선, 없으면 CheckBox 자체 */
    fun findCheckTarget(cell: UiNode): UiNode? {
        val nodes = cell.flatten().filter { it !== cell && it.isVisibleToUser && it.width > 0 && it.height > 0 }
        nodes.firstOrNull { it.isClickable && it.viewIdResourceName.orEmpty().substringAfter(":id/").lowercase().contains("check") }?.let { return it }
        return nodes.firstOrNull { it.isCheckable }
    }

    private val ordinalRegex = Regex("^\\d{1,3}$")

    fun readSelection(cell: UiNode, isSelectMode: Boolean): CellSelection {
        val nodes = cell.flatten()
        // 1) 명시적인 부정 문구가 먼저 ("선택 안 됨"은 "선택"을 포함하므로)
        val texts = nodes.map { labelOf(it).lowercase() }
        if (texts.any { t -> unselectedWords.any { t.contains(it) } }) return CellSelection.UNSELECTED
        if (nodes.any { it.isChecked } || nodes.any { it.isSelected }) return CellSelection.SELECTED
        if (texts.any { t -> selectedWords.any { t.contains(it) } }) return CellSelection.SELECTED
        if (nodes.any { it.isCheckable }) return CellSelection.UNSELECTED
        // 2) 선택 순서 숫자 배지(1, 2, 3...)는 선택 모드에서만 신호로 본다 (동영상 길이 0:15는 콜론이 있어 제외)
        if (isSelectMode && nodes.any { n -> n !== cell && ordinalRegex.matches(n.text?.trim().orEmpty()) }) return CellSelection.SELECTED
        return CellSelection.UNKNOWN
    }

    private fun safeVisibleRect(r: IntRect, noTouch: List<IntRect>): IntRect? {
        var top = r.top
        var bottom = r.bottom
        for (z in noTouch) {
            val inter = r.intersect(z) ?: continue
            // 가로 폭 대부분을 덮는 영역만 세로 범위를 깎는다. 작은 버튼은 탭 좌표 검사에서 걸러진다.
            if (inter.width < r.width * 0.5f) continue
            if (inter.top <= top && inter.bottom > top) top = inter.bottom
            if (inter.bottom >= bottom && inter.top < bottom) bottom = inter.top
        }
        return if (bottom - top > 0) IntRect(r.left, top, r.right, bottom) else null
    }

    private fun parseNumber(s: String): Int? = s.replace(",", "").toIntOrNull()

    private fun findTotalCount(labels: List<Pair<UiNode, String>>, headerLimit: Int): Int? {
        labels.forEach { (_, l) ->
            totalWithSizeRegex.find(l)?.let { m -> parseNumber(m.groupValues[1])?.let { return it } }
        }
        // "8,286개"와 "20.42 GB"가 따로 있는 경우: 크기 문구가 있는 화면에서 상단의 "N개"
        val hasSize = labels.any { (_, l) -> Regex("[\\d.]+\\s*(GB|MB|TB)", RegexOption.IGNORE_CASE).containsMatchIn(l) }
        if (hasSize) {
            return labels.filter { (n, l) -> n.boundsTop < headerLimit && bareCountRegex.matches(l) }
                .mapNotNull { (_, l) -> bareCountRegex.find(l)?.groupValues?.get(1)?.let(::parseNumber) }
                .maxOrNull()
        }
        return null
    }

    private fun findSelectedCount(labels: List<Pair<UiNode, String>>): Int? {
        for ((_, l) in labels) {
            if (l.length > 30) continue
            for (rx in selectedCountRegexes) {
                val m = rx.find(l) ?: continue
                val v = parseNumber(m.groupValues[1]) ?: continue
                return v
            }
        }
        return null
    }

    private fun findDownloadButton(
        visible: List<UiNode>,
        parent: Map<String, UiNode>,
        cellRects: List<IntRect>,
        screenWidth: Int,
        screenHeight: Int
    ): UiNode? {
        val screenArea = screenWidth.toLong() * screenHeight
        val candidates = visible.filter { n ->
            if (AutomationSafetyDetector.isDestructiveNode(n)) return@filter false
            val r = IntRect.of(n)
            if (cellRects.any { it.containsRect(r, slack = 2) }) return@filter false
            val l = labelOf(n)
            val id = n.viewIdResourceName.orEmpty().substringAfter(":id/").lowercase()
            val byText = l.isNotEmpty() && (downloadLabelRegex.matches(l.replace(" ", "").let { compact -> if (downloadLabelRegex.matches(compact)) compact else l }) ||
                l.equals("download", ignoreCase = true) || l.equals("save", ignoreCase = true))
            val byId = id == "download" || id == "save" || id.endsWith("_download") || id.endsWith("download_button") || id.startsWith("btn_download") || id.startsWith("download_btn")
            byText || byId
        }
        for (c in candidates.sortedByDescending { it.boundsTop }) {
            var target: UiNode? = c
            var guard = 0
            while (target != null && !target.isClickable && guard < 4) {
                target = parent[target.nodeKey]
                guard++
            }
            if (target == null || !target.isClickable) continue
            if (IntRect.of(target).area > screenArea * 0.25) continue
            if (AutomationSafetyDetector.isDestructiveNode(target)) continue
            return target
        }
        return null
    }

    private fun findToggleCandidates(
        visible: List<UiNode>,
        titleNode: UiNode?,
        screenWidth: Int,
        screenHeight: Int,
        density: Float,
        gridBounds: IntRect?,
        firstCellTop: Int
    ): List<ToggleCandidate> {
        val out = ArrayList<ToggleCandidate>()
        val headerBottom = max(gridBounds?.top?.takeIf { it > 0 } ?: (screenHeight * 0.2f).toInt(), firstCellTop)
        // ① 접근성 라벨 '선택'
        visible.firstOrNull { n ->
            n.boundsBottom <= headerBottom + (4 * density) && n.isClickable && !AutomationSafetyDetector.isDestructiveNode(n) &&
                labelOf(n).lowercase().let { it in selectToggleLabels }
        }?.let { out.add(ToggleCandidate(ToggleMethod.LABEL, it, it.centerX, it.centerY)) }

        // ② 제목 줄의 아이콘들 중 오른쪽에서 세 번째
        val titleRow = titleNode?.let { IntRect.of(it) }
        if (titleRow != null) {
            val icons = visible.filter { n ->
                n.isClickable && n.width in 1..(screenWidth * 0.2f).toInt() &&
                    n.centerY in titleRow.top.toFloat() - titleRow.height..titleRow.bottom.toFloat() + titleRow.height &&
                    n.centerX > titleRow.right && !AutomationSafetyDetector.isDestructiveNode(n)
            }.sortedByDescending { it.centerX }
                .distinctBy { (it.centerX / max(1f, 8 * density)).toInt() }
            if (icons.size >= 3) {
                val third = icons[2]
                if (out.none { it.node?.nodeKey == third.nodeKey }) out.add(ToggleCandidate(ToggleMethod.ICON_ROW, third, third.centerX, third.centerY))
            }
        }
        // ③ 좌표 추측은 하지 않는다 (실기기에서 '링크' 탭을 눌러 버림)
        return out
    }
}
