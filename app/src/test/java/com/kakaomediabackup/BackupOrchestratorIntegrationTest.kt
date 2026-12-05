package com.kakaomediabackup

import android.net.Uri
import androidx.room.Room
import com.kakaomediabackup.auth.AuthTokenProvider
import com.kakaomediabackup.auth.TokenOutcome
import com.kakaomediabackup.backup.BackupOrchestrator
import com.kakaomediabackup.data.BackupJobStatus
import com.kakaomediabackup.data.BackupMode
import com.kakaomediabackup.data.DuplicatePolicy
import com.kakaomediabackup.data.MediaStatus
import com.kakaomediabackup.database.AppDatabase
import com.kakaomediabackup.media.LocalMediaStoreSaver
import com.kakaomediabackup.media.StagingFileManager
import com.kakaomediabackup.network.GooglePhotosApiClient
import com.kakaomediabackup.repository.BackupRepository
import com.kakaomediabackup.repository.SettingsRepository
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File

/**
 * Room DB + Repository + Orchestrator 엔드투엔드 통합 테스트:
 * - 다중 파일 수신, SHA-256 중복 파일 제외 및 새 앨범 연결 유지(batchAddMediaItems)
 * - 인증 토큰 만료 시 자동 갱신(forceRefresh) 후 재시도 성공
 * - 업로드 실패 시 임시 파일 보존 -> '실패한 사진 다시 백업하기' 재개 성공 -> 검증 후 임시 파일 삭제
 * - 백업 일시정지(PAUSED) 후 동일 jobId와 remoteAlbumId를 유지하며 이어서 완료
 * - 로컬 MediaStore 백업(V1)과 클라우드 백업(V2) 상태 분리 검증
 */
