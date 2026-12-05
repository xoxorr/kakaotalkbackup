package com.kakaomediabackup.media

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.kakaomediabackup.integrity.MediaIntegrityInspector
import com.kakaomediabackup.integrity.Sha256Hasher
import java.io.File
import java.io.FileNotFoundException
import java.util.UUID

/**
 * 카카오톡에서 전달된 Content URI의 임시 읽기 권한이 만료되기 전에
 * 앱 전용 안전 임시 저장소(filesDir/staging/)에 원본 바이트 그대로 확보하는 매니저.
 *
 * 핵심 보안 규칙:
 * - 백업 성공이 완전히 검증되기 전에는 절대 임시 파일을 삭제하지 않는다.
 */
class StagingFileManager(private val context: Context) {

    sealed class StageOutcome {
        data class Success(
            val stagedFile: File,
            val originalFileName: String,
            val reportedMimeType: String?,
            val fileSizeBytes: Long,
            val sha256: String
        ) : StageOutcome()

        data class Unavailable(
            val originalFileName: String,
            val reportedMimeType: String?,
            val reason: String
        ) : StageOutcome()

        data class InsufficientStorage(
            val originalFileName: String,
            val reason: String
        ) : StageOutcome()
    }

    private fun getJobStagingDir(jobId: String): File {
        val safeJobId = jobId.replace(Regex("[^a-zA-Z0-9_\\-]"), "_")
        return File(File(context.filesDir, "staging"), safeJobId).apply {
            if (!exists()) mkdirs()
        }
    }

    /**
     * 공유받은 URI를 읽어 임시 파일로 무변환 복사하고 SHA-256 해시를 동시에 계산한다.
     */
    fun stageSharedUri(jobId: String, uri: Uri, indexHint: Int): StageOutcome {
        val resolver = context.contentResolver
        val reportedMime = runCatching { resolver.getType(uri) }.getOrNull()
        val meta = queryDisplayNameAndSize(resolver, uri, reportedMime, indexHint)
        val stagingDir = getJobStagingDir(jobId)

        if (!MediaIntegrityInspector.hasEnoughDeviceStorage(stagingDir, meta.expectedSize.coerceAtLeast(1024L))) {
            return StageOutcome.InsufficientStorage(
                originalFileName = meta.displayName,
                reason = "휴대폰 내부 저장 공간이 부족하여 사진·동영상을 임시 보관할 수 없습니다."
            )
        }

        val safeFileName = sanitizeFileName(meta.displayName)
        val targetFile = File(stagingDir, "${UUID.randomUUID().toString().take(8)}_$safeFileName")

        return try {
            val inputStream = if (uri.scheme.equals("file", ignoreCase = true)) {
                val path = uri.path ?: return StageOutcome.Unavailable(
                    originalFileName = meta.displayName,
                    reportedMimeType = reportedMime,
                    reason = "유효하지 않은 파일 경로입니다."
                )
                val sourceFile = File(path)
                val internalCanonical = context.applicationInfo.dataDir?.let { File(it).canonicalPath }
                if (internalCanonical != null && sourceFile.canonicalPath.startsWith(internalCanonical)) {
                    throw SecurityException("앱 내부 보호 경로 접근 차단")
                }
                sourceFile.inputStream()
            } else {
                resolver.openInputStream(uri)
            } ?: return StageOutcome.Unavailable(
                originalFileName = meta.displayName,
                reportedMimeType = reportedMime,
                reason = "카카오톡에서 파일 스트림을 열 수 없습니다(보관 기간 만료 가능성)."
            )

            val copyResult = inputStream.use { input ->
                targetFile.outputStream().buffered().use { output ->
                    Sha256Hasher.copyAndHash(input, output)
                }
            }

            if (copyResult.bytesCopied <= 0L) {
                targetFile.delete()
                StageOutcome.Unavailable(
                    originalFileName = meta.displayName,
                    reportedMimeType = reportedMime,
                    reason = "전달된 파일의 크기가 0바이트입니다(만료된 사진·동영상일 수 있음)."
                )
            } else {
                StageOutcome.Success(
                    stagedFile = targetFile,
                    originalFileName = meta.displayName,
                    reportedMimeType = reportedMime,
                    fileSizeBytes = copyResult.bytesCopied,
                    sha256 = copyResult.sha256Hex
                )
            }
        } catch (_: FileNotFoundException) {
            targetFile.delete()
            StageOutcome.Unavailable(
                originalFileName = meta.displayName,
                reportedMimeType = reportedMime,
                reason = "원본 파일을 찾을 수 없습니다. 카카오톡 저장 기간이 만료되었는지 확인해 주세요."
            )
        } catch (e: SecurityException) {
            targetFile.delete()
            StageOutcome.Unavailable(
                originalFileName = meta.displayName,
                reportedMimeType = reportedMime,
                reason = "파일 읽기 권한이 만료되었습니다. 다시 공유해 주세요."
            )
        } catch (e: Exception) {
            targetFile.delete()
            StageOutcome.Unavailable(
                originalFileName = meta.displayName,
                reportedMimeType = reportedMime,
                reason = "파일 수신 중 오류가 발생했습니다 (${e.javaClass.simpleName})."
            )
        }
    }

