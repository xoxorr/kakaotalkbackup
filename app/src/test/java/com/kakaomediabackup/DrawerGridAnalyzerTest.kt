package com.kakaomediabackup

import com.kakaomediabackup.automation.AutomationRuntimeController
import com.kakaomediabackup.automation.CellSelection
import com.kakaomediabackup.automation.DrawerGridAnalyzer
import com.kakaomediabackup.automation.IntRect
import com.kakaomediabackup.automation.ToggleMethod
import com.kakaomediabackup.automation.UiDumpFormatter
import com.kakaomediabackup.automation.UiNode
import com.kakaomediabackup.data.AutomationStage
import com.kakaomediabackup.media.DrawerFileMover
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 화면 구조는 실제 카카오톡을 본 것이 아니라 가정해서 만든 것이다.
 * 목적: 화면 크기(폰·폴더블·태블릿)가 달라도 고정 픽셀 없이 같은 판단을 하는지 확인.
 */
class DrawerGridAnalyzerTest {

    @After
    fun tearDown() = AutomationRuntimeController.stopImmediately()

    private var keySeq = 0
    private fun key() = "k${keySeq++}"

    private data class Spec(
        val w: Int,
        val h: Int,
        val density: Float,
        val columns: Int,
        val selectMode: Boolean = false,
        val selectedCount: Int = 0,
        val countText: String? = null,
        val withActionBar: Boolean = false,
        val withSelectLabel: Boolean = false,
        val topClipFraction: Float = 0f, // 첫 줄이 위로 잘린 정도 (0이면 안 잘림)
        val extraOverlay: UiNode? = null,
        val downloadLabel: String = "저장",
        val title: String = "사진/동영상"
    )

    /** 가정한 '사진/동영상' 전체 화면 트리 */
    private fun buildScreen(s: Spec): UiNode {
        val headerH = (56 * s.density).toInt()
        val chipsH = (48 * s.density).toInt()
        val statusH = (24 * s.density).toInt()
        val rvTop = statusH + headerH + chipsH + (32 * s.density).toInt()
        val rvBottom = s.h - (48 * s.density).toInt()
        val cell = s.w / s.columns
        val gap = (2 * s.density).toInt()

        val headerChildren = mutableListOf(
            UiNode(key(), className = "android.widget.ImageButton", contentDescription = "뒤로 가기", isClickable = true,
                boundsLeft = 0, boundsTop = statusH, boundsRight = headerH, boundsBottom = statusH + headerH),
            UiNode(key(), className = "android.widget.TextView", text = s.title,
                boundsLeft = headerH, boundsTop = statusH, boundsRight = headerH + (120 * s.density).toInt(), boundsBottom = statusH + headerH)
        )
        // 오른쪽 아이콘 3개: 검색, 체크(선택), 더보기 (라벨 없음)
        for (i in 0 until 3) {
            val r = s.w - (i + 1) * headerH
            headerChildren.add(
                UiNode(key(), className = "android.widget.ImageView", isClickable = true,
                    contentDescription = if (s.withSelectLabel && i == 1) "선택" else null,
                    boundsLeft = r, boundsTop = statusH, boundsRight = r + headerH, boundsBottom = statusH + headerH)
            )
        }
        val countRowTop = statusH + headerH + chipsH
        val texts = mutableListOf<UiNode>()
        s.countText?.let {
            texts.add(UiNode(key(), className = "android.widget.TextView", text = it,
                boundsLeft = (16 * s.density).toInt(), boundsTop = countRowTop, boundsRight = s.w / 2, boundsBottom = rvTop))
        }
        if (s.selectMode) {
            texts.add(UiNode(key(), className = "android.widget.TextView", text = "${s.selectedCount}개 선택",
                boundsLeft = s.w / 2, boundsTop = countRowTop, boundsRight = s.w - 10, boundsBottom = rvTop))
        }

        val cells = mutableListOf<UiNode>()
        var idx = 0
        var rowTop = rvTop - (s.topClipFraction * cell).toInt()
        while (rowTop < rvBottom) {
            for (c in 0 until s.columns) {
                val l = c * cell
                val t = maxOf(rowTop, rvTop)
                val b = minOf(rowTop + cell - gap, rvBottom)
                if (b - t <= 0) continue
                val selected = s.selectMode && idx < s.selectedCount
                val children = mutableListOf(
                    UiNode(key(), className = "android.widget.ImageView", boundsLeft = l, boundsTop = t, boundsRight = l + cell - gap, boundsBottom = b)
                )
                if (s.selectMode) {
                    children.add(UiNode(key(), className = "android.widget.CheckBox", isCheckable = true, isChecked = selected,
                        boundsLeft = l + cell - gap - (24 * s.density).toInt(), boundsTop = t, boundsRight = l + cell - gap, boundsBottom = minOf(b, t + (24 * s.density).toInt())))
                }
                cells.add(
                    UiNode(key(), className = "android.widget.FrameLayout", isClickable = true, contentDescription = "사진 $idx",
                        boundsLeft = l, boundsTop = t, boundsRight = l + cell - gap, boundsBottom = b, children = children)
                )
                idx++
            }
            rowTop += cell
        }
        val rv = UiNode(key(), className = "androidx.recyclerview.widget.RecyclerView", isScrollable = true,
            boundsLeft = 0, boundsTop = rvTop, boundsRight = s.w, boundsBottom = rvBottom, children = cells)

        val rootChildren = mutableListOf<UiNode>()
        rootChildren.addAll(headerChildren)
        rootChildren.addAll(texts)
        rootChildren.add(rv)
        if (s.withActionBar) {
            val barTop = rvBottom - (64 * s.density).toInt()
            rootChildren.add(
                UiNode(key(), className = "android.widget.LinearLayout", boundsLeft = 0, boundsTop = barTop, boundsRight = s.w, boundsBottom = rvBottom,
                    children = listOf(
                        UiNode(key(), className = "android.widget.LinearLayout", isClickable = true, boundsLeft = 0, boundsTop = barTop, boundsRight = s.w / 3, boundsBottom = rvBottom,
                            children = listOf(UiNode(key(), className = "android.widget.TextView", text = "공유", boundsLeft = 10, boundsTop = barTop, boundsRight = s.w / 3 - 10, boundsBottom = rvBottom))),
                        UiNode(key(), className = "android.widget.LinearLayout", isClickable = true, boundsLeft = s.w / 3, boundsTop = barTop, boundsRight = 2 * s.w / 3, boundsBottom = rvBottom,
                            children = listOf(UiNode(key(), className = "android.widget.TextView", text = s.downloadLabel, boundsLeft = s.w / 3 + 10, boundsTop = barTop, boundsRight = 2 * s.w / 3 - 10, boundsBottom = rvBottom))),
                        UiNode(key(), className = "android.widget.Button", text = "삭제", isClickable = true, boundsLeft = 2 * s.w / 3, boundsTop = barTop, boundsRight = s.w, boundsBottom = rvBottom)
                    ))
            )
        }
        s.extraOverlay?.let { rootChildren.add(it) }
        return UiNode(key(), packageName = "com.kakao.talk", className = "android.widget.FrameLayout",
            boundsLeft = 0, boundsTop = 0, boundsRight = s.w, boundsBottom = s.h, children = rootChildren)
    }

