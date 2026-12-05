package com.kakaomediabackup

import com.kakaomediabackup.automation.CellSelection
import com.kakaomediabackup.automation.DrawerGridAnalyzer
import com.kakaomediabackup.automation.ToggleMethod
import com.kakaomediabackup.automation.UiNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 실기기(갤럭시 Z Flip, 카카오톡 26.10.2, 1248x1972)에서 받은 ui_dump를 다시 읽어 분석기를 검증한다.
 * 채팅방 이름 등 화면 글자는 '가림'으로 바꿔 두었다.
 */
class RealKakaoDumpTest {

    private fun load(name: String): UiNode {
        val text = javaClass.classLoader!!.getResourceAsStream("dumps/$name")!!.bufferedReader().readText()
        return parseDump(text)
    }

    @Test
    fun `real select mode screen - taps only the check box, never the photo`() {
        val info = DrawerGridAnalyzer.analyze(load("kakao26_drawer_select_mode.txt"), 1248, 1972, 2.25f)
        assertTrue(info.summary(), info.isDrawerGrid)
        assertTrue(info.isSelectMode)
        assertEquals(8286, info.totalCount)
        assertEquals(3, info.columns)
        // 그림자 띠(#top_gradient)를 칸으로 세지 않는다: 2 + 3 + 2(아래 잘린 줄) = 7칸
        assertEquals(info.summary(), 7, info.cells.size)
        assertTrue(info.cells.all { it.selection == CellSelection.UNSELECTED })
        // 그리드 = 칸을 직접 담은 GridView
        assertEquals(579, info.gridBounds!!.top)
        // 저장 버튼은 #save, 삭제는 절대 아님
        assertEquals("저장", info.downloadButton?.contentDescription)
        val next = DrawerGridAnalyzer.nextCellsToSelect(info, null, 10)
        assertTrue(next.cells.isNotEmpty())
        next.cells.forEach { c ->
            val (x, y) = c.tapPoint!!
            // 체크 칸 영역(#check_area: 칸 오른쪽 위 약 101x101) 안
            assertTrue("x=$x cell=${c.bounds}", x > c.bounds.right - 110 && x < c.bounds.right)
            assertTrue("y=$y cell=${c.bounds}", y > c.bounds.top && y < c.bounds.top + 110)
        }
        // 아래 잘린 줄도 체크 칸이 다 보이면 누를 수 있다
        assertEquals(7, next.cells.size)
    }

    @Test
    fun `real chat room drawer - grid found, manage button is the toggle, no coordinate guess`() {
        val info = DrawerGridAnalyzer.analyze(load("kakao26_chatroom_drawer_normal.txt"), 1248, 1972, 2.25f)
        assertTrue(info.summary(), info.isDrawerGrid)
        assertFalse(info.isSelectMode)
        assertEquals(3, info.cells.size)
        val first = info.toggleCandidates.first()
        assertEquals(ToggleMethod.LABEL, first.method)
        assertEquals("관리", first.node?.text)
        assertTrue(info.toggleCandidates.none { it.method == ToggleMethod.COORDINATE })
    }

    @Test
    fun `checked box is read as selected`() {
        val text = javaClass.classLoader!!.getResourceAsStream("dumps/kakao26_drawer_select_mode.txt")!!.bufferedReader().readText()
        // 첫 칸 체크박스를 체크된 상태로 바꾼 화면
        val checkedText = text.replaceFirst("CheckBox #checked [K]", "CheckBox #checked [KX]")
        val info = DrawerGridAnalyzer.analyze(parseDump(checkedText), 1248, 1972, 2.25f)
        assertEquals(1, info.selectedCells.size)
        val next = DrawerGridAnalyzer.nextCellsToSelect(info, null, 10)
        assertNotNull(next.cells.firstOrNull())
        assertEquals(info.cells[1].bounds, next.cells.first().bounds)
    }

    @Test
    fun `real scrolled screen - reads selected count and keeps clipped next row in its own row`() {
        val info = DrawerGridAnalyzer.analyze(load("kakao26_drawer_scrolled_selected.txt"), 1248, 1972, 2.25f)
        assertTrue(info.summary(), info.isDrawerGrid)
        assertEquals(47, info.selectedCountText)
        assertEquals(3, info.columns)
        // 아래가 잘린 다음 줄 칸([0,1765])이 윗줄 사이에 끼면 안 된다
        val rowOf1346 = info.cells.filter { it.bounds.top == 1346 }
        assertEquals(3, rowOf1346.size)
        assertTrue(rowOf1346.all { r -> r.row == rowOf1346[0].row })
        assertEquals(1765, info.cells.last().bounds.top)
        // 마지막 선택 칸([0,1346]) 다음은 같은 줄 두 번째 칸
        val next = DrawerGridAnalyzer.nextCellsToSelect(info, null, 10)
        assertEquals(418, next.cells.first().bounds.left)
        assertEquals(1346, next.cells.first().bounds.top)
    }

    companion object {
        private val lineRx = Regex("""^( *)(\S+)(.*)\[(-?\d+),(-?\d+)]\[(-?\d+),(-?\d+)]\s*$""")
        private val idRx = Regex("""#(\S+)""")
        private val tRx = Regex("""\bt="([^"]*)"""")
        private val dRx = Regex("""\bd="([^"]*)"""")
        private val flagRx = Regex("""\[([A-Za-z]+)]""")

        /** UiDumpFormatter 출력 → UiNode 트리 */
        fun parseDump(text: String): UiNode {
            data class Raw(val depth: Int, val node: UiNode, val children: MutableList<Raw> = mutableListOf())
            val stack = ArrayList<Raw>()
            var root: Raw? = null
            var seq = 0
            for (line in text.lines()) {
                val m = lineRx.find(line) ?: continue
                val depth = m.groupValues[1].length / 2
                val mid = m.groupValues[3]
                val flags = flagRx.findAll(mid).map { it.groupValues[1] }.lastOrNull().orEmpty()
                val node = UiNode(
                    nodeKey = "d${seq++}",
                    packageName = "com.kakao.talk",
                    className = m.groupValues[2],
                    viewIdResourceName = idRx.find(mid.substringBefore(" t=").substringBefore(" d="))?.groupValues?.get(1)?.let { "com.kakao.talk:id/$it" },
                    text = tRx.find(mid)?.groupValues?.get(1),
                    contentDescription = dRx.find(mid)?.groupValues?.get(1),
                    isClickable = 'C' in flags,
                    isCheckable = 'K' in flags,
                    isChecked = 'X' in flags,
                    isSelected = 'S' in flags,
                    isScrollable = 'R' in flags,
                    isVisibleToUser = 'h' !in flags,
                    boundsLeft = m.groupValues[4].toInt(),
                    boundsTop = m.groupValues[5].toInt(),
                    boundsRight = m.groupValues[6].toInt(),
                    boundsBottom = m.groupValues[7].toInt()
                )
                val raw = Raw(depth, node)
                while (stack.isNotEmpty() && stack.last().depth >= depth) stack.removeAt(stack.lastIndex)
                if (stack.isEmpty()) root = raw else stack.last().children.add(raw)
                stack.add(raw)
            }
            fun build(r: Raw): UiNode = r.node.copy(children = r.children.map { build(it) })
            return build(root!!)
        }
    }
}