    /**
     * 백업 성공이 검증된 항목의 임시 파일만 안전하게 삭제한다.
     */
    fun deleteVerifiedStagingFile(path: String?): Boolean {
        if (path.isNullOrBlank()) return false
        return runCatching {
            val file = File(path)
            if (file.exists()) file.delete() else true
        }.getOrDefault(false)
    }

    /**
     * 현재 임시 저장소가 사용 중인 총 용량(바이트)을 계산한다.
     */
    fun calculateTotalStagingBytes(): Long {
        val root = File(context.filesDir, "staging")
        if (!root.exists()) return 0L
        return root.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    private data class UriMeta(
        val displayName: String,
        val expectedSize: Long
    )

    private fun queryDisplayNameAndSize(
        resolver: ContentResolver,
        uri: Uri,
        mimeType: String?,
        indexHint: Int
    ): UriMeta {
        var name: String? = null
        var size = 0L

        if (uri.scheme == "content") {
            runCatching {
                resolver.query(
                    uri,
                    arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                    null,
                    null,
                    null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                            name = cursor.getString(nameIdx)
                        }
                        val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                            size = cursor.getLong(sizeIdx)
                        }
                    }
                }
            }
        } else if (uri.scheme == "file") {
            uri.path?.let { path ->
                val f = File(path)
                name = f.name
                size = f.length()
            }
        }

        val fallbackExt = extensionFromMime(mimeType)
        val finalName = if (!name.isNullOrBlank()) {
            val trimmed = name!!.trim()
            if (trimmed.contains('.')) trimmed else "$trimmed.$fallbackExt"
        } else {
            "KakaoTalk_${System.currentTimeMillis()}_${indexHint + 1}.$fallbackExt"
        }

        return UriMeta(displayName = finalName, expectedSize = size)
    }

    private fun extensionFromMime(mimeType: String?): String {
        return when (mimeType?.lowercase()) {
            "image/png" -> "png"
            "image/gif" -> "gif"
            "image/webp" -> "webp"
            "image/heic", "image/heif" -> "heic"
            "video/mp4" -> "mp4"
            "video/quicktime" -> "mov"
            "video/3gpp" -> "3gp"
            "video/webm" -> "webm"
            else -> if (mimeType?.startsWith("video/") == true) "mp4" else "jpg"
        }
    }

    private fun sanitizeFileName(raw: String): String {
        val cleaned = raw.replace(Regex("[\\\\/:*?\"<>|\\x00-\\x1F]"), "_").trim()
        return if (cleaned.isBlank()) "media_${System.currentTimeMillis()}.jpg" else cleaned.takeLast(180)
    }
}
