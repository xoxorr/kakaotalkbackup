package com.kakaomediabackup.integrity

import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.os.StatFs
import androidx.exifinterface.media.ExifInterface
import com.kakaomediabackup.data.MediaMetadataInfo
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import kotlin.math.max

/**
 * 수신된 미디어 파일의 무결성, EXIF/동영상 메타데이터, 썸네일 여부, 만료/손상 여부를 판별한다.
 * 주의: 읽기 전용으로만 검사하며 이미지 재인코딩·리사이징·EXIF 수정을 절대 수행하지 않는다.
 */
object MediaIntegrityInspector {

    private const val THUMBNAIL_SUSPECT_MAX_BYTES = 12 * 1024L // 12KB 미만 저해상도 캐시 썸네일 의심 기준
    private const val THUMBNAIL_SUSPECT_MAX_DIMENSION = 360
    private const val MIN_REQUIRED_FREE_STORAGE_BYTES = 50L * 1024L * 1024L // 최소 여유 공간 50MB

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

    enum class VerificationVerdict {
        VALID_ORIGINAL_OR_SHARED, // 정상 백업 가능 파일
        THUMBNAIL_ONLY,           // 썸네일만 확보됨 (정상 원본 백업 집계 제외)
        EXPIRED_OR_EMPTY,         // 빈 파일 또는 만료된 미디어
        CORRUPTED_UNSUPPORTED     // 손상되었거나 지원되지 않는 비미디어 데이터
    }

    data class InspectionResult(
        val verdict: VerificationVerdict,
        val detectedMimeType: String,
        val isVideo: Boolean,
        val metadata: MediaMetadataInfo,
        val metadataJson: String,
        val isThumbnailSuspected: Boolean,
        val originalityNote: String,
        val failureExplanation: String? = null
    )

    /**
     * 임시 저장소에 확보된 파일을 검사하여 정상 미디어인지, 썸네일/만료 파일인지 판정한다.
     */
    fun inspectStagedFile(
        file: File,
        originalFileName: String,
        reportedMimeType: String?
    ): InspectionResult {
        if (!file.exists() || file.length() <= 0L) {
            return InspectionResult(
                verdict = VerificationVerdict.EXPIRED_OR_EMPTY,
                detectedMimeType = reportedMimeType ?: "application/octet-stream",
                isVideo = reportedMimeType?.startsWith("video/") == true,
                metadata = MediaMetadataInfo(),
                metadataJson = "{}",
                isThumbnailSuspected = false,
                originalityNote = "원본 파일을 읽을 수 없습니다(만료되었거나 비어 있음).",
                failureExplanation = "카카오톡 보관 기간이 만료되었거나 파일 크기가 0바이트입니다."
            )
        }

        val headerMime = sniffMimeTypeFromHeader(file)
        val effectiveMime = when {
            headerMime != null -> headerMime
            !reportedMimeType.isNullOrBlank() && reportedMimeType != "*/*" -> reportedMimeType
            else -> guessMimeFromExtension(originalFileName)
        }

        val isImage = effectiveMime.startsWith("image/")
        val isVideo = effectiveMime.startsWith("video/")

        if (!isImage && !isVideo) {
            return InspectionResult(
                verdict = VerificationVerdict.CORRUPTED_UNSUPPORTED,
                detectedMimeType = effectiveMime,
                isVideo = false,
                metadata = MediaMetadataInfo(),
                metadataJson = "{}",
                isThumbnailSuspected = false,
                originalityNote = "사진·동영상 형식이 아닙니다.",
                failureExplanation = "지원하지 않거나 손상된 파일 형식입니다 ($effectiveMime)."
            )
        }

        val lowerName = originalFileName.lowercase()
        val hasExplicitThumbnailName = lowerName.contains("thumbnail") ||
            lowerName.startsWith("thumb_") ||
            lowerName.contains(".thumb") ||
            lowerName.contains("kakaotalk_thumb")

        val metadata = if (isVideo) {
            extractVideoMetadata(file)
        } else {
            extractImageMetadata(file)
        }
        val metadataJson = runCatching { json.encodeToString(metadata) }.getOrDefault("{}")

        // 썸네일 판정:
        // 1) 파일명에 명시적 썸네일 표기가 있거나
        // 2) 이미지 용량이 12KB 미만이면서 해상도가 360px 이하이고 촬영 EXIF가 전혀 없는 경우
        val maxDim = max(metadata.width ?: 0, metadata.height ?: 0)
        val hasCameraExif = !metadata.dateTimeOriginal.isNullOrBlank() || !metadata.cameraMake.isNullOrBlank()
        val isTinyLowResImage = isImage &&
            file.length() < THUMBNAIL_SUSPECT_MAX_BYTES &&
            maxDim in 1..THUMBNAIL_SUSPECT_MAX_DIMENSION &&
            !hasCameraExif

        if (hasExplicitThumbnailName || isTinyLowResImage) {
            return InspectionResult(
                verdict = VerificationVerdict.THUMBNAIL_ONLY,
                detectedMimeType = effectiveMime,
                isVideo = isVideo,
                metadata = metadata,
                metadataJson = metadataJson,
                isThumbnailSuspected = true,
                originalityNote = "미리보기(썸네일) 파일로 확인되어 정상 원본 백업 집계에서 제외했습니다.",
                failureExplanation = "원본 대신 작은 미리보기(썸네일)만 전달되어 확인이 필요합니다."
            )
        }

        val originalityNote = when {
            hasCameraExif -> "원본 촬영 정보(EXIF) 확인됨 · 재압축 없이 그대로 보관"
            isVideo -> "동영상 파일 바이트 무변환 보존 (카카오톡 전송 화질 설정 기준)"
            else -> "전달된 파일 바이트 그대로 보존 (카카오톡 전송 시 압축되었을 수 있음)"
        }

        return InspectionResult(
            verdict = VerificationVerdict.VALID_ORIGINAL_OR_SHARED,
            detectedMimeType = effectiveMime,
            isVideo = isVideo,
            metadata = metadata,
            metadataJson = metadataJson,
            isThumbnailSuspected = false,
            originalityNote = originalityNote
        )
    }

