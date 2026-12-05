package com.kakaomediabackup.automation

/**
 * 카카오톡 버전별 UI 탐색 어댑터 인터페이스 및 구현체.
 *
 * UI 탐색 우선순위 (명세 4번 엄격 준수):
 * 1순위: Resource ID (viewIdResourceName)
 * 2순위: Content Description (접근성 설명)
 * 3순위: Text (표시 문자열)
 * 4순위: AccessibilityNodeInfo 트리 구조 분석 (툴바 우측 상단 버튼, 스크롤 가능한 그리드 셀 등)
 * 5순위: 화면 크기 비율 기반 상대 좌표 제스처 (절대 좌표 고정 지양)
 */
interface KakaoUiAdapter {
    val adapterName: String
    fun supportsVersion(kakaoVersionName: String?): Boolean

    fun detectCurrentScreenType(root: UiNode): KakaoScreenType
    fun findChatListTabAction(root: UiNode): NodeLookupResult
    fun findNextChatRoomEntry(root: UiNode, visitedRoomKeys: Set<String>): ChatRoomCandidate?
    fun findChatRoomDrawerMenuButton(root: UiNode): NodeLookupResult
    fun findMediaArchiveEntryInDrawer(root: UiNode): NodeLookupResult
    fun findMultiSelectToggleButton(root: UiNode): NodeLookupResult
    fun findSelectableMediaGridItems(root: UiNode): List<UiNode>
    fun findShareButtonInMediaArchive(root: UiNode): NodeLookupResult
    fun findScrollableContainer(root: UiNode): UiNode?
    fun findOurAppInSystemShareSheet(root: UiNode, appLabelCandidates: List<String>): UiNode?
}

enum class KakaoScreenType {
    SYSTEM_SHARE_CHOOSER,
    MEDIA_ARCHIVE_GRID,      // 사진·동영상 전체 모아보기 화면
    CHAT_DRAWER_MENU,        // 채팅방 서랍(메뉴) 화면
    CHAT_ROOM_CONVERSATION,  // 개별 채팅방 대화 화면
    MAIN_CHAT_TAB,           // 카카오톡 채팅방 목록 탭
    MAIN_OTHER_TAB,          // 친구/오픈채팅/쇼핑/더보기 등 기타 탭
    UNKNOWN
}

sealed class NodeLookupResult {
    data class FoundNode(val node: UiNode, val matchedByPriority: Int) : NodeLookupResult()
    data class FallbackRelativeGesture(val relativePoint: RelativePoint) : NodeLookupResult()
    data object NotFound : NodeLookupResult()
}

data class ChatRoomCandidate(
    val node: UiNode,
    val roomKeyHash: String
)

/**
 * 최신 카카오톡(10.x ~ 25.x+) UI 구조 대응 기본 어댑터.
 */
open class ModernKakaoUiAdapter : KakaoUiAdapter {
    override val adapterName: String = "ModernKakaoAdapter(v10+)"

    override fun supportsVersion(kakaoVersionName: String?): Boolean {
        if (kakaoVersionName.isNullOrBlank()) return true
        val major = kakaoVersionName.substringBefore('.').toIntOrNull() ?: return true
        return major >= 10
    }

    protected open val chatTabIds = listOf(
        "com.kakao.talk:id/chat_tab",
        "com.kakao.talk:id/tab_chat",
        "com.kakao.talk:id/navigation_chats"
    )

    protected open val drawerButtonIds = listOf(
        "com.kakao.talk:id/right_button",
        "com.kakao.talk:id/menu_drawer",
        "com.kakao.talk:id/action_drawer",
        "com.kakao.talk:id/btn_side_menu"
    )

    protected open val mediaArchiveEntryIds = listOf(
        "com.kakao.talk:id/media_layout",
        "com.kakao.talk:id/drawer_media",
        "com.kakao.talk:id/media_all_btn",
        "com.kakao.talk:id/photo_video_section"
    )

    protected open val multiSelectIds = listOf(
        "com.kakao.talk:id/action_manage",
        "com.kakao.talk:id/btn_select",
        "com.kakao.talk:id/menu_select",
        "com.kakao.talk:id/edit_button"
    )

