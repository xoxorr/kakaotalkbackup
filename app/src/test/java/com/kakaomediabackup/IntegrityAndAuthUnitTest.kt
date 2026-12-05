package com.kakaomediabackup

import com.kakaomediabackup.auth.SecureTokenStore
import com.kakaomediabackup.integrity.MediaIntegrityInspector
import com.kakaomediabackup.integrity.Sha256Hasher
import com.kakaomediabackup.util.FormatUtils
import com.kakaomediabackup.util.SafeLog
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.util.Base64

/**
 * 단위 테스트:
 * - SHA-256 무결성 및 무변환 스트리밍 복사 검증
 * - 날짜별 Google 포토 앨범명 / 로컬 폴더명 포맷 검증
 * - 만료된 미디어 및 썸네일 전용 파일 제외 판별 검증
 * - 인증 토큰 암호화 저장소 및 민감 로그 마스킹 검증
 */
@RunWith(RobolectricTestRunner::class)
class IntegrityAndAuthUnitTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `sha256 copyAndHash preserves exact bytes without modification`() {
        // 실제 JPEG 헤더(FF D8 FF E1) + 임의 촬영 바이트 구성
        val originalBytes = ByteArray(150_000) { idx ->
            when (idx) {
                0 -> 0xFF.toByte()
                1 -> 0xD8.toByte()
                2 -> 0xFF.toByte()
                3 -> 0xE1.toByte()
                else -> ((idx * 31 + 7) and 0xFF).toByte()
            }
        }

        val out = ByteArrayOutputStream()
        val copyResult = Sha256Hasher.copyAndHash(ByteArrayInputStream(originalBytes), out)
        val copiedBytes = out.toByteArray()

        assertEquals(originalBytes.size.toLong(), copyResult.bytesCopied)
        assertArrayEquals(originalBytes, copiedBytes)
        assertEquals(Sha256Hasher.hashBytes(originalBytes), copyResult.sha256Hex)
        assertEquals(64, copyResult.sha256Hex.length)
    }

    @Test
    fun `album and local folder names match specification in KST timezone`() {
        // 2026-12-05 10:30:00 KST (UTC+9 -> 2026-12-05T01:30:00Z)
        val instant = Instant.parse("2026-12-05T01:30:00Z")
        val seoulZone = ZoneId.of("Asia/Seoul")

        val ts = FormatUtils.formatBackupTimestamp(instant, seoulZone)
        val albumTitle = FormatUtils.buildGooglePhotosAlbumTitle(instant, seoulZone)
        val localPath = FormatUtils.buildLocalBackupRelativePath(ts)

        assertEquals("2026-12-05_10-30-00", ts)
        assertEquals("카카오톡 백업_2026-12-05_10-30-00", albumTitle)
        assertEquals("Pictures/KakaoMediaBackup/2026-12-05_10-30-00/", localPath)
    }

    @Test
    fun `expired empty file and thumbnail-only file are never counted as valid original`() {
        // 1) 0바이트 만료 파일
        val emptyFile = tempFolder.newFile("expired_photo.jpg")
        val emptyRes = MediaIntegrityInspector.inspectStagedFile(
            file = emptyFile,
            originalFileName = "expired_photo.jpg",
            reportedMimeType = "image/jpeg"
        )
        assertEquals(MediaIntegrityInspector.VerificationVerdict.EXPIRED_OR_EMPTY, emptyRes.verdict)

        // 2) 파일명이 썸네일 캐시임을 나타내는 경우
        val thumbFile = tempFolder.newFile("kakaotalk_thumb_01.jpg")
        val minimalJpeg = byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(),
            0x00, 0x10, 0x4A, 0x46, 0x49, 0x46, 0x00, 0x01, 0xFF.toByte(), 0xD9.toByte()
        )
        thumbFile.writeBytes(minimalJpeg + ByteArray(2048) { 0x11 })

        val thumbRes = MediaIntegrityInspector.inspectStagedFile(
            file = thumbFile,
            originalFileName = "kakaotalk_thumb_01.jpg",
            reportedMimeType = "image/jpeg"
        )
        assertEquals(MediaIntegrityInspector.VerificationVerdict.THUMBNAIL_ONLY, thumbRes.verdict)
        assertTrue(thumbRes.isThumbnailSuspected)

        // 3) 정상 크기의 일반 JPEG 사진은 정상 백업 가능으로 판별
        val validPhoto = File(tempFolder.root, "IMG_20261205.jpg")
        validPhoto.writeBytes(minimalJpeg + ByteArray(48_000) { 0x22 })
        val validRes = MediaIntegrityInspector.inspectStagedFile(
            file = validPhoto,
            originalFileName = "IMG_20261205.jpg",
            reportedMimeType = "image/jpeg"
        )
        assertEquals(MediaIntegrityInspector.VerificationVerdict.VALID_ORIGINAL_OR_SHARED, validRes.verdict)
        assertFalse(validRes.isThumbnailSuspected)
        assertEquals("image/jpeg", validRes.detectedMimeType)
    }

    @Test
    fun `secureTokenStore encrypts session and handles token expiration`() {
        val context = RuntimeEnvironment.getApplication()
        val fakeCipher = object : SecureTokenStore.TokenCipherEngine {
            override fun encrypt(plainText: String): String =
                "ENC:" + Base64.getEncoder().encodeToString(plainText.reversed().toByteArray())

            override fun decrypt(cipherPayload: String): String? {
                if (!cipherPayload.startsWith("ENC:")) return null
                val raw = Base64.getDecoder().decode(cipherPayload.removePrefix("ENC:"))
                return String(raw).reversed()
            }
        }

        val store = SecureTokenStore(context, fakeCipher)
        val futureExpiry = System.currentTimeMillis() + 3_600_000L
        store.saveSession(
            accessToken = "ya29.secret_token_value",
            email = "parent@example.com",
            expiresAtEpochMs = futureExpiry,
            grantedAppendScope = true
        )

        val loaded = store.loadSession()
        assertNotNull(loaded)
        assertEquals("ya29.secret_token_value", loaded!!.accessToken)
        assertEquals("parent@example.com", loaded.email)
        assertFalse(loaded.isExpired())

        // 만료된 시간 검증
        assertTrue(loaded.isExpired(nowEpochMs = futureExpiry + 1_000L))

        // 토큰 무효화 시 계정은 유지되고 액세스 토큰만 제거됨
        store.invalidateAccessTokenKeepAccount()
        assertNull(store.loadSession())
        assertEquals("parent@example.com", store.loadConnectedEmailOnly())

        store.clearSession()
        assertNull(store.loadConnectedEmailOnly())
    }

    @Test
    fun `safeLog redacts bearer tokens emails and upload session ids`() {
        val raw = "Auth header Bearer ya29.A0ARrdaM_secret123 for mother.kim@gmail.com at https://photoslibrary.googleapis.com/v1/uploads?upload_id=AEnB2UqXYZ987"
        val sanitized = SafeLog.sanitize(raw)

        assertFalse(sanitized.contains("ya29.A0ARrdaM_secret123"))
        assertFalse(sanitized.contains("mother.kim@gmail.com"))
        assertFalse(sanitized.contains("AEnB2UqXYZ987"))
        assertTrue(sanitized.contains("[REDACTED]"))
        assertTrue(sanitized.contains("[REDACTED_EMAIL]"))
    }
}