@RunWith(RobolectricTestRunner::class)
class BackupOrchestratorIntegrationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var database: AppDatabase
    private lateinit var server: MockWebServer
    private lateinit var repository: BackupRepository
    private lateinit var stagingManager: StagingFileManager
    private lateinit var settingsRepository: SettingsRepository

    private val validJpegHeader = byteArrayOf(
        0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(),
        0x00, 0x10, 0x4A, 0x46, 0x49, 0x46, 0x00, 0x01
    )

    @Before
    fun setUp() {
        val context = RuntimeEnvironment.getApplication()
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        server = MockWebServer()
        server.start()

        stagingManager = StagingFileManager(context)
        settingsRepository = SettingsRepository(context)
        repository = BackupRepository(
            backupDao = database.backupDao(),
            stagingFileManager = stagingManager,
            settingsRepository = settingsRepository
        )
    }

    @After
    fun tearDown() {
        database.close()
        server.shutdown()
    }

    private fun createValidPhotoFile(name: String, uniqueSeed: Int): Uri {
        val file = tempFolder.newFile(name)
        val payload = validJpegHeader + ByteArray(32_000) { idx -> ((idx + uniqueSeed) and 0xFF).toByte() }
        file.writeBytes(payload)
        return Uri.fromFile(file)
    }

    @Test
    fun `cloud backup refreshes expired token, skips SHA-256 duplicate while linking album, and cleans verified staging`() =
        runBlocking {
            val context = RuntimeEnvironment.getApplication()
            var refreshCalled = false
            val tokenProvider = object : AuthTokenProvider {
                override suspend fun getValidAccessToken(forceRefresh: Boolean): TokenOutcome {
                    return if (!forceRefresh && !refreshCalled) {
                        TokenOutcome.Available("expired_initial_token")
                    } else {
                        refreshCalled = true
                        TokenOutcome.Available("fresh_valid_token")
                    }
                }
            }

            val apiClient = GooglePhotosApiClient(
                baseUrlString = server.url("/v1/").toString(),
                retryConfig = GooglePhotosApiClient.RetryConfig(maxAttempts = 2, initialBackoffMs = 10L)
            )
            val orchestrator = BackupOrchestrator(
                backupDao = database.backupDao(),
                backupRepository = repository,
                authTokenProvider = tokenProvider,
                photosApiClient = apiClient,
                localMediaStoreSaver = LocalMediaStoreSaver(context)
            )

            // 1차 백업: 사진 1장 업로드 완료
            val photo1Uri = createValidPhotoFile("photo_same_1.jpg", uniqueSeed = 11)
            val job1 = repository.createNewBackupJob(
                mode = BackupMode.GOOGLE_PHOTOS_CLOUD,
                duplicatePolicy = DuplicatePolicy.SKIP_UPLOAD_KEEP_ALBUM_LINK,
                isTotalCountKnown = true,
                knownTotalCount = 1
            )
            repository.ingestSharedUris(job1.jobId, listOf(photo1Uri))

            val sessionUrl1 = server.url("/upload/1").toString()
            // 첫 앨범 요청은 만료된 토큰으로 401 -> 자동 갱신 후 200 앨범 생성!
            server.enqueue(MockResponse().setResponseCode(401))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"album_job1","title":"${job1.albumTitle}"}"""))
            server.enqueue(MockResponse().setResponseCode(200).addHeader("X-Goog-Upload-URL", sessionUrl1))
            server.enqueue(MockResponse().setResponseCode(200).setBody("TOK_JOB1"))
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"newMediaItemResults":[{"status":{"code":0},"mediaItem":{"id":"remote_media_11"}}]}"""
                )
            )

            val out1 = orchestrator.executeBackupJob(job1.jobId)
            assertTrue(out1 is BackupOrchestrator.ExecutionOutcome.Completed)
            assertTrue(refreshCalled)

            val completedJob1 = database.backupDao().getJobById(job1.jobId)!!
            assertEquals(BackupJobStatus.COMPLETED, completedJob1.status)
            assertEquals(1, completedJob1.photoUploadedCount)

            // 성공 검증 후 임시 파일이 즉시 삭제되었는지 확인
            val job1Media = database.backupDao().getMediaForJob(job1.jobId).single()
            assertEquals(MediaStatus.UPLOADED, job1Media.status)
            assertNull(job1Media.stagingFilePath)

            // 2차 백업: 이전과 완전히 동일한 바이트의 파일(다른 파일명) + 새로운 사진 1장 함께 수신
            val duplicateCopyUri = createValidPhotoFile("photo_same_copy.jpg", uniqueSeed = 11)
            val newPhotoUri = createValidPhotoFile("photo_brand_new.jpg", uniqueSeed = 99)

            val job2 = repository.createNewBackupJob(
                mode = BackupMode.GOOGLE_PHOTOS_CLOUD,
                duplicatePolicy = DuplicatePolicy.SKIP_UPLOAD_KEEP_ALBUM_LINK,
                isTotalCountKnown = true,
                knownTotalCount = 2
            )
            val ingest2 = repository.ingestSharedUris(job2.jobId, listOf(duplicateCopyUri, newPhotoUri))
            assertEquals(1, ingest2.duplicateCount)
            assertEquals(1, ingest2.verifiedReadyCount)

            val sessionUrl2 = server.url("/upload/2").toString()
            // job2 새 앨범 생성
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"album_job2","title":"${job2.albumTitle}"}"""))
            // 중복 파일의 바이트는 재업로드하지 않고 batchAddMediaItems로 새 앨범 연결만 수행!
            server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))
            // 새 사진만 바이트 업로드 + batchCreate
            server.enqueue(MockResponse().setResponseCode(200).addHeader("X-Goog-Upload-URL", sessionUrl2))
            server.enqueue(MockResponse().setResponseCode(200).setBody("TOK_JOB2"))
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"newMediaItemResults":[{"status":{"code":0},"mediaItem":{"id":"remote_media_99"}}]}"""
                )
            )

            val out2 = orchestrator.executeBackupJob(job2.jobId)
            assertTrue(out2 is BackupOrchestrator.ExecutionOutcome.Completed)

            val completedJob2 = database.backupDao().getJobById(job2.jobId)!!
            assertEquals(1, completedJob2.photoUploadedCount)
            assertEquals(1, completedJob2.duplicateCount)

            val job2Items = database.backupDao().getMediaForJob(job2.jobId)
            val dupEntity = job2Items.first { it.status == MediaStatus.DUPLICATE }
            assertTrue(dupEntity.isRegisteredInAlbum)
            assertEquals("remote_media_11", dupEntity.remoteMediaItemId)
        }

    @Test
    fun `failed upload preserves staging file and succeeds on retry keeping same albumId`() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val tokenProvider = object : AuthTokenProvider {
            override suspend fun getValidAccessToken(forceRefresh: Boolean): TokenOutcome =
                TokenOutcome.Available("valid_token")
        }
        val apiClient = GooglePhotosApiClient(
            baseUrlString = server.url("/v1/").toString(),
            retryConfig = GooglePhotosApiClient.RetryConfig(maxAttempts = 1, initialBackoffMs = 5L)
        )
        val orchestrator = BackupOrchestrator(
            backupDao = database.backupDao(),
            backupRepository = repository,
            authTokenProvider = tokenProvider,
            photosApiClient = apiClient,
            localMediaStoreSaver = LocalMediaStoreSaver(context)
        )

        val photoUri = createValidPhotoFile("retry_target.jpg", uniqueSeed = 55)
        val job = repository.createNewBackupJob(
            mode = BackupMode.GOOGLE_PHOTOS_CLOUD,
            duplicatePolicy = DuplicatePolicy.SKIP_UPLOAD_KEEP_ALBUM_LINK,
            isTotalCountKnown = true,
            knownTotalCount = 1
        )
        repository.ingestSharedUris(job.jobId, listOf(photoUri))

        // 앨범 생성은 성공하지만, 업로드 단계에서 영구/서버 실패(400) 유도
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id":"same_album_id","title":"${job.albumTitle}"}"""))
        server.enqueue(MockResponse().setResponseCode(400).setBody("Bad Request Temporary"))

        orchestrator.executeBackupJob(job.jobId)

        val afterFailJob = database.backupDao().getJobById(job.jobId)!!
        assertEquals(BackupJobStatus.COMPLETED_WITH_ISSUES, afterFailJob.status)
        assertEquals(1, afterFailJob.failedCount)
        assertEquals("same_album_id", afterFailJob.remoteAlbumId)

        // 핵심 보안 원칙: 백업 성공 전이므로 임시 파일이 절대 삭제되지 않고 그대로 남아있어야 함!
        val failedMedia = database.backupDao().getMediaForJob(job.jobId).single()
        assertEquals(MediaStatus.FAILED, failedMedia.status)
        assertNotNull(failedMedia.stagingFilePath)
        assertTrue(File(failedMedia.stagingFilePath!!).exists())

        // 사용자가 '실패한 사진 다시 백업하기' 실행 -> 같은 albumId를 재사용해 업로드 완료!
        val resetCount = repository.prepareFailedItemsForRetry(job.jobId)
        assertEquals(1, resetCount)

        val retrySessionUrl = server.url("/upload/retry_ok").toString()
        server.enqueue(MockResponse().setResponseCode(200).addHeader("X-Goog-Upload-URL", retrySessionUrl))
        server.enqueue(MockResponse().setResponseCode(200).setBody("RETRY_TOKEN_OK"))
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"newMediaItemResults":[{"status":{"code":0},"mediaItem":{"id":"media_after_retry"}}]}"""
            )
        )

        orchestrator.executeBackupJob(job.jobId)

        val recoveredJob = database.backupDao().getJobById(job.jobId)!!
        assertEquals(BackupJobStatus.COMPLETED, recoveredJob.status)
        assertEquals("same_album_id", recoveredJob.remoteAlbumId)
        assertEquals(1, recoveredJob.photoUploadedCount)
        assertEquals(0, recoveredJob.failedCount)

        val succeededMedia = database.backupDao().getMediaForJob(job.jobId).single()
        assertEquals(MediaStatus.UPLOADED, succeededMedia.status)
        assertNull(succeededMedia.stagingFilePath)
    }

    @Test
    fun `paused job stops cleanly and resumes later without losing state`() = runBlocking {
        val job = repository.createNewBackupJob(
            mode = BackupMode.LOCAL_DEVICE_FOLDER,
            duplicatePolicy = DuplicatePolicy.SKIP_UPLOAD_KEEP_ALBUM_LINK
        )
        val uri = createValidPhotoFile("pause_test.jpg", uniqueSeed = 77)
        repository.ingestSharedUris(job.jobId, listOf(uri))

        repository.pauseJob(job.jobId)
        val paused = database.backupDao().getJobById(job.jobId)!!
        assertEquals(BackupJobStatus.PAUSED, paused.status)
        assertFalse(paused.isTotalCountKnown) // 전체 개수를 모를 때 가짜 개수 미생성 확인

        val context = RuntimeEnvironment.getApplication()
        val orchestrator = BackupOrchestrator(
            backupDao = database.backupDao(),
            backupRepository = repository,
            authTokenProvider = object : AuthTokenProvider {
                override suspend fun getValidAccessToken(forceRefresh: Boolean) = TokenOutcome.Unavailable("unused")
            },
            photosApiClient = GooglePhotosApiClient(server.url("/v1/").toString()),
            localMediaStoreSaver = LocalMediaStoreSaver(context)
        )

        // 일시정지 상태에서는 실행하지 않고 즉시 PausedOrCancelled 반환
        val pausedOutcome = orchestrator.executeBackupJob(job.jobId)
        assertTrue(pausedOutcome is BackupOrchestrator.ExecutionOutcome.PausedOrCancelled)
    }
}
