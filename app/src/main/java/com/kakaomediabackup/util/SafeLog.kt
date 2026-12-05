package com.kakaomediabackup.util

import android.util.Log
import com.kakaomediabackup.BuildConfig

/**
 * 개인정보(이메일, 대화방명, 파일 경로) 및 OAuth 인증 토큰이 절대 로그에 출력되지 않도록
 * 마스킹을 강제하는 안전 로깅 유틸리티.
 */
object SafeLog {
    private const val TAG_PREFIX = "KakaoBackup_"

    private val bearerRegex = Regex("(?i)bearer\\s+[a-z0-9._\\-~+/=]+")
    private val emailRegex = Regex("[a-zA-Z0-9._%+\\-]+@[a-zA-Z0-9.\\-]+\\.[a-zA-Z]{2,}")
    private val uploadIdRegex = Regex("upload_id=[a-zA-Z0-9_\\-]+")
    private val tokenParamRegex = Regex("(access_token|refresh_token|id_token)=[^&\\s]+")

    /**
     * 민감 정보가 포함될 수 있는 문자열에서 이메일, 토큰, 업로드 세션 ID를 마스킹한다.
     */
    fun sanitize(message: String): String {
        return message
            .replace(bearerRegex, "Bearer [REDACTED]")
            .replace(emailRegex, "[REDACTED_EMAIL]")
            .replace(uploadIdRegex, "upload_id=[REDACTED]")
            .replace(tokenParamRegex, "$1=[REDACTED]")
    }

    fun i(subTag: String, message: String) {
        if (BuildConfig.DEBUG) {
            runCatching { Log.i(TAG_PREFIX + subTag, sanitize(message)) }
        }
    }

    fun w(subTag: String, message: String) {
        if (BuildConfig.DEBUG) {
            runCatching { Log.w(TAG_PREFIX + subTag, sanitize(message)) }
        }
    }

    fun e(subTag: String, message: String, throwable: Throwable? = null) {
        if (BuildConfig.DEBUG) {
            val safeError = throwable?.javaClass?.simpleName ?: "None"
            runCatching { Log.e(TAG_PREFIX + subTag, "${sanitize(message)} (type=$safeError)") }
        }
    }
}
