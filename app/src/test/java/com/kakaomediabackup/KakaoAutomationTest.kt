package com.kakaomediabackup

import com.kakaomediabackup.automation.AutomationRuntimeController
import com.kakaomediabackup.automation.AutomationSafetyDetector
import com.kakaomediabackup.automation.KakaoScreenType
import com.kakaomediabackup.automation.KakaoUiAdapterRegistry
import com.kakaomediabackup.automation.LegacyKakaoUiAdapter
import com.kakaomediabackup.automation.ModernKakaoUiAdapter
import com.kakaomediabackup.automation.NodeLookupResult
import com.kakaomediabackup.automation.UiNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 카카오톡 접근성 자동화 및 보안 중지 조건 단위 테스트:
 * - 버전별 어댑터 선택 (v9 Legacy vs v10+ Modern)
 * - 카카오톡 UI 리소스 ID 변경 시 ContentDescription -> Text -> 구조 분석 -> 상대 좌표 폴백 동작
 * - 잠금·비밀번호 화면, 로그인 화면, 카카오페이 결제 화면 즉시 자동화 중단 검증
 * - 삭제·채팅방 나가기 버튼 클릭 원천 차단 검증
 * - 선택 개수 제한 안내 팝업에서 동적 최대 개수(예: 20개) 자동 학습 검증
 */
class KakaoAutomationTest {

    @Before
    fun resetRuntime() {
        AutomationRuntimeController.stopImmediately()
    }

    @Test
    fun `version registry selects Legacy adapter for v9 and Modern adapter for v11`() {
        assertTrue(KakaoUiAdapterRegistry.resolveAdapter("9.8.5") is LegacyKakaoUiAdapter)
        assertTrue(KakaoUiAdapterRegistry.resolveAdapter("11.4.0") is ModernKakaoUiAdapter)
        assertTrue(KakaoUiAdapterRegistry.resolveAdapter("25.2.1") is ModernKakaoUiAdapter)
    }

    @Test
    fun `five-tier lookup falls back gracefully when KakaoTalk changes resource IDs`() {
        val adapter = ModernKakaoUiAdapter()

        // 시나리오 A: Resource ID가 전혀 다른 새 버전 카카오톡이지만 ContentDescription('채팅방 서랍')이 존재하는 경우 -> 2순위 매칭
        val screenWithChangedIds = UiNode(
            nodeKey = "root",
            packageName = "com.kakao.talk",
            boundsRight = 1080,
            boundsBottom = 2640,
            children = listOf(
                UiNode(
                    nodeKey = "changed_btn",
                    packageName = "com.kakao.talk",
                    viewIdResourceName = "com.kakao.talk:id/brand_new_toolbar_icon_2027",
                    contentDescription = "채팅방 서랍 열기",
                    isClickable = true,
                    boundsLeft = 940,
                    boundsTop = 80,
                    boundsRight = 1040,
                    boundsBottom = 180
                )
            )
        )

        val resA = adapter.findChatRoomDrawerMenuButton(screenWithChangedIds)
        assertTrue(resA is NodeLookupResult.FoundNode)
        assertEquals(2, (resA as NodeLookupResult.FoundNode).matchedByPriority)
        assertEquals("changed_btn", resA.node.nodeKey)

        // 시나리오 B: ID, ContentDescription, Text 모두 없는 아이콘 전용 툴바 -> 4순위 구조 분석(우측 상단 아이콘) 매칭
        val iconOnlyToolbarScreen = UiNode(
            nodeKey = "root",
            packageName = "com.kakao.talk",
            boundsRight = 1080,
            boundsBottom = 2640,
            children = listOf(
                UiNode(
                    nodeKey = "top_right_hamburger",
                    packageName = "com.kakao.talk",
                    className = "android.widget.ImageButton",
                    isClickable = true,
                    boundsLeft = 950,
                    boundsTop = 90,
                    boundsRight = 1050,
                    boundsBottom = 190
                )
            )
        )

        val resB = adapter.findChatRoomDrawerMenuButton(iconOnlyToolbarScreen)
        assertTrue(resB is NodeLookupResult.FoundNode)
        assertEquals(4, (resB as NodeLookupResult.FoundNode).matchedByPriority)

        // 시나리오 C: 아무 노드도 노출되지 않는 커스텀 캔버스 -> 5순위 상대 좌표 비율 폴백 반환
        val emptyCustomToolbar = UiNode(
            nodeKey = "root",
            packageName = "com.kakao.talk",
            boundsRight = 1080,
            boundsBottom = 2640
        )
        val resC = adapter.findChatRoomDrawerMenuButton(emptyCustomToolbar)
        assertTrue(resC is NodeLookupResult.FallbackRelativeGesture)
    }