    @Test
    fun `phone 1080x2640 normal mode is recognized with total count and toggle candidates`() {
        val spec = Spec(1080, 2640, 2.625f, columns = 4, countText = "8,286개 / 20.42 GB")
        val info = DrawerGridAnalyzer.analyze(buildScreen(spec), spec.w, spec.h, spec.density)
        assertTrue(info.summary(), info.isDrawerGrid)
        assertEquals(4, info.columns)
        assertEquals(8286, info.totalCount)
        assertFalse(info.isSelectMode)
        assertNull(info.downloadButton)
        assertTrue(info.titleFound)
        assertTrue(info.cells.all { it.selection == CellSelection.UNKNOWN })
        // 라벨이 없으면 아이콘 줄(오른쪽에서 세 번째)만. 좌표 추측은 하지 않는다
        assertEquals(listOf(ToggleMethod.ICON_ROW), info.toggleCandidates.map { it.method })
        val third = info.toggleCandidates.first()
        assertTrue(third.x < spec.w - 2 * 56 * spec.density)
    }

    @Test
    fun `label toggle is tried first when select button has a label`() {
        val spec = Spec(1080, 2640, 2.625f, columns = 4, countText = "8,286개 / 20.42 GB", withSelectLabel = true)
        val info = DrawerGridAnalyzer.analyze(buildScreen(spec), spec.w, spec.h, spec.density)
        assertEquals(ToggleMethod.LABEL, info.toggleCandidates.first().method)
        assertEquals("선택", info.toggleCandidates.first().node?.contentDescription)
    }

