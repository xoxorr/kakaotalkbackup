package com.kakaomediabackup.automation

/**
 * 화면 구조(UiNode 트리)를 사람이 읽을 수 있는 텍스트로 정리한다.
 * - 화면 글자는 24자까지만 남긴다(채팅방 이름 등 개인 정보 노출 최소화).
 * - 비밀번호 칸은 UiNode 단계에서 이미 비워져 있다.
 * - 노드는 최대 1500개까지만 쓴다.
 */
object UiDumpFormatter {
    const val MAX_TEXT = 24
    const val MAX_NODES = 1500

    fun format(root: UiNode?, header: List<String> = emptyList()): String = buildString {
        header.forEach { appendLine(it) }
        appendLine("----")
        if (root == null) {
            appendLine("(화면 정보 없음)")
            return@buildString
        }
        var count = 0
        var truncated = false
        fun visit(n: UiNode, depth: Int) {
            if (count >= MAX_NODES) {
                truncated = true
                return
            }
            count++
            append("  ".repeat(depth.coerceAtMost(40)))
            append(n.className.substringAfterLast('.').ifEmpty { "?" })
            n.viewIdResourceName?.takeIf { it.isNotBlank() }?.let { append(" #").append(it.substringAfter(":id/")) }
            n.text?.takeIf { it.isNotBlank() }?.let { append(" t=\"").append(clip(it)).append('"') }
            n.contentDescription?.takeIf { it.isNotBlank() }?.let { append(" d=\"").append(clip(it)).append('"') }
            val flags = buildString {
                if (n.isClickable) append('C')
                if (n.isCheckable) append('K')
                if (n.isChecked) append('X')
                if (n.isSelected) append('S')
                if (n.isScrollable) append('R')
                if (n.isPassword) append('P')
                if (!n.isVisibleToUser) append('h')
            }
            if (flags.isNotEmpty()) append(" [").append(flags).append(']')
            append(' ').append(IntRect.of(n).toString())
            appendLine()
            n.children.forEach { visit(it, depth + 1) }
        }
        visit(root, 0)
        if (truncated) appendLine("... (${MAX_NODES}개 넘어서 생략)")
        appendLine("----")
        appendLine("flags: C=누를 수 있음 K=체크 가능 X=체크됨 S=선택됨 R=스크롤 P=비밀번호 h=안 보임")
    }

    fun clip(s: String): String {
        val one = s.replace('\n', ' ').replace('\r', ' ').replace('"', '\'')
        return if (one.length > MAX_TEXT) one.take(MAX_TEXT) + "…" else one
    }
}