    @Test
    fun `safety detector halts on password lock, KakaoPay payment, and unexpected external app`() {
        // 1) 비밀번호 잠금 화면
        val passwordScreen = UiNode(
            nodeKey = "root",
            packageName = "com.kakao.talk",
            children = listOf(
                UiNode(nodeKey = "pw", isPassword = true, isVisibleToUser = true)
            )
        )
        assertTrue(
            AutomationSafetyDetector.inspectScreen(passwordScreen)
                is AutomationSafetyDetector.SafetyVerdict.HaltLoginOrLockScreen
        )

        // 2) 카카오페이 결제 화면
        val payScreen = UiNode(
            nodeKey = "root",
            packageName = "com.kakao.talk",
            children = listOf(
                UiNode(nodeKey = "pay_title", text = "카카오페이 결제하기")
            )
        )
        assertTrue(
            AutomationSafetyDetector.inspectScreen(payScreen)
                is AutomationSafetyDetector.SafetyVerdict.HaltPaymentOrSensitiveScreen
        )

        // 3) 예상치 못한 외부 뱅킹 앱 전환
        val bankScreen = UiNode(
            nodeKey = "root",
            packageName = "com.kakaobank.channel"
        )
        assertTrue(
            AutomationSafetyDetector.inspectScreen(bankScreen)
                is AutomationSafetyDetector.SafetyVerdict.HaltUnexpectedApp
        )
    }

    @Test
    fun `destructive buttons like delete or leave chatroom are strictly blocked`() {
        val deleteBtn = UiNode(
            nodeKey = "del",
            viewIdResourceName = "com.kakao.talk:id/btn_delete",
            contentDescription = "삭제",
            isClickable = true
        )
        val leaveBtn = UiNode(
            nodeKey = "leave",
            text = "채팅방 나가기",
            isClickable = true
        )
        val shareBtn = UiNode(
            nodeKey = "share",
            text = "공유",
            isClickable = true
        )

        assertTrue(AutomationSafetyDetector.isDestructiveNode(deleteBtn))
        assertTrue(AutomationSafetyDetector.isDestructiveNode(leaveBtn))
        assertFalse(AutomationSafetyDetector.isDestructiveNode(shareBtn))

        // 모아보기 하단에 삭제 버튼만 있고 공유 버튼이 없을 때 삭제 버튼을 절대 공유 버튼으로 오인하지 않음
        val archiveWithOnlyDelete = UiNode(
            nodeKey = "root",
            packageName = "com.kakao.talk",
            boundsRight = 1080,
            boundsBottom = 2640,
            children = listOf(
                UiNode(
                    nodeKey = "bottom_del",
                    text = "삭제",
                    isClickable = true,
                    boundsLeft = 50,
                    boundsTop = 2400,
                    boundsRight = 250,
                    boundsBottom = 2550
                )
            )
        )
        val shareLookup = ModernKakaoUiAdapter().findShareButtonInMediaArchive(archiveWithOnlyDelete)
        assertTrue(shareLookup is NodeLookupResult.NotFound)
    }

    @Test
    fun `selection limit dialog dynamically extracts real limit instead of fixed constant`() {
        val limitDialog = UiNode(
            nodeKey = "root",
            packageName = "com.kakao.talk",
            children = listOf(
                UiNode(nodeKey = "msg", text = "사진과 동영상은 최대 20개까지만 선택할 수 있습니다."),
                UiNode(nodeKey = "ok", text = "확인", className = "android.widget.Button", isClickable = true)
            )
        )

        val verdict = AutomationSafetyDetector.inspectScreen(limitDialog)
        assertTrue(verdict is AutomationSafetyDetector.SafetyVerdict.SelectionLimitDialogDetected)
        val limitVerdict = verdict as AutomationSafetyDetector.SafetyVerdict.SelectionLimitDialogDetected
        assertEquals(20, limitVerdict.detectedLimit)
        assertNotNull(limitVerdict.confirmButtonNode)

        // 런타임 컨트롤러에 동적 반영 검증
        AutomationRuntimeController.startUserInitiatedSession("job_1", initialMaxBatchSize = 30)
        AutomationRuntimeController.updateDynamicBatchLimit(limitVerdict.detectedLimit!!)
        assertEquals(20, AutomationRuntimeController.state.value.maxBatchSize)
    }

    @Test
    fun `detects system share chooser and finds our backup target`() {
        val adapter = ModernKakaoUiAdapter()
        val chooserRoot = UiNode(
            nodeKey = "chooser",
            packageName = "com.android.intentresolver",
            children = listOf(
                UiNode(
                    nodeKey = "tile_parent",
                    isClickable = true,
                    children = listOf(
                        UiNode(nodeKey = "label", text = "사진·동영상 안전 백업")
                    )
                )
            )
        )
        assertEquals(KakaoScreenType.SYSTEM_SHARE_CHOOSER, adapter.detectCurrentScreenType(chooserRoot))
        val target = adapter.findOurAppInSystemShareSheet(chooserRoot, listOf("사진·동영상 안전 백업"))
        assertNotNull(target)
        assertEquals("tile_parent", target!!.nodeKey)
    }
}