    @Test
    fun `foldable 1713x2156 select mode finds save button, skips delete, starts after last selected`() {
        val spec = Spec(1713, 2156, 2.625f, columns = 5, selectMode = true, selectedCount = 7, countText = "8,286개 / 20.42 GB", withActionBar = true)
        val info = DrawerGridAnalyzer.analyze(buildScreen(spec), spec.w, spec.h, spec.density)
        assertTrue(info.summary(), info.isDrawerGrid)
        assertEquals(5, info.columns)
        assertTrue(info.isSelectMode)
        assertEquals(7, info.selectedCountText)
        assertEquals(7, info.selectedCells.size)
        val btn = info.downloadButton
        assertNotNull(btn)
        assertTrue(btn!!.isClickable)
        assertEquals("저장", btn.children.first().text)
        // 하단 액션바는 터치 금지
        val barY = spec.h - (48 * spec.density) - 10
        assertFalse(info.isSafeTapPoint(spec.w / 2f, barY))
        val next = DrawerGridAnalyzer.nextCellsToSelect(info, anchor = null, anchorTolerancePx = 10)
        assertTrue(next.startFound)
        assertEquals("사진 7", next.cells.first().node.contentDescription)
        // 누를 칸은 모두 터치 금지 영역 밖
        assertTrue(next.cells.all { c -> info.isSafeTapPoint(c.tapPoint!!.first, c.tapPoint!!.second) })
        // 체크 칸만 누르고, 체크 칸이 액션바 쪽이면 누르지 않는다
        assertTrue(next.cells.all { c -> c.tapOnCheck && c.tapPoint!!.second < spec.h - (48 + 64) * spec.density })
    }

    @Test
    fun `tablet 2560x1600 landscape with clipped first row starts at first mostly visible cell`() {
        val spec = Spec(2560, 1600, 2.0f, columns = 8, countText = "1,234개 / 3.1 GB", topClipFraction = 0.75f)
        val info = DrawerGridAnalyzer.analyze(buildScreen(spec), spec.w, spec.h, spec.density)
        assertTrue(info.summary(), info.isDrawerGrid)
        assertEquals(8, info.columns)
        assertEquals(1234, info.totalCount)
        val first = info.cells.first()
        assertTrue(first.visibleFraction < 0.4f)
        assertFalse(first.isTappable)
        val next = DrawerGridAnalyzer.nextCellsToSelect(info, null, 10)
        assertEquals("사진 8", next.cells.first().node.contentDescription)
    }

    @Test
    fun `anchor after download continues from next cell or reports moved list`() {
        val spec = Spec(1080, 2640, 2.625f, columns = 4, selectMode = true, selectedCount = 0, countText = "8,286개 / 20.42 GB", withActionBar = true)
        val info = DrawerGridAnalyzer.analyze(buildScreen(spec), spec.w, spec.h, spec.density)
        val anchorCell = info.cells[5]
        val ok = DrawerGridAnalyzer.nextCellsToSelect(info, anchorCell.bounds, 10)
        assertTrue(ok.startFound)
        assertEquals("사진 6", ok.cells.first().node.contentDescription)
        val moved = IntRect(anchorCell.bounds.left, anchorCell.bounds.top + 40, anchorCell.bounds.right, anchorCell.bounds.bottom + 40)
        val bad = DrawerGridAnalyzer.nextCellsToSelect(info, moved, 10)
        assertFalse(bad.startFound)
        assertTrue(bad.cells.isEmpty())
    }

    @Test
    fun `chat list screen is not a grid`() {
        val rows = (0 until 8).map { i ->
            UiNode(key(), className = "android.widget.LinearLayout", isClickable = true, text = "채팅방 $i",
                boundsLeft = 0, boundsTop = 300 + i * 200, boundsRight = 1080, boundsBottom = 490 + i * 200)
        }
        val root = UiNode(key(), packageName = "com.kakao.talk", boundsRight = 1080, boundsBottom = 2400,
            children = listOf(UiNode(key(), className = "androidx.recyclerview.widget.RecyclerView", isScrollable = true,
                boundsLeft = 0, boundsTop = 300, boundsRight = 1080, boundsBottom = 2300, children = rows)))
        val info = DrawerGridAnalyzer.analyze(root, 1080, 2400, 2.625f)
        assertFalse(info.isDrawerGrid)
    }

    @Test
    fun `grid without title count or select clue is not treated as drawer`() {
        val spec = Spec(1080, 2640, 2.625f, columns = 3, title = "채팅방 앨범")
        val info = DrawerGridAnalyzer.analyze(buildScreen(spec), spec.w, spec.h, spec.density)
        assertFalse(info.isDrawerGrid)
        assertEquals("no_title_or_count_or_select_clue", info.reason)
    }

    @Test
    fun `download label variants are found but delete-only bar gives null`() {
        listOf("다운로드", "기기에 저장", "저장하기").forEach { label ->
            val spec = Spec(1080, 2640, 2.625f, columns = 4, selectMode = true, selectedCount = 2, withActionBar = true, downloadLabel = label)
            val info = DrawerGridAnalyzer.analyze(buildScreen(spec), spec.w, spec.h, spec.density)
            assertNotNull(label, info.downloadButton)
        }
        val spec = Spec(1080, 2640, 2.625f, columns = 4, selectMode = true, selectedCount = 2, withActionBar = true, downloadLabel = "저장 공간 관리")
        val info = DrawerGridAnalyzer.analyze(buildScreen(spec), spec.w, spec.h, spec.density)
        assertNull(info.downloadButton)
    }