    protected open val shareButtonIds = listOf(
        "com.kakao.talk:id/btn_share",
        "com.kakao.talk:id/action_share",
        "com.kakao.talk:id/share_button",
        "com.kakao.talk:id/bottom_share"
    )

    protected open val mediaGridItemIds = listOf(
        "com.kakao.talk:id/media_item",
        "com.kakao.talk:id/check_box",
        "com.kakao.talk:id/select_checkbox",
        "com.kakao.talk:id/thumbnail"
    )

    override fun detectCurrentScreenType(root: UiNode): KakaoScreenType {
        if (root.packageName in setOf("android", "com.android.intentresolver", "com.samsung.android.app.sharelive")) {
            return KakaoScreenType.SYSTEM_SHARE_CHOOSER
        }

        val nodes = root.flatten()
        val textsAndDescs = nodes.map { "${it.text.orEmpty()} ${it.contentDescription.orEmpty()}" }
        val viewIds = nodes.mapNotNull { it.viewIdResourceName }

        // 1. 사진·동영상 모아보기(보관함) 화면 판별
        val hasArchiveTitle = textsAndDescs.any {
            it.contains("사진/동영상") || it.contains("사진·동영상") ||
                (it.contains("사진") && it.contains("동영상") && !it.contains("채팅방 서랍"))
        }
        val hasMediaGrid = viewIds.any { id ->
            id.contains("media_recycler", ignoreCase = true) ||
                id.contains("drawer_media", ignoreCase = true) ||
                mediaGridItemIds.any { id.equals(it, ignoreCase = true) }
        } || countGridLikeCells(nodes) >= 3

        if (hasArchiveTitle && hasMediaGrid) {
            return KakaoScreenType.MEDIA_ARCHIVE_GRID
        }

        // 2. 채팅방 서랍(우측 메뉴) 화면 판별
        val isDrawer = textsAndDescs.any {
            it.contains("채팅방 서랍") || (it.contains("사진/동영상") && (it.contains("파일") || it.contains("링크")))
        } || viewIds.any { it.contains("drawer_layout", ignoreCase = true) && it.contains("side", ignoreCase = true) }
        if (isDrawer) {
            return KakaoScreenType.CHAT_DRAWER_MENU
        }

        // 3. 개별 채팅방 대화 화면 판별 (메시지 입력창 또는 상단 서랍 메뉴 버튼 존재)
        val hasMessageInput = nodes.any {
            it.className.contains("EditText") ||
                it.viewIdResourceName?.contains("message_edit_text", ignoreCase = true) == true ||
                it.contentDescription?.contains("메시지 입력") == true
        }
        val hasDrawerMenuIcon = nodes.any {
            val d = it.contentDescription.orEmpty()
            d.contains("채팅방 메뉴") || d.contains("서랍") || d.contains("메뉴 열기")
        }
        if (hasMessageInput || hasDrawerMenuIcon) {
            return KakaoScreenType.CHAT_ROOM_CONVERSATION
        }

        // 4. 메인 탭 화면 판별
        val hasBottomMainTabs = textsAndDescs.count {
            it.contains("친구") || it.contains("채팅") || it.contains("오픈채팅") || it.contains("더보기")
        } >= 2
        if (hasBottomMainTabs) {
            val chatTabSelected = nodes.any {
                (it.text == "채팅" || it.contentDescription?.contains("채팅 탭") == true) &&
                    (it.isSelected || it.isChecked)
            }
            val hasChatRoomList = viewIds.any { it.contains("chat_room_list", ignoreCase = true) }
            return if (chatTabSelected || hasChatRoomList) {
                KakaoScreenType.MAIN_CHAT_TAB
            } else {
                KakaoScreenType.MAIN_OTHER_TAB
            }
        }

        return KakaoScreenType.UNKNOWN
    }

    override fun findChatListTabAction(root: UiNode): NodeLookupResult {
        return findNodeByFiveTierPriority(
            root = root,
            resourceIds = chatTabIds,
            contentDescriptions = listOf("채팅 탭", "채팅"),
            texts = listOf("채팅"),
            structuralMatcher = null,
            fallbackRelativePoint = null
        )
    }

