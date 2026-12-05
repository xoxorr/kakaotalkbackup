package com.kakaomediabackup.network

import com.kakaomediabackup.util.SafeLog
import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.BufferedSink
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlin.math.min
import kotlin.random.Random

/**
 * Google Photos Library API 공식 REST 클라이언트 (photoslibrary.appendonly 범위 전용).
 *
 * 지원 기능:
 * 1. 앨범 생성 (POST /v1/albums)
 * 2. 분할 Resumable Upload (POST /v1/uploads - start / query / upload / finalize)
 * 3. 대용량 동영상 스트리밍 청크 전송 (OOM 방지)
 * 4. 실제 미디어 항목 생성 및 앨범 등록 (POST /v1/mediaItems:batchCreate)
 *    - HTTP 200 응답 성공과 개별 항목 생성 성공(status.code == 0, mediaItem.id 존재)을 엄격히 구분
 * 5. 기존 앱 생성 중복 미디어의 새 앨범 등록 유지 (POST /v1/albums/{albumId}:batchAddMediaItems)
 * 6. HTTP 429 (Retry-After 준수), HTTP 5xx, 네트워크 순단에 대한 Exponential Backoff 자동 재시도
 * 7. HTTP 401 토큰 만료 및 Google 계정 저장 용량 부족(Quota Exceeded) 정밀 감지
 */