    /**
     * 기기 내부 저장소에 백업 처리에 필요한 여유 공간이 충분한지 확인한다.
     */
    fun hasEnoughDeviceStorage(directory: File, requiredBytes: Long): Boolean {
        return runCatching {
            val target = if (directory.exists()) directory else directory.parentFile ?: directory
            val statFs = StatFs(target.absolutePath)
            if (statFs.totalBytes <= 0L) {
                true
            } else {
                statFs.availableBytes >= (requiredBytes + MIN_REQUIRED_FREE_STORAGE_BYTES)
            }
        }.getOrDefault(true)
    }

    /**
     * 파일 선두 매직 바이트(Magic Header)를 읽어 실제 미디어 MIME 타입을 판별한다.
     */
    fun sniffMimeTypeFromHeader(file: File): String? {
        val header = ByteArray(16)
        val read = runCatching {
            file.inputStream().use { it.read(header) }
        }.getOrDefault(-1)
        if (read < 4) return null

        val b0 = header[0].toInt() and 0xFF
        val b1 = header[1].toInt() and 0xFF
        val b2 = header[2].toInt() and 0xFF
        val b3 = header[3].toInt() and 0xFF

        // JPEG: FF D8 FF
        if (b0 == 0xFF && b1 == 0xD8 && b2 == 0xFF) return "image/jpeg"
        // PNG: 89 50 4E 47
        if (b0 == 0x89 && b1 == 0x50 && b2 == 0x4E && b3 == 0x47) return "image/png"
        // GIF: 47 49 46 38
        if (b0 == 0x47 && b1 == 0x49 && b2 == 0x46 && b3 == 0x38) return "image/gif"
        // WEBP: RIFF....WEBP
        if (read >= 12 &&
            b0 == 0x52 && b1 == 0x49 && b2 == 0x46 && b3 == 0x46 &&
            (header[8].toInt() and 0xFF) == 0x57 &&
            (header[9].toInt() and 0xFF) == 0x45 &&
            (header[10].toInt() and 0xFF) == 0x42 &&
            (header[11].toInt() and 0xFF) == 0x50
        ) {
            return "image/webp"
        }
        // ISO BMFF (MP4 / MOV / HEIC / HEIF): ....ftyp
        if (read >= 12 &&
            (header[4].toInt() and 0xFF) == 0x66 &&
            (header[5].toInt() and 0xFF) == 0x74 &&
            (header[6].toInt() and 0xFF) == 0x79 &&
            (header[7].toInt() and 0xFF) == 0x70
        ) {
            val brand = String(header, 8, 4, Charsets.US_ASCII).lowercase()
            return when {
                brand.startsWith("hei") || brand.startsWith("mif1") || brand.startsWith("msf1") -> "image/heic"
                brand.startsWith("qt") -> "video/quicktime"
                else -> "video/mp4"
            }
        }
        // Matroska / WebM: 1A 45 DF A3
        if (b0 == 0x1A && b1 == 0x45 && b2 == 0xDF && b3 == 0xA3) {
            return "video/webm"
        }
        return null
    }

    private fun guessMimeFromExtension(fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        return when (ext) {
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            "heic", "heif" -> "image/heic"
            "mp4", "m4v" -> "video/mp4"
            "mov" -> "video/quicktime"
            "3gp" -> "video/3gpp"
            "mkv" -> "video/x-matroska"
            "webm" -> "video/webm"
            else -> "application/octet-stream"
        }
    }

    private fun extractImageMetadata(file: File): MediaMetadataInfo {
        return runCatching {
            val exif = ExifInterface(file.absolutePath)
            var width = exif.getAttributeInt(ExifInterface.TAG_IMAGE_WIDTH, 0).takeIf { it > 0 }
            var height = exif.getAttributeInt(ExifInterface.TAG_IMAGE_LENGTH, 0).takeIf { it > 0 }

            if (width == null || height == null) {
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.absolutePath, opts)
                if (opts.outWidth > 0) width = opts.outWidth
                if (opts.outHeight > 0) height = opts.outHeight
            }

            MediaMetadataInfo(
                width = width,
                height = height,
                dateTimeOriginal = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
                    ?: exif.getAttribute(ExifInterface.TAG_DATETIME),
                cameraMake = exif.getAttribute(ExifInterface.TAG_MAKE),
                cameraModel = exif.getAttribute(ExifInterface.TAG_MODEL),
                orientation = exif.getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_UNDEFINED
                ).takeIf { it != ExifInterface.ORIENTATION_UNDEFINED }
            )
        }.getOrDefault(MediaMetadataInfo())
    }

    private fun extractVideoMetadata(file: File): MediaMetadataInfo {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()
            val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()
            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
            val date = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE)
            MediaMetadataInfo(
                width = width,
                height = height,
                dateTimeOriginal = date,
                durationMs = duration
            )
        } catch (_: Throwable) {
            MediaMetadataInfo()
        } finally {
            runCatching { retriever.release() }
        }
    }
}