    override fun findNextChatRoomEntry(root: UiNode, visitedRoomKeys: Set<String>): ChatRoomCandidate? {
        val nodes = root.flatten()
        val candidates = nodes.filter { node ->
            !AutomationSafetyDetector.isDestructiveNode(node) &&
                node.isClickable &&
                node.isVisibleToUser &&
                node.height > 80 &&
                node.boundsTop > 120 &&
                (node.viewIdResourceName?.contains("chat", ignoreCase = true) == true ||
                    node.className.contains("ViewGroup") ||
                    node.className.contains("LinearLayout") ||
                    node.className.contains("RelativeLayout"))
        }

        for (item in candidates) {
            val subLabels = item.flatten()
                .mapNotNull { it.text ?: it.contentDescription }
                .filter { it.isNotBlank() }
            if (subLabels.isEmpty()) continue
            val stableKey = "room_${subLabels.first().hashCode()}"
            if (stableKey !in visitedRoomKeys) {
                return ChatRoomCandidate(node = item, roomKeyHash = stableKey)
            }
        }
        return null
    }

    override fun findChatRoomDrawerMenuButton(root: UiNode): NodeLookupResult {
        return findNodeByFiveTierPriority(
            root = root,
            resourceIds = drawerButtonIds,
            contentDescriptions = listOf("채팅방 메뉴", "채팅방 서랍", "메뉴", "더보기 메뉴", "사이드 메뉴"),
            texts = listOf("메뉴"),
            structuralMatcher = { nodes ->
                // 4순위 구조 분석: 상단 툴바 영역 가장 오른쪽 클릭 가능한 아이콘 버튼
                nodes.filter {
                    !AutomationSafetyDetector.isDestructiveNode(it) &&
                        it.isClickable &&
                        it.isVisibleToUser &&
                        it.boundsTop in 0..320 &&
                        it.boundsLeft > (root.width * 0.72f).takeIf { w -> w > 0 }?.toInt().let { v -> v ?: 600 }
                }.maxByOrNull { it.boundsRight }
            },
            fallbackRelativePoint = RelativePoint(xFraction = 0.92f, yFraction = 0.07f)
        )
    }

    override fun findMediaArchiveEntryInDrawer(root: UiNode): NodeLookupResult {
        return findNodeByFiveTierPriority(
            root = root,
            resourceIds = mediaArchiveEntryIds,
            contentDescriptions = listOf("사진/동영상 전체보기", "사진, 동영상", "사진/동영상", "사진·동영상"),
            texts = listOf("사진/동영상", "사진·동영상", "전체보기"),
            structuralMatcher = null,
            fallbackRelativePoint = null
        )
    }

    override fun findMultiSelectToggleButton(root: UiNode): NodeLookupResult {
        return findNodeByFiveTierPriority(
            root = root,
            resourceIds = multiSelectIds,
            contentDescriptions = listOf("선택", "관리", "여러 장 선택", "편집"),
            texts = listOf("선택", "관리"),
            structuralMatcher = { nodes ->
                // 모아보기 화면 상단 우측의 클릭 가능한 선택/체크 아이콘 탐색
                nodes.filter {
                    !AutomationSafetyDetector.isDestructiveNode(it) &&
                        it.isClickable &&
                        it.isVisibleToUser &&
                        it.boundsTop in 0..340 &&
                        it.boundsLeft > (root.width * 0.65f).toInt()
                }.maxByOrNull { it.boundsRight }
            },
            fallbackRelativePoint = RelativePoint(xFraction = 0.90f, yFraction = 0.08f)
        )
    }