class GooglePhotosApiClient(
    baseUrlString: String = DEFAULT_BASE_URL,
    private val httpClient: OkHttpClient = defaultOkHttpClient(),
    private val retryConfig: RetryConfig = RetryConfig()
) {

    data class RetryConfig(
        val maxAttempts: Int = 4,
        val initialBackoffMs: Long = 1_500L,
        val maxBackoffMs: Long = 20_000L,
        val preferredChunkMultiplier: Int = 16 // 256KB * 16 = 4MB 기본 청크
    )

    sealed class PhotosApiOutcome<out T> {
        data class Success<T>(val data: T) : PhotosApiOutcome<T>()
        data class Unauthorized(val message: String) : PhotosApiOutcome<Nothing>()
        data class StorageQuotaExceeded(val message: String) : PhotosApiOutcome<Nothing>()
        data class RateLimitedExhausted(val message: String) : PhotosApiOutcome<Nothing>()
        data class NetworkOrServerFailure(val message: String, val retryable: Boolean = true) : PhotosApiOutcome<Nothing>()
        data class PermanentFailure(val message: String) : PhotosApiOutcome<Nothing>()
    }

    data class CreatedAlbum(
        val albumId: String,
        val title: String,
        val productUrl: String?
    )

    data class ResumableUploadCompletion(
        val uploadToken: String,
        val sessionUrl: String,
        val totalBytesUploaded: Long
    )

    data class CreatedMediaItem(
        val mediaItemId: String,
        val productUrl: String?,
        val registeredInAlbum: Boolean
    )

    private val baseUrl: HttpUrl = baseUrlString.toHttpUrl()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val octetStreamMediaType = "application/octet-stream".toMediaType()

    /**
     * 1. 백업 앨범을 생성한다 (예: 카카오톡 백업_2026-12-05_10-30-00).
     */
    suspend fun createAlbum(
        accessToken: String,
        albumTitle: String
    ): PhotosApiOutcome<CreatedAlbum> {
        val url = baseUrl.newBuilder().addPathSegment("albums").build()
        val payload = json.encodeToString(
            CreateAlbumRequest(album = AlbumInput(title = albumTitle.take(500)))
        )

        return executeWithBackoff("createAlbum") {
            val request = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $accessToken")
                .post(payload.toRequestBody(jsonMediaType))
                .build()

            httpClient.newCall(request).execute().use { response ->
                val bodyText = response.body?.string().orEmpty()
                when {
                    response.isSuccessful -> {
                        val parsed = runCatching { json.decodeFromString<AlbumResponse>(bodyText) }.getOrNull()
                        if (parsed == null || parsed.id.isNullOrBlank()) {
                            StepAttempt.Terminal(PhotosApiOutcome.PermanentFailure("Google 포토 앨범 ID를 응답받지 못했습니다."))
                        } else {
                            StepAttempt.Done(
                                CreatedAlbum(
                                    albumId = parsed.id,
                                    title = parsed.title ?: albumTitle,
                                    productUrl = parsed.productUrl
                                )
                            )
                        }
                    }
                    else -> classifyHttpError(response.code, response.header("Retry-After"), bodyText)
                }
            }
        }
    }

    /**
     * 2. 대용량 사진·동영상을 Resumable Upload 프로토콜로 업로드하여 uploadToken을 획득한다.
     * 중단된 작업 재개 시 기존 sessionUrl의 서버 수신 오프셋(query)을 먼저 확인해 이어서 전송한다.
     */
    suspend fun uploadFileResumable(
        accessToken: String,
        file: File,
        displayFileName: String,
        mimeType: String,
        existingSessionUrl: String? = null,
        existingChunkGranularity: Int = DEFAULT_CHUNK_GRANULARITY,
        onSessionReady: suspend (sessionUrl: String, chunkGranularity: Int) -> Unit = { _, _ -> },
        onProgressOffset: suspend (uploadedBytes: Long) -> Unit = {}
    ): PhotosApiOutcome<ResumableUploadCompletion> {
        if (!file.exists() || file.length() <= 0L) {
            return PhotosApiOutcome.PermanentFailure("업로드할 원본 파일이 없거나 비어 있습니다.")
        }

        val totalSize = file.length()
        var sessionUrl = existingSessionUrl
        var granularity = existingChunkGranularity.coerceAtLeast(DEFAULT_CHUNK_GRANULARITY)
        var currentOffset = 0L

        // 기존 세션 URL이 있으면 서버에 현재 수신된 바이트 오프셋 조회
        if (!sessionUrl.isNullOrBlank()) {
            when (val queryOutcome = queryUploadSessionOffset(accessToken, sessionUrl)) {
                is SessionQueryResult.Active -> {
                    currentOffset = queryOutcome.receivedBytes.coerceIn(0L, totalSize)
                }
                is SessionQueryResult.AlreadyFinalized -> {
                    if (queryOutcome.uploadToken.isNotBlank()) {
                        return PhotosApiOutcome.Success(
                            ResumableUploadCompletion(
                                uploadToken = queryOutcome.uploadToken,
                                sessionUrl = sessionUrl,
                                totalBytesUploaded = totalSize
                            )
                        )
                    }
                    sessionUrl = null
                }
                SessionQueryResult.ExpiredOrInvalid -> {
                    sessionUrl = null
                    currentOffset = 0L
                }
                is SessionQueryResult.Error -> {
                    return queryOutcome.error
                }
            }
        }

        // 유효한 세션이 없으면 새 Resumable Upload 세션 시작
        if (sessionUrl.isNullOrBlank()) {
            when (val startOutcome = initiateResumableSession(accessToken, displayFileName, mimeType, totalSize)) {
                is PhotosApiOutcome.Success -> {
                    sessionUrl = startOutcome.data.sessionUrl
                    granularity = startOutcome.data.chunkGranularity
                    currentOffset = 0L
                    onSessionReady(sessionUrl, granularity)
                }
                is PhotosApiOutcome.Unauthorized -> return startOutcome
                is PhotosApiOutcome.StorageQuotaExceeded -> return startOutcome
                is PhotosApiOutcome.RateLimitedExhausted -> return startOutcome
                is PhotosApiOutcome.NetworkOrServerFailure -> return startOutcome
                is PhotosApiOutcome.PermanentFailure -> return startOutcome
            }
        }

        val activeSessionUrl = sessionUrl
        val chunkSize = (granularity.toLong() * retryConfig.preferredChunkMultiplier.coerceAtLeast(1))
            .coerceAtLeast(granularity.toLong())

        while (currentOffset < totalSize) {
            val remaining = totalSize - currentOffset
            val bytesToSend = min(chunkSize, remaining)
            val isFinalChunk = (currentOffset + bytesToSend) >= totalSize
            val uploadCommand = if (isFinalChunk) "upload, finalize" else "upload"

            val chunkOutcome = executeWithBackoff("uploadChunk@$currentOffset") {
                val body = FileSliceRequestBody(
                    file = file,
                    offset = currentOffset,
                    byteCount = bytesToSend,
                    mediaType = octetStreamMediaType
                )
                val request = Request.Builder()
                    .url(activeSessionUrl)
                    .header("Authorization", "Bearer $accessToken")
                    .header("X-Goog-Upload-Offset", currentOffset.toString())
                    .header("X-Goog-Upload-Command", uploadCommand)
                    .post(body)
                    .build()

                httpClient.newCall(request).execute().use { response ->
                    val responseBody = response.body?.string().orEmpty()
                    when {
                        response.isSuccessful -> {
                            StepAttempt.Done(responseBody.trim())
                        }
                        response.code in listOf(404, 410) -> {
                            StepAttempt.Terminal(
                                PhotosApiOutcome.NetworkOrServerFailure(
                                    "업로드 세션이 만료되어 처음부터 다시 연결이 필요합니다.",
                                    retryable = true
                                )
                            )
                        }
                        else -> classifyHttpError(response.code, response.header("Retry-After"), responseBody)
                    }
                }
            }

            when (chunkOutcome) {
                is PhotosApiOutcome.Success -> {
                    currentOffset += bytesToSend
                    onProgressOffset(currentOffset)
                    if (isFinalChunk) {
                        val uploadToken = chunkOutcome.data
                        return if (uploadToken.isBlank()) {
                            PhotosApiOutcome.NetworkOrServerFailure(
                                "파일 전송은 완료되었으나 업로드 토큰이 비어 있습니다.",
                                retryable = true
                            )
                        } else {
                            PhotosApiOutcome.Success(
                                ResumableUploadCompletion(
                                    uploadToken = uploadToken,
                                    sessionUrl = activeSessionUrl,
                                    totalBytesUploaded = totalSize
                                )
                            )
                        }
                    }
                }
                is PhotosApiOutcome.Unauthorized -> return chunkOutcome
                is PhotosApiOutcome.StorageQuotaExceeded -> return chunkOutcome
                is PhotosApiOutcome.RateLimitedExhausted -> return chunkOutcome
                is PhotosApiOutcome.PermanentFailure -> return chunkOutcome
                is PhotosApiOutcome.NetworkOrServerFailure -> {
                    // 전송 중 네트워크/5xx 발생 시 서버가 실제로 받은 오프셋을 다시 확인
                    when (val recovered = queryUploadSessionOffset(accessToken, activeSessionUrl)) {
                        is SessionQueryResult.Active -> {
                            if (recovered.receivedBytes > currentOffset) {
                                currentOffset = recovered.receivedBytes
                                onProgressOffset(currentOffset)
                                continue
                            }
                        }
                        is SessionQueryResult.AlreadyFinalized -> {
                            if (recovered.uploadToken.isNotBlank()) {
                                return PhotosApiOutcome.Success(
                                    ResumableUploadCompletion(
                                        uploadToken = recovered.uploadToken,
                                        sessionUrl = activeSessionUrl,
                                        totalBytesUploaded = totalSize
                                    )
                                )
                            }
                        }
                        else -> Unit
                    }
                    return chunkOutcome
                }
            }
        }

        return PhotosApiOutcome.NetworkOrServerFailure("업로드 루프가 예기치 않게 종료되었습니다.", retryable = true)
    }

    /**
     * 3. 업로드 토큰(uploadToken)을 사용해 실제 Google 포토 미디어 항목을 생성하고 지정된 앨범에 등록한다.
     * 주의: HTTP 200 응답이어도 내부 newMediaItemResults[0].status.code != 0이면 실패로 정확히 구분한다.
     */
    suspend fun createMediaItem(
        accessToken: String,
        uploadToken: String,
        fileName: String,
        albumId: String?
    ): PhotosApiOutcome<CreatedMediaItem> {
        val url = "${baseUrl}mediaItems:batchCreate".toHttpUrl()
        val safeFileName = fileName.take(255)
        val payload = json.encodeToString(
            BatchCreateRequest(
                albumId = albumId?.takeIf { it.isNotBlank() },
                newMediaItems = listOf(
                    NewMediaItemInput(
                        simpleMediaItem = SimpleMediaItemInput(
                            uploadToken = uploadToken,
                            fileName = safeFileName
                        )
                    )
                )
            )
        )

        return executeWithBackoff("mediaItems.batchCreate") {
            val request = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $accessToken")
                .post(payload.toRequestBody(jsonMediaType))
                .build()

            httpClient.newCall(request).execute().use { response ->
                val bodyText = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    return@use classifyHttpError(response.code, response.header("Retry-After"), bodyText)
                }

                val parsed = runCatching { json.decodeFromString<BatchCreateResponse>(bodyText) }.getOrNull()
                val itemResult = parsed?.newMediaItemResults?.firstOrNull()
                    ?: return@use StepAttempt.Terminal(
                        PhotosApiOutcome.NetworkOrServerFailure("미디어 생성 결과 항목이 비어 있습니다.", retryable = true)
                    )

                val grpcCode = itemResult.status?.code ?: 0
                val statusMessage = itemResult.status?.message.orEmpty()
                val createdId = itemResult.mediaItem?.id

                when {
                    grpcCode == 0 && !createdId.isNullOrBlank() -> {
                        StepAttempt.Done(
                            CreatedMediaItem(
                                mediaItemId = createdId,
                                productUrl = itemResult.mediaItem.productUrl,
                                registeredInAlbum = !albumId.isNullOrBlank()
                            )
                        )
                    }
                    grpcCode == 8 || isQuotaMessage(statusMessage) -> {
                        StepAttempt.Terminal(
                            PhotosApiOutcome.StorageQuotaExceeded(
                                "Google 계정 저장 공간이 가득 차서 더 이상 업로드할 수 없습니다."
                            )
                        )
                    }
                    grpcCode in listOf(4, 10, 13, 14) -> {
                        // DEADLINE_EXCEEDED, ABORTED, INTERNAL, UNAVAILABLE -> 재시도 대상
                        StepAttempt.Retryable("Google 포토 서버 일시 오류 (코드 $grpcCode)")
                    }
                    else -> {
                        StepAttempt.Terminal(
                            PhotosApiOutcome.PermanentFailure(
                                "Google 포토 미디어 등록 실패 (코드 $grpcCode: ${statusMessage.ifBlank { "지원되지 않는 미디어" }})"
                            )
                        )
                    }
                }
            }
        }
    }

    /**
     * 4. 중복 파일 업로드를 생략하더라도, 이전에 본 앱이 업로드했던 동일 미디어(remoteMediaItemId)를
     * 새 백업 앨범에도 연결하여 앨범 구성을 온전히 유지한다.
     */
    suspend fun addExistingMediaToAlbum(
        accessToken: String,
        albumId: String,
        mediaItemId: String
    ): PhotosApiOutcome<Boolean> {
        if (albumId.isBlank() || mediaItemId.isBlank()) {
            return PhotosApiOutcome.Success(false)
        }
        val encodedAlbumId = URLEncoder.encode(albumId, "UTF-8")
        val url = "${baseUrl}albums/$encodedAlbumId:batchAddMediaItems".toHttpUrl()
        val payload = json.encodeToString(
            BatchAddMediaItemsRequest(mediaItemIds = listOf(mediaItemId))
        )

        return executeWithBackoff("albums.batchAddMediaItems") {
            val request = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $accessToken")
                .post(payload.toRequestBody(jsonMediaType))
                .build()

            httpClient.newCall(request).execute().use { response ->
                val bodyText = response.body?.string().orEmpty()
                when {
                    response.isSuccessful -> StepAttempt.Done(true)
                    // 이미 삭제되었거나 다른 계정 항목인 경우 중복 제외 자체는 유지
                    response.code in listOf(400, 404) -> StepAttempt.Done(false)
                    else -> classifyHttpError(response.code, response.header("Retry-After"), bodyText)
                }
            }
        }
    }

    private data class StartedSession(
        val sessionUrl: String,
        val chunkGranularity: Int
    )

    private suspend fun initiateResumableSession(
        accessToken: String,
        displayFileName: String,
        mimeType: String,
        rawSizeBytes: Long
    ): PhotosApiOutcome<StartedSession> {
        val url = baseUrl.newBuilder().addPathSegment("uploads").build()
        val asciiHeaderName = URLEncoder.encode(displayFileName.take(200), "UTF-8")

        return executeWithBackoff("initiateResumableSession") {
            val request = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $accessToken")
                .header("X-Goog-Upload-Protocol", "resumable")
                .header("X-Goog-Upload-Command", "start")
                .header("X-Goog-Upload-Content-Type", mimeType)
                .header("X-Goog-Upload-File-Name", asciiHeaderName)
                .header("X-Goog-Upload-Raw-Size", rawSizeBytes.toString())
                .post(ByteArray(0).toRequestBody(null, 0, 0))
                .build()

            httpClient.newCall(request).execute().use { response ->
                val bodyText = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    val uploadUrl = response.header("X-Goog-Upload-URL")
                    val granularity = response.header("X-Goog-Upload-Chunk-Granularity")
                        ?.toIntOrNull()
                        ?.takeIf { it > 0 }
                        ?: DEFAULT_CHUNK_GRANULARITY

                    if (uploadUrl.isNullOrBlank()) {
                        StepAttempt.Terminal(
                            PhotosApiOutcome.NetworkOrServerFailure("Resumable 업로드 세션 URL이 반환되지 않았습니다.")
                        )
                    } else {
                        StepAttempt.Done(StartedSession(sessionUrl = uploadUrl, chunkGranularity = granularity))
                    }
                } else {
                    classifyHttpError(response.code, response.header("Retry-After"), bodyText)
                }
            }
        }
    }

    private sealed class SessionQueryResult {
        data class Active(val receivedBytes: Long) : SessionQueryResult()
        data class AlreadyFinalized(val uploadToken: String) : SessionQueryResult()
        data object ExpiredOrInvalid : SessionQueryResult()
        data class Error(val error: PhotosApiOutcome<Nothing>) : SessionQueryResult()
    }

    private suspend fun queryUploadSessionOffset(
        accessToken: String,
        sessionUrl: String
    ): SessionQueryResult {
        val outcome = executeWithBackoff("queryUploadSession") {
            val request = Request.Builder()
                .url(sessionUrl)
                .header("Authorization", "Bearer $accessToken")
                .header("X-Goog-Upload-Command", "query")
                .post(ByteArray(0).toRequestBody(null, 0, 0))
                .build()

            httpClient.newCall(request).execute().use { response ->
                val bodyText = response.body?.string().orEmpty()
                when {
                    response.isSuccessful -> {
                        val status = response.header("X-Goog-Upload-Status")?.lowercase().orEmpty()
                        val received = response.header("X-Goog-Upload-Size-Received")?.toLongOrNull() ?: 0L
                        when (status) {
                            "active", "" -> StepAttempt.Done(SessionQueryResult.Active(received))
                            "final" -> StepAttempt.Done(SessionQueryResult.AlreadyFinalized(bodyText.trim()))
                            else -> StepAttempt.Done(SessionQueryResult.ExpiredOrInvalid)
                        }
                    }
                    response.code in listOf(404, 410) -> {
                        StepAttempt.Done(SessionQueryResult.ExpiredOrInvalid)
                    }
                    else -> classifyHttpError(response.code, response.header("Retry-After"), bodyText)
                }
            }
        }

        return when (outcome) {
            is PhotosApiOutcome.Success -> outcome.data
            is PhotosApiOutcome.Unauthorized -> SessionQueryResult.Error(outcome)
            is PhotosApiOutcome.StorageQuotaExceeded -> SessionQueryResult.Error(outcome)
            is PhotosApiOutcome.RateLimitedExhausted -> SessionQueryResult.Error(outcome)
            is PhotosApiOutcome.NetworkOrServerFailure -> SessionQueryResult.Error(outcome)
            is PhotosApiOutcome.PermanentFailure -> SessionQueryResult.Error(outcome)
        }
    }

    private sealed class StepAttempt<out T> {
        data class Done<T>(val value: T) : StepAttempt<T>()
        data class Retryable(val reason: String, val retryAfterMs: Long? = null, val isRateLimit: Boolean = false) : StepAttempt<Nothing>()
        data class Terminal(val outcome: PhotosApiOutcome<Nothing>) : StepAttempt<Nothing>()
    }

    private fun classifyHttpError(
        httpCode: Int,
        retryAfterHeader: String?,
        bodyText: String
    ): StepAttempt<Nothing> {
        return when (httpCode) {
            401 -> StepAttempt.Terminal(
                PhotosApiOutcome.Unauthorized("Google 인증 토큰이 만료되었습니다.")
            )
            429 -> {
                if (isStorageFullBody(bodyText)) {
                    StepAttempt.Terminal(
                        PhotosApiOutcome.StorageQuotaExceeded("Google 계정 저장 용량이 부족합니다.")
                    )
                } else {
                    val retryAfterMs = retryAfterHeader?.trim()?.toLongOrNull()?.times(1_000L)
                    StepAttempt.Retryable(
                        reason = "요청이 많아 잠시 대기 후 다시 시도합니다 (HTTP 429).",
                        retryAfterMs = retryAfterMs,
                        isRateLimit = true
                    )
                }
            }
            403, 507 -> {
                if (isStorageFullBody(bodyText) || httpCode == 507) {
                    StepAttempt.Terminal(
                        PhotosApiOutcome.StorageQuotaExceeded("Google 계정 저장 공간이 부족하여 업로드할 수 없습니다.")
                    )
                } else {
                    StepAttempt.Terminal(
                        PhotosApiOutcome.Unauthorized("Google 포토 업로드 권한 확인이 필요합니다 (HTTP 403).")
                    )
                }
            }
            in 500..599, 408 -> {
                StepAttempt.Retryable("Google 서버 일시 지연 (HTTP $httpCode)")
            }
            else -> {
                StepAttempt.Terminal(
                    PhotosApiOutcome.PermanentFailure("Google API 요청 오류 (HTTP $httpCode)")
                )
            }
        }
    }

    private fun isStorageFullBody(bodyText: String): Boolean {
        val lower = bodyText.lowercase()
        return (lower.contains("storage") && (lower.contains("full") || lower.contains("exceeded") || lower.contains("insufficient"))) ||
            lower.contains("storagequotaexceeded")
    }

    private fun isQuotaMessage(msg: String): Boolean {
        val lower = msg.lowercase()
        return lower.contains("quota") || lower.contains("storage") || lower.contains("exhausted")
    }

    /**
     * 지수 백오프(Exponential Backoff + Jitter) 및 Retry-After 헤더를 준수하는 공통 실행기.
     */
    private suspend fun <T> executeWithBackoff(
        operationName: String,
        block: () -> StepAttempt<T>
    ): PhotosApiOutcome<T> {
        var attempt = 0
        var lastReason = "네트워크 연결 오류"
        var sawRateLimit = false

        while (attempt < retryConfig.maxAttempts) {
            attempt++
            val stepResult = try {
                block()
            } catch (e: IOException) {
                SafeLog.w("PhotosAPI", "$operationName IOException attempt=$attempt")
                StepAttempt.Retryable("인터넷 연결이 불안정합니다 (${e.javaClass.simpleName}).")
            } catch (e: Exception) {
                SafeLog.e("PhotosAPI", "$operationName unexpected exception", e)
                return PhotosApiOutcome.PermanentFailure("요청 처리 중 예기치 않은 오류가 발생했습니다.")
            }

            when (stepResult) {
                is StepAttempt.Done -> return PhotosApiOutcome.Success(stepResult.value)
                is StepAttempt.Terminal -> return stepResult.outcome
                is StepAttempt.Retryable -> {
                    lastReason = stepResult.reason
                    if (stepResult.isRateLimit) sawRateLimit = true
                    if (attempt >= retryConfig.maxAttempts) break

                    val exponential = (retryConfig.initialBackoffMs * (1L shl (attempt - 1)))
                        .coerceAtMost(retryConfig.maxBackoffMs)
                    val jitter = if (retryConfig.initialBackoffMs >= 100L) {
                        Random.nextLong(0L, retryConfig.initialBackoffMs / 2)
                    } else {
                        0L
                    }
                    val waitMs = maxOf(stepResult.retryAfterMs ?: 0L, exponential + jitter)
                        .coerceAtMost(retryConfig.maxBackoffMs)
                    delay(waitMs)
                }
            }
        }

        return if (sawRateLimit) {
            PhotosApiOutcome.RateLimitedExhausted("Google 포토 일시 요청 한도에 도달했습니다. 잠시 후 자동으로 다시 시도할 수 있습니다.")
        } else {
            PhotosApiOutcome.NetworkOrServerFailure(lastReason, retryable = true)
        }
    }

    /**
     * 대용량 파일의 특정 구간(offset ~ offset+byteCount)만 디스크에서 직접 스트리밍하는 RequestBody.
     */
    private class FileSliceRequestBody(
        private val file: File,
        private val offset: Long,
        private val byteCount: Long,
        private val mediaType: okhttp3.MediaType
    ) : RequestBody() {
        override fun contentType(): okhttp3.MediaType = mediaType
        override fun contentLength(): Long = byteCount

        override fun writeTo(sink: BufferedSink) {
            RandomAccessFile(file, "r").use { raf ->
                raf.seek(offset)
                val buffer = ByteArray(64 * 1024)
                var remaining = byteCount
                while (remaining > 0L) {
                    val toRead = min(buffer.size.toLong(), remaining).toInt()
                    val read = raf.read(buffer, 0, toRead)
                    if (read <= 0) throw IOException("파일 스트리밍 중 예상보다 일찍 끝에 도달했습니다.")
                    sink.write(buffer, 0, read)
                    remaining -= read
                }
            }
        }
    }

    @Serializable
    private data class CreateAlbumRequest(val album: AlbumInput)

    @Serializable
    private data class AlbumInput(val title: String)

    @Serializable
    private data class AlbumResponse(
        val id: String? = null,
        val title: String? = null,
        val productUrl: String? = null
    )

    @Serializable
    private data class BatchCreateRequest(
        val albumId: String? = null,
        val newMediaItems: List<NewMediaItemInput>
    )

    @Serializable
    private data class NewMediaItemInput(
        val simpleMediaItem: SimpleMediaItemInput
    )

    @Serializable
    private data class SimpleMediaItemInput(
        val uploadToken: String,
        val fileName: String? = null
    )

    @Serializable
    private data class BatchCreateResponse(
        val newMediaItemResults: List<NewMediaItemResultDto>? = null
    )

    @Serializable
    private data class NewMediaItemResultDto(
        val uploadToken: String? = null,
        val status: RpcStatusDto? = null,
        val mediaItem: MediaItemDto? = null
    )

    @Serializable
    private data class RpcStatusDto(
        val code: Int? = null,
        val message: String? = null
    )

    @Serializable
    private data class MediaItemDto(
        val id: String? = null,
        val productUrl: String? = null
    )

    @Serializable
    private data class BatchAddMediaItemsRequest(
        val mediaItemIds: List<String>
    )

    companion object {
        const val DEFAULT_BASE_URL = "https://photoslibrary.googleapis.com/v1/"
        const val DEFAULT_CHUNK_GRANULARITY = 262_144 // 256 KB

        fun defaultOkHttpClient(): OkHttpClient {
            return OkHttpClient.Builder()
                .connectTimeout(30, TimeUnit.SECONDS)
                .writeTimeout(120, TimeUnit.SECONDS)
                .readTimeout(120, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .build()
        }
    }
}
