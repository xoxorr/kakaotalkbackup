package com.kakaomediabackup.media

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import com.kakaomediabackup.integrity.Sha256Hasher
import com.kakaomediabackup.util.FormatUtils
import java.io.File

/**
 * 무료 대체 백업 모드(V1):
 * Google Photos API 인증 없이도 즉시 사용할 수 있도록 Android 11+ Scoped Storage(MediaStore)를 사용해
 * 'Pictures/KakaoMediaBackup/yyyy-MM-dd_HH-mm-ss/' 경로에 원본 바이트 그대로 저장하고 무결성을 검증한다.
 */
class LocalMediaStoreSaver(private val context: Context) {

    sealed class LocalSaveResult {
        data class Success(
            val savedUri: Uri,
            val savedRelativePath: String,
            val verifiedBytes: Long
        ) : LocalSaveResult()

        data class Failure(
            val reason: String,
            val isStorageFull: Boolean = false
        ) : LocalSaveResult()
    }

    /**
     * 임시 파일을 MediaStore 지정 백업 폴더로 무손실 저장하고 SHA-256 해시가 원본과 100% 일치하는지 검증한다.
     */
    fun saveToLocalBackupFolder(
        stagedFile: File,
        displayFileName: String,
        mimeType: String,
        isVideo: Boolean,
        expectedSha256: String,
        timestampKey: String
    ): LocalSaveResult {
        if (!stagedFile.exists() || stagedFile.length() <= 0L) {
            return LocalSaveResult.Failure("임시 보관 파일을 찾을 수 없습니다.")
        }

        val primaryRelativePath = FormatUtils.buildLocalBackupRelativePath(timestampKey)
        // Android 11+에서 사진·동영상 모두 Pictures/ 하위 저장을 우선 시도하되,
        // 일부 제조사 ROM에서 동영상의 Pictures/ 배치를 거부하는 경우 Movies/KakaoMediaBackup/으로 안전 대체한다.
        val firstAttempt = writeAndVerifyMediaStore(
            stagedFile = stagedFile,
            displayFileName = displayFileName,
            mimeType = mimeType,
            isVideo = isVideo,
            expectedSha256 = expectedSha256,
            relativePath = primaryRelativePath
        )

        if (firstAttempt is LocalSaveResult.Success || !isVideo) {
            return firstAttempt
        }

        val fallbackVideoRelativePath = "Movies/KakaoMediaBackup/${timestampKey.trim('/')}/"
        return writeAndVerifyMediaStore(
            stagedFile = stagedFile,
            displayFileName = displayFileName,
            mimeType = mimeType,
            isVideo = true,
            expectedSha256 = expectedSha256,
            relativePath = fallbackVideoRelativePath
        )
    }

    private fun writeAndVerifyMediaStore(
        stagedFile: File,
        displayFileName: String,
        mimeType: String,
        isVideo: Boolean,
        expectedSha256: String,
        relativePath: String
    ): LocalSaveResult {
        val resolver = context.contentResolver
        val collectionUri: Uri = if (isVideo) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            } else {
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            }
        } else {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            } else {
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            }
        }

        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayFileName)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }

        var insertedUri: Uri? = null
        return try {
            insertedUri = resolver.insert(collectionUri, values)
                ?: return LocalSaveResult.Failure("갤러리 폴더에 새 항목을 만들 수 없습니다.")

            val copyResult = stagedFile.inputStream().buffered().use { input ->
                val outStream = resolver.openOutputStream(insertedUri)
                    ?: return LocalSaveResult.Failure("갤러리 저장 스트림을 열 수 없습니다.")
                outStream.buffered().use { output ->
                    Sha256Hasher.copyAndHash(input, output)
                }
            }

            if (copyResult.bytesCopied != stagedFile.length() ||
                (expectedSha256.isNotBlank() && !copyResult.sha256Hex.equals(expectedSha256, ignoreCase = true))
            ) {
                runCatching { resolver.delete(insertedUri, null, null) }
                return LocalSaveResult.Failure("저장 후 무결성(SHA-256) 검증이 일치하지 않아 다시 시도가 필요합니다.")
            }

            val publishValues = ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }
            resolver.update(insertedUri, publishValues, null, null)

            LocalSaveResult.Success(
                savedUri = insertedUri,
                savedRelativePath = relativePath,
                verifiedBytes = copyResult.bytesCopied
            )
        } catch (e: Exception) {
            insertedUri?.let { uri -> runCatching { resolver.delete(uri, null, null) } }
            val msg = e.message.orEmpty()
            val isNoSpace = msg.contains("ENOSPC", ignoreCase = true) ||
                msg.contains("space", ignoreCase = true)
            LocalSaveResult.Failure(
                reason = if (isNoSpace) {
                    "휴대폰 저장 공간이 부족합니다. 여유 공간을 확보한 뒤 다시 시도해 주세요."
                } else {
                    "휴대폰 폴더 저장 중 오류가 발생했습니다 (${e.javaClass.simpleName})."
                },
                isStorageFull = isNoSpace
            )
        }
    }
}