    override fun findSelectableMediaGridItems(root: UiNode): List<UiNode> {
        val nodes = root.flatten()

        // 1순위: Resource ID 매칭 체크박스/미디어 셀
        val byId = nodes.filter { node ->
            !AutomationSafetyDetector.isDestructiveNode(node) &&
                node.isVisibleToUser &&
                !node.isChecked &&
                !node.isSelected &&
                node.viewIdResourceName != null &&
                mediaGridItemIds.any { id -> node.viewIdResourceName.equals(id, ignoreCase = true) }
        }
        if (byId.isNotEmpty()) {
            return byId.mapNotNull { findClickableSelfOrAncestor(root, it) }.distinctBy { it.nodeKey }
        }

        // 2~4순위: 체크 가능하거나 스크롤 그리드 안에 배치된 정사각형 근접 미디어 썸네일 셀 구조 분석
        val checkableCells = nodes.filter { node ->
            !AutomationSafetyDetector.isDestructiveNode(node) &&
                node.isVisibleToUser &&
                (node.isCheckable || node.contentDescription?.contains("사진") == true || node.contentDescription?.contains("동영상") == true) &&
                !node.isChecked &&
                !node.isSelected &&
                node.boundsTop > 160
        }
        if (checkableCells.isNotEmpty()) {
            return checkableCells.mapNotNull { findClickableSelfOrAncestor(root, it) }.distinctBy { it.nodeKey }
        }

        return nodes.filter { node ->
            !AutomationSafetyDetector.isDestructiveNode(node) &&
                node.isClickable &&
                node.isVisibleToUser &&
                !node.isSelected &&
                !node.isChecked &&
                node.width in 140..600 &&
                node.height in 140..600 &&
                kotlin.math.abs(node.width - node.height) <= 90 &&
                node.boundsTop > 180
        }
    }

    override fun findShareButtonInMediaArchive(root: UiNode): NodeLookupResult {
        return findNodeByFiveTierPriority(
            root = root,
            resourceIds = shareButtonIds,
            contentDescriptions = listOf("공유", "공유하기", "전달 및 공유", "외부로 공유"),
            texts = listOf("공유", "공유하기"),
            structuralMatcher = { nodes ->
                // 하단 액션바 좌측(보통 첫 번째 아이콘이 공유, 우측 끝은 삭제이므로 우측 끝은 엄격히 배제!)
                val screenHeight = root.height.takeIf { it > 0 } ?: 2400
                val screenWidth = root.width.takeIf { it > 0 } ?: 1080
                nodes.filter {
                    !AutomationSafetyDetector.isDestructiveNode(it) &&
                        it.isClickable &&
                        it.isVisibleToUser &&
                        it.boundsTop > (screenHeight * 0.82f).toInt() &&
                        it.boundsRight < (screenWidth * 0.45f).toInt()
                }.minByOrNull { it.boundsLeft }
            },
            fallbackRelativePoint = null // 삭제 버튼 오터치 방지를 위해 공유 버튼은 절대 맹목적 좌표 터치를 하지 않음
        )
    }

    override fun findScrollableContainer(root: UiNode): UiNode? {
        val nodes = root.flatten()
        return nodes.firstOrNull {
            it.isScrollable &&
                it.isVisibleToUser &&
                (it.className.contains("RecyclerView") ||
                    it.className.contains("GridView") ||
                    it.className.contains("ListView") ||
                    it.className.contains("ScrollView"))
        } ?: nodes.firstOrNull { it.isScrollable && it.isVisibleToUser }
    }

    override fun findOurAppInSystemShareSheet(root: UiNode, appLabelCandidates: List<String>): UiNode? {
        val nodes = root.flatten()
        for (label in appLabelCandidates) {
            val match = nodes.firstOrNull { node ->
                node.isVisibleToUser &&
                    (node.text?.contains(label, ignoreCase = true) == true ||
                        node.contentDescription?.contains(label, ignoreCase = true) == true)
            }
            if (match != null) {
                return findClickableSelfOrAncestor(root, match) ?: match
            }
        }
        return null
    }

