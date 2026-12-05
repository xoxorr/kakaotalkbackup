package com.kakaomediabackup.service

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.provider.MediaStore
import com.kakaomediabackup.util.SafeLog
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 진단 기록을 '다운로드/KakaoMediaBackup/ui_dump_날짜_태그.txt'로 저장한다.
 * MediaStore Downloads를 쓰므로 별도 권한이 필요 없다 (Android 10+).
 */
object DiagnosticDumpWriter {
    const val FOLDER = "KakaoMediaBackup"

    fun write(context: Context, tag: String, content: String): String? {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val safeTag = tag.replace(Regex("[^a-zA-Z0-9_]"), "_").take(40)
        val name = "ui_dump_${stamp}_$safeTag.txt"
        return runCatching {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$FOLDER")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
            resolver.openOutputStream(uri)?.use { it.write(content.toByteArray(Charsets.UTF_8)) }
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            "${Environment.DIRECTORY_DOWNLOADS}/$FOLDER/$name"
        }.onFailure { SafeLog.w("Dump", "dump write failed: ${it.javaClass.simpleName}") }.getOrNull()
    }
}