    @Test
    fun `floating button over grid is a no-touch zone`() {
        val fab = UiNode("fab", className = "android.widget.ImageButton", contentDescription = "맨 위로", isClickable = true,
            boundsLeft = 880, boundsTop = 2200, boundsRight = 1040, boundsBottom = 2360)
        val spec = Spec(1080, 2640, 2.625f, columns = 4, countText = "8,286개 / 20.42 GB", extraOverlay = fab)
        val info = DrawerGridAnalyzer.analyze(buildScreen(spec), spec.w, spec.h, spec.density)
        assertTrue(info.noTouchZones.any { it == IntRect(880, 2200, 1040, 2360) })
        assertFalse(info.isSafeTapPoint(960f, 2280f))
        assertTrue(info.cells.none { c -> c.tapPoint?.let { IntRect(880, 2200, 1040, 2360).contains(it.first, it.second) } == true })
    }

    @Test
    fun `cell selection reading handles negative wording and ordinal badges`() {
        val unselected = UiNode("a", contentDescription = "사진, 선택 안 됨", boundsRight = 100, boundsBottom = 100)
        assertEquals(CellSelection.UNSELECTED, DrawerGridAnalyzer.readSelection(unselected, true))
        val selected = UiNode("b", contentDescription = "사진, 선택됨", boundsRight = 100, boundsBottom = 100)
        assertEquals(CellSelection.SELECTED, DrawerGridAnalyzer.readSelection(selected, true))
        val ordinal = UiNode("c", boundsRight = 100, boundsBottom = 100, children = listOf(UiNode("c1", text = "12")))
        assertEquals(CellSelection.SELECTED, DrawerGridAnalyzer.readSelection(ordinal, true))
        assertEquals(CellSelection.UNKNOWN, DrawerGridAnalyzer.readSelection(ordinal, false))
        val video = UiNode("d", boundsRight = 100, boundsBottom = 100, children = listOf(UiNode("d1", text = "0:15")))
        assertEquals(CellSelection.UNKNOWN, DrawerGridAnalyzer.readSelection(video, true))
    }

    @Test
    fun `dump formatter clips long text and limits nodes`() {
        val long = "가".repeat(60)
        val root = UiNode("r", className = "android.widget.FrameLayout", children = (0 until 2000).map { UiNode("c$it", text = long) })
        val out = UiDumpFormatter.format(root, listOf("tag=test"))
        assertTrue(out.contains("가".repeat(24) + "…"))
        assertFalse(out.contains("가".repeat(25)))
        assertTrue(out.contains("생략"))
    }

    @Test
    fun `file mover helpers never overwrite and only touch kakao files`() {
        val existing = setOf("a.jpg", "a (1).jpg")
        assertEquals("a (2).jpg", DrawerFileMover.uniqueName({ it in existing }, "a.jpg"))
        assertEquals("b.mp4", DrawerFileMover.uniqueName({ it in existing }, "b.mp4"))
        assertEquals("noext (1)", DrawerFileMover.uniqueName({ it == "noext" }, "noext"))
        assertEquals("카톡서랍백업", DrawerFileMover.sanitizeFolderName("  "))
        assertEquals("엄마사진", DrawerFileMover.sanitizeFolderName("엄마/사진"))
        assertTrue(DrawerFileMover.isKakaoFile("com.kakao.talk", "DCIM/Camera/"))
        assertTrue(DrawerFileMover.isKakaoFile("", "Pictures/KakaoTalk/"))
        assertFalse(DrawerFileMover.isKakaoFile("com.sec.android.app.camera", "DCIM/Camera/"))
    }

    @Test
    fun `controller allows 300 batch and re-arms after safety stop`() {
        AutomationRuntimeController.startUserInitiatedSession("drawer_1", 300)
        assertEquals(300, AutomationRuntimeController.state.value.maxBatchSize)
        AutomationRuntimeController.startUserInitiatedSession("drawer_2", 1000)
        assertEquals(300, AutomationRuntimeController.state.value.maxBatchSize)
        AutomationRuntimeController.stopDrawerBySafety("no_download_button", "멈춤", null)
        assertFalse(AutomationRuntimeController.state.value.isUserArmed)
        AutomationRuntimeController.resumeSession()
        val s = AutomationRuntimeController.state.value
        assertTrue(s.isUserArmed)
        assertEquals(AutomationStage.WAITING_FOR_DRAWER_SCREEN, s.stage)
        assertNull(s.drawerStopTag)
        AutomationRuntimeController.completeDrawerSession("끝")
        AutomationRuntimeController.resumeSession()
        assertFalse(AutomationRuntimeController.state.value.isUserArmed)
    }
}
