package com.kakaomediabackup.automation

/**
 * 예상하지 못한 화면, 보안·잠금 화면, 로그인 화면, 결제 화면 및 위험 버튼(삭제/나가기)을 감지하여
 * 자동화를 즉시 안전 중단시키는 보안 감지기.
 */
object AutomationSafetyDetector {

    sealed class SafetyVerdict {
        data object SafeToProceed : SafetyVerdict()
        data class HaltLoginOrLockScreen(val userMessage: String) : SafetyVerdict()
        data class HaltPaymentOrSensitiveScreen(val userMessage: String) : SafetyVerdict()
        data class HaltUnexpectedApp(val packageName: String, val userMessage: String) : SafetyVerdict()
        data class ExpiredMediaDialogDetected(val confirmButtonNode: UiNode?) : SafetyVerdict()
        data class SelectionLimitDialogDetected(
            val detectedLimit: Int?,
            val confirmButtonNode: UiNode?
        ) : SafetyVerdict()
    }

    private val allowedPackages = setOf(
        "com.kakao.talk",
        "android",
        "com.android.intentresolver",
        "com.samsung.android.app.sharelive",
        "com.kakaomediabackup"
    )

    private val lockOrLoginKeywords = listOf(
        "암호 입력",
        "잠금상태",
        "비밀번호를 입력",
        "비밀번호 입력",
        "카카오계정 로그인",
        "전화번호 인증",
        "인증번호 입력",
        "생체인증",
        "지문 인증",
        "2단계 인증"
    )

    private val paymentKeywords = listOf(
        "카카오페이",
        "결제하기",
        "송금하기",
        "선물하기",
        "주문하기",
        "카드 비밀번호",
        "계좌 비밀번호",
        "충전하기"
    )

    private val expiredKeywords = listOf(
        "저장 기간이 만료",
        "보관 기간이 만료",
        "만료된 파일",
        "원본 파일이 존재하지"
    )

    private val destructiveKeywords = listOf(
        "삭제",
        "나가기",
        "채팅방 나가기",
        "대화 내용 모두 삭제",
        "비우기",
        "차단",
        "신고",
        "숨김",
        "보관함 삭제"
    )

    private val limitNumberRegex = Regex("(\\d+)\\s*개\\s*까지만|최대\\s*(\\d+)\\s*개")

    /**
     * 현재 화면 트리를 분석하여 자동 진행이 안전한지 검사한다.
     */
    fun inspectScreen(root: UiNode): SafetyVerdict {
        val pkg = root.packageName
        if (pkg.isNotBlank() && pkg !in allowedPackages && !pkg.startsWith("com.kakaomediabackup")) {
            return SafetyVerdict.HaltUnexpectedApp(
                packageName = pkg,
                userMessage = "카카오톡 이외의 다른 화면이 나타나 안전을 위해 자동 백업을 멈추었습니다."
            )
        }

        val allNodes = root.flatten()

        // 1. 비밀번호 입력 필드가 하나라도 존재하면 즉시 중단
        if (allNodes.any { it.isPassword && it.isVisibleToUser }) {
            return SafetyVerdict.HaltLoginOrLockScreen(
                "비밀번호 또는 잠금 입력 화면이 감지되어 자동 조작을 즉시 멈추었습니다. 잠금을 해제한 뒤 다시 시작해 주세요."
            )
        }

        val combinedLabels = allNodes.mapNotNull { node ->
            val t = node.text?.trim().orEmpty()
            val d = node.contentDescription?.trim().orEmpty()
            when {
                t.isNotEmpty() && d.isNotEmpty() -> "$t $d"
                t.isNotEmpty() -> t
                d.isNotEmpty() -> d
                else -> null
            }
        }

        // 2. 로그인·본인인증·잠금 키워드 검사
        if (combinedLabels.any { label -> lockOrLoginKeywords.any { kw -> label.contains(kw) } }) {
            return SafetyVerdict.HaltLoginOrLockScreen(
                "카카오톡 잠금 또는 로그인 화면이 감지되어 자동 백업을 멈추었습니다. 직접 로그인하신 후 다시 시작해 주세요."
            )
        }

        // 3. 결제·송금·선물하기 화면 검사
        if (combinedLabels.any { label -> paymentKeywords.any { kw -> label.contains(kw) } }) {
            return SafetyVerdict.HaltPaymentOrSensitiveScreen(
                "결제 또는 송금 관련 화면이 감지되어 안전을 위해 자동 조작을 즉시 중단했습니다."
            )
        }

        // 4. 선택 개수 제한 안내 팝업 감지 (검증되지 않은 고정값 대신 실제 제한 개수 동적 추출)
        val limitText = combinedLabels.firstOrNull { text ->
            (text.contains("까지만 선택") || (text.contains("최대") && text.contains("선택할 수")))
        }
        if (limitText != null) {
            val match = limitNumberRegex.find(limitText)
            val limit = match?.groupValues?.drop(1)?.firstOrNull { it.isNotBlank() }?.toIntOrNull()
            val confirmBtn = findSafeConfirmNode(allNodes)
            return SafetyVerdict.SelectionLimitDialogDetected(
                detectedLimit = limit,
                confirmButtonNode = confirmBtn
            )
        }

        // 5. 만료된 미디어 안내 팝업 감지
        if (combinedLabels.any { label -> expiredKeywords.any { kw -> label.contains(kw) } }) {
            val confirmBtn = findSafeConfirmNode(allNodes)
            return SafetyVerdict.ExpiredMediaDialogDetected(confirmButtonNode = confirmBtn)
        }

        return SafetyVerdict.SafeToProceed
    }

    /**
     * 원본 데이터 보호 원칙: 삭제·나가기 등 파괴적 동작을 수행할 수 있는 노드는 절대 클릭하지 못하도록 차단한다.
     */
    fun isDestructiveNode(node: UiNode): Boolean {
        val combined = "${node.text.orEmpty()} ${node.contentDescription.orEmpty()} ${node.viewIdResourceName.orEmpty()}"
            .lowercase()
        if (combined.contains("delete") || combined.contains("leave") || combined.contains("remove")) {
            return true
        }
        return destructiveKeywords.any { kw -> combined.contains(kw) }
    }

    private fun findSafeConfirmNode(nodes: List<UiNode>): UiNode? {
        return nodes.firstOrNull { node ->
            !isDestructiveNode(node) &&
                (node.isClickable || node.className.contains("Button")) &&
                (node.text?.trim() in listOf("확인", "닫기", "OK") ||
                    node.contentDescription?.trim() in listOf("확인", "닫기", "OK"))
        }
    }
}
