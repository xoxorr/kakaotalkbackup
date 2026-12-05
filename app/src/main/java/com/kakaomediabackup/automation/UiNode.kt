package com.kakaomediabackup.automation

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo

/**
 * AccessibilityNodeInfo 트리를 안전하고 테스트 가능하게 다루기 위한 불변 스냅샷 노드 모델.
 *
 * 보안 원칙:
 * - 비밀번호 입력 필드(isPassword == true)의 텍스트는 즉시 빈 문자열로 마스킹하여 절대 읽지 않는다.
 * - UI 탐색 판단 후 메모리에서 즉시 폐기되며 DB나 외부로 저장·전송되지 않는다.
 */
data class UiNode(
    val nodeKey: String,
    val packageName: String = "",
    val className: String = "",
    val viewIdResourceName: String? = null,
    val contentDescription: String? = null,
    val text: String? = null,
    val isClickable: Boolean = false,
    val isCheckable: Boolean = false,
    val isChecked: Boolean = false,
    val isSelected: Boolean = false,
    val isScrollable: Boolean = false,
    val isPassword: Boolean = false,
    val isVisibleToUser: Boolean = true,
    val boundsLeft: Int = 0,
    val boundsTop: Int = 0,
    val boundsRight: Int = 0,
    val boundsBottom: Int = 0,
    val children: List<UiNode> = emptyList()
) {
    val width: Int get() = (boundsRight - boundsLeft).coerceAtLeast(0)
    val height: Int get() = (boundsBottom - boundsTop).coerceAtLeast(0)
    val centerX: Float get() = boundsLeft + (width / 2f)
    val centerY: Float get() = boundsTop + (height / 2f)

    /**
     * 자신과 모든 하위 노드를 깊이 우선 순서로 순회한 평탄화 리스트를 반환한다.
     */
    fun flatten(): List<UiNode> {
        val result = ArrayList<UiNode>()
        fun traverse(current: UiNode) {
            result.add(current)
            current.children.forEach { traverse(it) }
        }
        traverse(this)
        return result
    }

    companion object {
        private const val MAX_TREE_DEPTH = 28

        /**
         * 실제 Android AccessibilityNodeInfo로부터 UiNode 스냅샷과 액션 맵을 생성한다.
         */
        fun fromAccessibilityNode(
            root: AccessibilityNodeInfo?,
            nodeRegistry: MutableMap<String, AccessibilityNodeInfo>
        ): UiNode? {
            if (root == null) return null
            var counter = 0

            fun convert(node: AccessibilityNodeInfo, depth: Int): UiNode {
                val key = "n_${counter++}"
                nodeRegistry[key] = node
                val rect = Rect()
                node.getBoundsInScreen(rect)
                val passwordField = node.isPassword

                val childNodes = if (depth < MAX_TREE_DEPTH) {
                    buildList {
                        for (i in 0 until node.childCount) {
                            val child = node.getChild(i) ?: continue
                            add(convert(child, depth + 1))
                        }
                    }
                } else {
                    emptyList()
                }

                return UiNode(
                    nodeKey = key,
                    packageName = node.packageName?.toString().orEmpty(),
                    className = node.className?.toString().orEmpty(),
                    viewIdResourceName = node.viewIdResourceName,
                    contentDescription = if (passwordField) null else node.contentDescription?.toString(),
                    text = if (passwordField) null else node.text?.toString(),
                    isClickable = node.isClickable,
                    isCheckable = node.isCheckable,
                    isChecked = node.isChecked,
                    isSelected = node.isSelected,
                    isScrollable = node.isScrollable,
                    isPassword = passwordField,
                    isVisibleToUser = node.isVisibleToUser,
                    boundsLeft = rect.left,
                    boundsTop = rect.top,
                    boundsRight = rect.right,
                    boundsBottom = rect.bottom,
                    children = childNodes
                )
            }

            return convert(root, 0)
        }
    }
}

/**
 * 절대 좌표 대신 화면 크기 대비 비율(0.0 ~ 1.0)로 표현하는 상대 좌표 모델.
 */
data class RelativePoint(
    val xFraction: Float,
    val yFraction: Float
) {
    fun toScreenPoint(screenWidth: Int, screenHeight: Int): Pair<Float, Float> {
        val x = (screenWidth * xFraction.coerceIn(0.05f, 0.95f))
        val y = (screenHeight * yFraction.coerceIn(0.05f, 0.95f))
        return x to y
    }
}
