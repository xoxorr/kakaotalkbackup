package com.kakaomediabackup.media

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.IntentCompat
import java.io.File

/**
 * Android 공유 Intent(ACTION_SEND, ACTION_SEND_MULTIPLE)에서 전달된 미디어 URI 목록을 안전하게 추출한다.
 * 앱 내부 비공개 디렉토리를 가리키는 악의적인 file:// URI 공격(Confused Deputy)을 차단한다.
 */
object ShareIntentParser {

    /**
     * 공유 Intent에서 중복 없는 유효한 미디어 URI 목록을 반환한다.
     */
    fun extractSharedUris(context: Context, intent: Intent?): List<Uri> {
        if (intent == null) return emptyList()
        val action = intent.action ?: return emptyList()
        if (action != Intent.ACTION_SEND && action != Intent.ACTION_SEND_MULTIPLE) {
            return emptyList()
        }

        val collected = LinkedHashSet<Uri>()

        if (action == Intent.ACTION_SEND) {
            IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                ?.let { collected.add(it) }
        } else if (action == Intent.ACTION_SEND_MULTIPLE) {
            IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                ?.forEach { uri -> if (uri != null) collected.add(uri) }
        }

        // Android 11+ 공유 시트에서 ClipData로 URI 읽기 권한과 스트림이 함께 전달되는 경우 보완 수집
        val clipData = intent.clipData
        if (clipData != null) {
            for (i in 0 until clipData.itemCount) {
                val uri = clipData.getItemAt(i)?.uri
                if (uri != null) {
                    collected.add(uri)
                }
            }
        }

        val internalDataDirPath = runCatching {
            context.applicationInfo.dataDir?.let { File(it).canonicalPath }
        }.getOrNull()

        return collected.filter { uri ->
            isSafeExternalUri(uri, internalDataDirPath)
        }
    }

    private fun isSafeExternalUri(uri: Uri, internalDataCanonicalPath: String?): Boolean {
        val scheme = uri.scheme?.lowercase() ?: return false
        return when (scheme) {
            "content" -> true
            "file" -> {
                val path = uri.path ?: return false
                val canonical = runCatching { File(path).canonicalPath }.getOrNull() ?: return false
                if (internalDataCanonicalPath != null && canonical.startsWith(internalDataCanonicalPath)) {
                    false
                } else {
                    true
                }
            }
            else -> false
        }
    }
}
