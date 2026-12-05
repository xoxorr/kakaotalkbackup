package com.kakaomediabackup

import com.kakaomediabackup.network.GooglePhotosApiClient
import com.kakaomediabackup.network.GooglePhotosApiClient.PhotosApiOutcome
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 네트워크 및 Google Photos API 예외 복원력 통합 테스트:
 * - Resumable Upload 분할 전송 및 중단 후 오프셋 재개(query -> resume)
 * - HTTP 429 (Retry-After) 및 HTTP 5xx 지수 백오프 재시도
 * - HTTP 401 인증 만료 감지
 * - Google 저장 용량 부족 (HTTP 507 및 batchCreate gRPC code=8 RESOURCE_EXHAUSTED)
 * - 네트워크 연결 끊김(DISCONNECT_AT_START) 대응
 * - API 응답 성공(HTTP 200)과 실제 미디어 생성 실패(code != 0)의 엄격한 구분 검증
 */
class GooglePhotosApiResilienceTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var server: MockWebServer
    private lateinit var apiClient: GooglePhotosApiClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        apiClient = GooglePhotosApiClient(
            baseUrlString = server.url("/v1/").toString(),
            retryConfig = GooglePhotosApiClient.RetryConfig(
                maxAttempts = 3,
                initialBackoffMs = 10L,
                maxBackoffMs = 50L,
                preferredChunkMultiplier = 1 // 256KB 단위로 분할 검증
            )
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `resumable upload handles HTTP 429 and 503 with backoff and creates media item`() = runBlocking {
        // 1) 앨범 생성: 첫 요청 429 -> 두 번째 200 성공
        server.enqueue(MockResponse().setResponseCode(429).addHeader("Retry-After", "0"))
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"id":"album_999","title":"카카오톡 백업_2026-12-05_10-30-00"}""")
        )

        val albumRes = apiClient.createAlbum("token_ok", "카카오톡 백업_2026-12-05_10-30-00")
        assertTrue(albumRes is PhotosApiOutcome.Success)
        assertEquals("album_999", (albumRes as PhotosApiOutcome.Success).data.albumId)

        // 2) 대용량 파일(600KB -> 256KB * 2 + 88KB 총 3청크) Resumable Upload
        val videoFile = tempFolder.newFile("family_video.mp4")
        videoFile.writeBytes(ByteArray(600 * 1024) { (it % 251).toByte() })

        val sessionUrl = server.url("/upload_session/abc").toString()
        // start 세션 응답
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("X-Goog-Upload-URL", sessionUrl)
                .addHeader("X-Goog-Upload-Chunk-Granularity", "262144")
        )
        // 청크 1 (0..262144)
        server.enqueue(MockResponse().setResponseCode(200))
        // 청크 2: 일시적 503 오류 후 재시도 성공
        server.enqueue(MockResponse().setResponseCode(503))
        server.enqueue(MockResponse().setResponseCode(200))
        // 청크 3 (finalize -> uploadToken 반환)
        server.enqueue(MockResponse().setResponseCode(200).setBody("UPLOAD_TOKEN_XYZ"))

        var recordedSessionUrl: String? = null
        val offsets = mutableListOf<Long>()

        val uploadRes = apiClient.uploadFileResumable(
            accessToken = "token_ok",
            file = videoFile,
            displayFileName = "가족모임_영상.mp4",
            mimeType = "video/mp4",
            onSessionReady = { url, _ -> recordedSessionUrl = url },
            onProgressOffset = { offset -> offsets.add(offset) }
        )

        assertTrue(uploadRes is PhotosApiOutcome.Success)
        assertEquals("UPLOAD_TOKEN_XYZ", (uploadRes as PhotosApiOutcome.Success).data.uploadToken)
        assertEquals(sessionUrl, recordedSessionUrl)
        assertEquals(listOf(262_144L, 524_288L, 614_400L), offsets)

        // 3) mediaItems:batchCreate 등록 검증
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "newMediaItemResults": [
                        {
                          "uploadToken": "UPLOAD_TOKEN_XYZ",
                          "status": { "code": 0, "message": "Success" },
                          "mediaItem": { "id": "media_item_777", "productUrl": "https://photos.google.com/lr/photo/777" }
                        }
                      ]
                    }
                    """.trimIndent()
                )
        )

        val createRes = apiClient.createMediaItem(
            accessToken = "token_ok",
            uploadToken = "UPLOAD_TOKEN_XYZ",
            fileName = "가족모임_영상.mp4",
            albumId = "album_999"
        )
        assertTrue(createRes is PhotosApiOutcome.Success)
        assertEquals("media_item_777", (createRes as PhotosApiOutcome.Success).data.mediaItemId)
    }

    @Test
    fun `resumable upload resumes from server offset after interruption`() = runBlocking {
        val file = tempFolder.newFile("resume_video.mp4")
        file.writeBytes(ByteArray(400 * 1024) { 0x42 })
        val existingUrl = server.url("/upload_session/resumable_1").toString()

        // 1) query 요청에 대해 서버가 이미 262,144 바이트를 수신했다고 응답
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("X-Goog-Upload-Status", "active")
                .addHeader("X-Goog-Upload-Size-Received", "262144")
        )
        // 2) 나머지 147,456 바이트만 전송하고 finalize 완료
        server.enqueue(MockResponse().setResponseCode(200).setBody("RESUMED_TOKEN_OK"))

        val res = apiClient.uploadFileResumable(
            accessToken = "token_ok",
            file = file,
            displayFileName = "resume_video.mp4",
            mimeType = "video/mp4",
            existingSessionUrl = existingUrl,
            existingChunkGranularity = 262_144
        )

        assertTrue(res is PhotosApiOutcome.Success)
        assertEquals("RESUMED_TOKEN_OK", (res as PhotosApiOutcome.Success).data.uploadToken)

        val queryReq = server.takeRequest()
        assertEquals("query", queryReq.getHeader("X-Goog-Upload-Command"))
        val finalChunkReq = server.takeRequest()
        assertEquals("262144", finalChunkReq.getHeader("X-Goog-Upload-Offset"))
        assertEquals("upload, finalize", finalChunkReq.getHeader("X-Goog-Upload-Command"))
        assertEquals(400 * 1024L - 262_144L, finalChunkReq.bodySize)
    }

    @Test
    fun `distinguishes HTTP 200 batchCreate transport from quota exhausted and expired token`() = runBlocking {
        // 1) HTTP 200이지만 내부 gRPC code = 8 (Google 계정 저장 용량 초과) -> 절대 성공으로 집계하면 안 됨!
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "newMediaItemResults": [
                        {
                          "uploadToken": "TOK_1",
                          "status": { "code": 8, "message": "The remaining storage in the user's account is not enough" }
                        }
                      ]
                    }
                    """.trimIndent()
                )
        )
        val quotaRes = apiClient.createMediaItem("token_ok", "TOK_1", "a.jpg", "album_1")
        assertTrue(quotaRes is PhotosApiOutcome.StorageQuotaExceeded)

        // 2) HTTP 401 토큰 만료
        server.enqueue(MockResponse().setResponseCode(401))
        val authRes = apiClient.createAlbum("expired_token", "앨범")
        assertTrue(authRes is PhotosApiOutcome.Unauthorized)

        // 3) 네트워크 소켓 단절(요청 직후 연결 끊김) 시 재시도 소진 후 NetworkOrServerFailure 반환
        repeat(10) {
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        }
        val netRes = apiClient.createAlbum("token_ok", "앨범")
        assertTrue("Expected NetworkOrServerFailure but got $netRes", netRes is PhotosApiOutcome.NetworkOrServerFailure)
    }
}