    /**
     * 명세의 5단계 우선순위(1:ID -> 2:ContentDesc -> 3:Text -> 4:구조 분석 -> 5:상대 좌표)를 수행한다.
     */
    protected fun findNodeByFiveTierPriority(
        root: UiNode,
        resourceIds: List<String>,
        contentDescriptions: List<String>,
        texts: List<String>,
        structuralMatcher: ((List<UiNode>) -> UiNode?)?,
        fallbackRelativePoint: RelativePoint?
    ): NodeLookupResult {
        val nodes = root.flatten().filter {
            it.isVisibleToUser && !AutomationSafetyDetector.isDestructiveNode(it)
        }

        // 1순위: Resource ID
        for (id in resourceIds) {
            val matched = nodes.firstOrNull { it.viewIdResourceName.equals(id, ignoreCase = true) }
            if (matched != null) {
                val target = findClickableSelfOrAncestor(root, matched) ?: matched
                return NodeLookupResult.FoundNode(target, matchedByPriority = 1)
            }
        }

        // 2순위: Content Description
        for (desc in contentDescriptions) {
            val matched = nodes.firstOrNull {
                it.contentDescription?.contains(desc, ignoreCase = true) == true
            }
            if (matched != null) {
                val target = findClickableSelfOrAncestor(root, matched) ?: matched
                return NodeLookupResult.FoundNode(target, matchedByPriority = 2)
            }
        }

        // 3순위: Text
        for (txt in texts) {
            val matched = nodes.firstOrNull {
                it.text?.trim()?.equals(txt, ignoreCase = true) == true ||
                    it.text?.contains(txt, ignoreCase = true) == true
            }
            if (matched != null) {
                val target = findClickableSelfOrAncestor(root, matched) ?: matched
                return NodeLookupResult.FoundNode(target, matchedByPriority = 3)
            }
        }

        // 4순위: AccessibilityNodeInfo 트리 구조 분석
        val structural = structuralMatcher?.invoke(nodes)
        if (structural != null && !AutomationSafetyDetector.isDestructiveNode(structural)) {
            return NodeLookupResult.FoundNode(structural, matchedByPriority = 4)
        }

        // 5순위: 상대 좌표 제스처
        if (fallbackRelativePoint != null) {
            return NodeLookupResult.FallbackRelativeGesture(fallbackRelativePoint)
        }

        return NodeLookupResult.NotFound
    }

    protected fun findClickableSelfOrAncestor(root: UiNode, target: UiNode): UiNode? {
        if (target.isClickable && !AutomationSafetyDetector.isDestructiveNode(target)) {
            return target
        }
        var foundClickableParent: UiNode? = null
        fun walk(current: UiNode, ancestors: List<UiNode>): Boolean {
            if (current.nodeKey == target.nodeKey) {
                foundClickableParent = ancestors.lastOrNull {
                    it.isClickable && !AutomationSafetyDetector.isDestructiveNode(it)
                }
                return true
            }
            val nextAncestors = ancestors + current
            for (child in current.children) {
                if (walk(child, nextAncestors)) return true
            }
            return false
        }
        walk(root, emptyList())
        return foundClickableParent
    }

    private fun countGridLikeCells(nodes: List<UiNode>): Int {
        return nodes.count {
            it.isVisibleToUser &&
                it.width in 140..600 &&
                it.height in 140..600 &&
                kotlin.math.abs(it.width - it.height) <= 90
        }
    }
}

/**
 * 구버전 카카오톡(v9 이하) 레이아웃 ID 호환 어댑터.
 */
class LegacyKakaoUiAdapter : ModernKakaoUiAdapter() {
    override val adapterName: String = "LegacyKakaoAdapter(v9)"

    override fun supportsVersion(kakaoVersionName: String?): Boolean {
        val major = kakaoVersionName?.substringBefore('.')?.toIntOrNull() ?: return false
        return major < 10
    }

    override val drawerButtonIds: List<String> = super.drawerButtonIds + listOf(
        "com.kakao.talk:id/chatroom_menu_button",
        "com.kakao.talk:id/nav_drawer_btn"
    )

    override val mediaArchiveEntryIds: List<String> = super.mediaArchiveEntryIds + listOf(
        "com.kakao.talk:id/side_drawer_media"
    )
}

/**
 * 설치된 카카오톡 버전에 맞는 어댑터를 선택하는 레지스트리.
 */
object KakaoUiAdapterRegistry {
    private val adapters: List<KakaoUiAdapter> = listOf(
        LegacyKakaoUiAdapter(),
        ModernKakaoUiAdapter()
    )

    fun resolveAdapter(kakaoVersionName: String?): KakaoUiAdapter {
        return adapters.firstOrNull { it.supportsVersion(kakaoVersionName) }
            ?: ModernKakaoUiAdapter()
    }
}
