package com.kakaomediabackup.backup

import com.kakaomediabackup.auth.AuthTokenProvider
import com.kakaomediabackup.auth.TokenOutcome
import com.kakaomediabackup.data.BackupJobStatus
import com.kakaomediabackup.data.BackupMode
import com.kakaomediabackup.data.MediaStatus
import com.kakaomediabackup.database.BackupDao
import com.kakaomediabackup.database.BackupJobEntity
import com.kakaomediabackup.database.BackupMediaEntity
import com.kakaomediabackup.media.LocalMediaStoreSaver
import com.kakaomediabackup.network.GooglePhotosApiClient
import com.kakaomediabackup.network.GooglePhotosApiClient.PhotosApiOutcome
import com.kakaomediabackup.repository.BackupRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 백업 실행 오케스트레이터.
 *
 * - Google 포토 클라우드 백업 모드(V2)와 휴대폰 로컬 폴더 저장 모드(V1)를 명확히 분리하여 수행한다.
 * - 로컬 폴더 저장 완료를 클라우드 업로드 완료와 혼동하지 않도록 모드별 상태 문구와 필드를 기록한다.
 * - 도중에 앱이 종료되거나 네트워크가 끊겨도 동일한 jobId, remoteAlbumId, resumableUploadUrl을 재사용하여
 *   마지막 성공 상태부터 안전하게 이어서 실행한다.
 */
class BackupOrchestrator(
    private val backupDao: BackupDao,
    private val backupRepository: BackupRepository,
    private val authTokenProvider: AuthTokenProvider,
    private val photosApiClient: GooglePhotosApiClient,
    private val localMediaStoreSaver: LocalMediaStoreSaver
) {

    sealed class ExecutionOutcome {
        data class Completed(val job: BackupJobEntity) : ExecutionOutcome()
        data class PausedOrCancelled(val job: BackupJobEntity) : ExecutionOutcome()
        data class AuthRequired(val reason: String) : ExecutionOutcome()
        data class QuotaExceeded(val reason: String) : ExecutionOutcome()
        data class TransientRetryNeeded(val reason: String) : ExecutionOutcome()
    }

    /**
     * 지정된 백업 작업(jobId)의 대기 중 미디어를 순차 처리한다.
     * @param isAutomationStillCollecting 접근성 자동화가 아직 카카오톡에서 추가 미디어를 수집 중이면 true
     */
    suspend fun executeBackupJob(
        jobId: String,
        isAutomationStillCollecting: Boolean = false,
        onItemProgress: suspend (completedCount: Int, currentFileName: String) -> Unit = { _, _ -> }
    ): ExecutionOutcome = withContext(Dispatchers.IO) {
        val initialJob = backupDao.getJobById(jobId)
            ?: return@withContext ExecutionOutcome.TransientRetryNeeded("백업 작업 정보를 찾을 수 없습니다.")

        if (initialJob.status == BackupJobStatus.PAUSED || initialJob.status == BackupJobStatus.CANCELLED) {
            return@withContext ExecutionOutcome.PausedOrCancelled(initialJob)
        }

        return@withContext when (initialJob.mode) {
            BackupMode.GOOGLE_PHOTOS_CLOUD -> executeCloudBackup(initialJob, isAutomationStillCollecting, onItemProgress)
            BackupMode.LOCAL_DEVICE_FOLDER -> executeLocalBackup(initialJob, isAutomationStillCollecting, onItemProgress)
        }
    }

    private suspend fun executeCloudBackup(
        startJob: BackupJobEntity,
        isAutomationStillCollecting: Boolean,
        onItemProgress: suspend (Int, String) -> Unit
    ): ExecutionOutcome {
        val jobId = startJob.jobId

        // 1. 유효한 Google OAuth 액세스 토큰 확인
        var accessToken = when (val tokenRes = authTokenProvider.getValidAccessToken(forceRefresh = false)) {
            is TokenOutcome.Available -> tokenRes.accessToken
            is TokenOutcome.NeedsUserConsent -> {
                markAuthRequired(jobId, tokenRes.reason)
                return ExecutionOutcome.AuthRequired(tokenRes.reason)
            }
            is TokenOutcome.Unavailable -> {
                backupDao.updateJobStatus(jobId, BackupJobStatus.PROCESSING, tokenRes.reason)
                return ExecutionOutcome.TransientRetryNeeded(tokenRes.reason)
            }
        }

        // 2. Google 포토 백업 앨범 자동 생성 (재개 시 기존 remoteAlbumId 그대로 사용)
        var currentJob = backupDao.getJobById(jobId) ?: startJob
        var remoteAlbumId = currentJob.remoteAlbumId
        if (remoteAlbumId.isNullOrBlank()) {
            backupDao.updateJobStatus(
                jobId = jobId,
                status = BackupJobStatus.PROCESSING,
                stepText = "Google 포토에 '${currentJob.albumTitle}' 앨범을 만들고 있어요."
            )

            var albumRes = photosApiClient.createAlbum(accessToken, currentJob.albumTitle)
            if (albumRes is PhotosApiOutcome.Unauthorized) {
                when (val refreshed = authTokenProvider.getValidAccessToken(forceRefresh = true)) {
                    is TokenOutcome.Available -> {
                        accessToken = refreshed.accessToken
                        albumRes = photosApiClient.createAlbum(accessToken, currentJob.albumTitle)
                    }
                    is TokenOutcome.NeedsUserConsent -> {
                        markAuthRequired(jobId, refreshed.reason)
                        return ExecutionOutcome.AuthRequired(refreshed.reason)
                    }
                    is TokenOutcome.Unavailable -> {
                        return ExecutionOutcome.TransientRetryNeeded(refreshed.reason)
                    }
                }
            }

            when (albumRes) {
                is PhotosApiOutcome.Success -> {
                    remoteAlbumId = albumRes.data.albumId
                    currentJob = (backupDao.getJobById(jobId) ?: currentJob).copy(
                        remoteAlbumId = remoteAlbumId,
                        status = BackupJobStatus.PROCESSING,
                        currentStepText = "Google 포토 앨범 준비 완료. 사진과 동영상을 업로드하고 있어요.",
                        lastErrorMessage = null,
                        updatedAtEpochMs = System.currentTimeMillis()
                    )
                    backupDao.updateJob(currentJob)
                }
                is PhotosApiOutcome.Unauthorized -> {
                    markAuthRequired(jobId, albumRes.message)
                    return ExecutionOutcome.AuthRequired(albumRes.message)
                }
                is PhotosApiOutcome.StorageQuotaExceeded -> {
                    markQuotaExceeded(jobId, albumRes.message)
                    return ExecutionOutcome.QuotaExceeded(albumRes.message)
                }
                is PhotosApiOutcome.RateLimitedExhausted -> {
                    backupDao.updateJobStatus(jobId, BackupJobStatus.PROCESSING, albumRes.message)
                    return ExecutionOutcome.TransientRetryNeeded(albumRes.message)
                }
                is PhotosApiOutcome.NetworkOrServerFailure -> {
                    backupDao.updateJobStatus(jobId, BackupJobStatus.PROCESSING, albumRes.message)
                    return ExecutionOutcome.TransientRetryNeeded(albumRes.message)
                }
                is PhotosApiOutcome.PermanentFailure -> {
                    backupDao.updateJob(
                        currentJob.copy(
                            status = BackupJobStatus.COMPLETED_WITH_ISSUES,
                            currentStepText = "앨범 생성 중 오류가 발생했어요.",
                            lastErrorMessage = albumRes.message,
                            updatedAtEpochMs = System.currentTimeMillis()
                        )
                    )
                    return ExecutionOutcome.Completed(backupDao.getJobById(jobId) ?: currentJob)
                }
            }
        }

        // 3. 중복 제외된 파일 중 이전 앱 업로드 ID가 있는 항목은 새 백업 앨범에도 등록 유지
        val allJobMedia = backupDao.getMediaForJob(jobId)
        allJobMedia.filter {
            it.status == MediaStatus.DUPLICATE &&
                !it.remoteMediaItemId.isNullOrBlank() &&
                !it.isRegisteredInAlbum
        }.forEach { dupItem ->
            val linkOutcome = photosApiClient.addExistingMediaToAlbum(
                accessToken = accessToken,
                albumId = remoteAlbumId,
                mediaItemId = dupItem.remoteMediaItemId!!
            )
            if (linkOutcome is PhotosApiOutcome.Success) {
                backupDao.updateMedia(
                    dupItem.copy(
                        isRegisteredInAlbum = linkOutcome.data,
                        updatedAtEpochMs = System.currentTimeMillis()
                    )
                )
            }
        }

        // 4. 대기 중인 미디어 순차 업로드 (Google 공식 가이드에 따라 batchCreate는 직렬 실행)
        val pendingItems = backupDao.getPendingUploadMediaForJob(jobId)
        for (item in pendingItems) {
            val latestJob = backupDao.getJobById(jobId) ?: break
            if (latestJob.status == BackupJobStatus.PAUSED || latestJob.status == BackupJobStatus.CANCELLED) {
                return ExecutionOutcome.PausedOrCancelled(latestJob)
            }

            onItemProgress(latestJob.totalUploadedCount, item.fileName)
            backupDao.updateJobStatus(
                jobId = jobId,
                status = BackupJobStatus.PROCESSING,
                stepText = "Google 포토에 '${item.fileName}' 파일을 업로드하고 있어요."
            )

            val singleResult = uploadSingleCloudItem(
                item = item,
                initialAccessToken = accessToken,
                albumId = remoteAlbumId
            )

            when (singleResult) {
                is SingleItemCloudResult.Uploaded -> {
                    accessToken = singleResult.latestToken
                    backupRepository.refreshJobCounters(jobId)
                    backupRepository.cleanupVerifiedStagingFiles()
                }
                is SingleItemCloudResult.AuthError -> {
                    markAuthRequired(jobId, singleResult.reason)
                    return ExecutionOutcome.AuthRequired(singleResult.reason)
                }
                is SingleItemCloudResult.QuotaError -> {
                    markQuotaExceeded(jobId, singleResult.reason)
                    return ExecutionOutcome.QuotaExceeded(singleResult.reason)
                }
                is SingleItemCloudResult.RetryLater -> {
                    backupRepository.refreshJobCounters(jobId)
                    return ExecutionOutcome.TransientRetryNeeded(singleResult.reason)
                }
                SingleItemCloudResult.MarkedFailedContinue -> {
                    backupRepository.refreshJobCounters(jobId)
                }
            }
        }

        return finalizeJobState(jobId, isAutomationStillCollecting)
    }

    private sealed class SingleItemCloudResult {
        data class Uploaded(val latestToken: String) : SingleItemCloudResult()
        data class AuthError(val reason: String) : SingleItemCloudResult()
        data class QuotaError(val reason: String) : SingleItemCloudResult()
        data class RetryLater(val reason: String) : SingleItemCloudResult()
        data object MarkedFailedContinue : SingleItemCloudResult()
    }

    private suspend fun uploadSingleCloudItem(
        item: BackupMediaEntity,
        initialAccessToken: String,
        albumId: String
    ): SingleItemCloudResult {
        var currentToken = initialAccessToken
        var workingItem = item.copy(
            status = MediaStatus.UPLOADING,
            updatedAtEpochMs = System.currentTimeMillis()
        )
        backupDao.updateMedia(workingItem)

        // 1단계: 바이트 업로드 토큰(uploadToken) 확보 (이미 확보된 상태에서 재개된 경우 생략)
        var uploadToken = workingItem.uploadToken
        if (uploadToken.isNullOrBlank()) {
            val stagedPath = workingItem.stagingFilePath
            val stagedFile = stagedPath?.let { File(it) }
            if (stagedFile == null || !stagedFile.exists()) {
                backupDao.updateMedia(
                    workingItem.copy(
                        status = MediaStatus.FAILED,
                        failureReason = "임시 보관 파일을 찾을 수 없어 다시 공유가 필요합니다.",
                        updatedAtEpochMs = System.currentTimeMillis()
                    )
                )
                return SingleItemCloudResult.MarkedFailedContinue
            }

            var byteUpload = photosApiClient.uploadFileResumable(
                accessToken = currentToken,
                file = stagedFile,
                displayFileName = workingItem.fileName,
                mimeType = workingItem.mimeType,
                existingSessionUrl = workingItem.resumableUploadUrl,
                existingChunkGranularity = workingItem.chunkGranularity,
                onSessionReady = { sessionUrl, granularity ->
                    workingItem = workingItem.copy(
                        resumableUploadUrl = sessionUrl,
                        chunkGranularity = granularity,
                        updatedAtEpochMs = System.currentTimeMillis()
                    )
                    backupDao.updateMedia(workingItem)
                },
                onProgressOffset = { offset ->
                    workingItem = workingItem.copy(
                        uploadedByteOffset = offset,
                        updatedAtEpochMs = System.currentTimeMillis()
                    )
                    backupDao.updateMedia(workingItem)
                }
            )

            // 토큰 만료(401) 발생 시 1회 자동 갱신 후 즉시 재시도
            if (byteUpload is PhotosApiOutcome.Unauthorized) {
                when (val refreshed = authTokenProvider.getValidAccessToken(forceRefresh = true)) {
                    is TokenOutcome.Available -> {
                        currentToken = refreshed.accessToken
                        byteUpload = photosApiClient.uploadFileResumable(
                            accessToken = currentToken,
                            file = stagedFile,
                            displayFileName = workingItem.fileName,
                            mimeType = workingItem.mimeType,
                            existingSessionUrl = workingItem.resumableUploadUrl,
                            existingChunkGranularity = workingItem.chunkGranularity,
                            onSessionReady = { sessionUrl, granularity ->
                                workingItem = workingItem.copy(
                                    resumableUploadUrl = sessionUrl,
                                    chunkGranularity = granularity,
                                    updatedAtEpochMs = System.currentTimeMillis()
                                )
                                backupDao.updateMedia(workingItem)
                            },
                            onProgressOffset = { offset ->
                                workingItem = workingItem.copy(
                                    uploadedByteOffset = offset,
                                    updatedAtEpochMs = System.currentTimeMillis()
                                )
                                backupDao.updateMedia(workingItem)
                            }
                        )
                    }
                    is TokenOutcome.NeedsUserConsent -> return SingleItemCloudResult.AuthError(refreshed.reason)
                    is TokenOutcome.Unavailable -> return SingleItemCloudResult.RetryLater(refreshed.reason)
                }
            }

            when (byteUpload) {
                is PhotosApiOutcome.Success -> {
                    uploadToken = byteUpload.data.uploadToken
                    workingItem = workingItem.copy(
                        uploadToken = uploadToken,
                        uploadedByteOffset = byteUpload.data.totalBytesUploaded,
                        updatedAtEpochMs = System.currentTimeMillis()
                    )
                    backupDao.updateMedia(workingItem)
                }
                is PhotosApiOutcome.Unauthorized -> return SingleItemCloudResult.AuthError(byteUpload.message)
                is PhotosApiOutcome.StorageQuotaExceeded -> return SingleItemCloudResult.QuotaError(byteUpload.message)
                is PhotosApiOutcome.RateLimitedExhausted -> {
                    return markRetryOrFail(workingItem, byteUpload.message)
                }
                is PhotosApiOutcome.NetworkOrServerFailure -> {
                    return markRetryOrFail(workingItem, byteUpload.message)
                }
                is PhotosApiOutcome.PermanentFailure -> {
                    backupDao.updateMedia(
                        workingItem.copy(
                            status = MediaStatus.FAILED,
                            failureReason = byteUpload.message,
                            retryCount = workingItem.retryCount + 1,
                            updatedAtEpochMs = System.currentTimeMillis()
                        )
                    )
                    return SingleItemCloudResult.MarkedFailedContinue
                }
            }
        }

        // 2단계: 실제 Google 포토 미디어 항목 생성 및 앨범 등록 검증
        var createRes = photosApiClient.createMediaItem(
            accessToken = currentToken,
            uploadToken = uploadToken,
            fileName = workingItem.fileName,
            albumId = albumId
        )

        if (createRes is PhotosApiOutcome.Unauthorized) {
            when (val refreshed = authTokenProvider.getValidAccessToken(forceRefresh = true)) {
                is TokenOutcome.Available -> {
                    currentToken = refreshed.accessToken
                    createRes = photosApiClient.createMediaItem(
                        accessToken = currentToken,
                        uploadToken = uploadToken,
                        fileName = workingItem.fileName,
                        albumId = albumId
                    )
                }
                is TokenOutcome.NeedsUserConsent -> return SingleItemCloudResult.AuthError(refreshed.reason)
                is TokenOutcome.Unavailable -> return SingleItemCloudResult.RetryLater(refreshed.reason)
            }
        }

        return when (createRes) {
            is PhotosApiOutcome.Success -> {
                val nowMs = System.currentTimeMillis()
                backupDao.updateMedia(
                    workingItem.copy(
                        status = MediaStatus.UPLOADED,
                        remoteMediaItemId = createRes.data.mediaItemId,
                        isRegisteredInAlbum = createRes.data.registeredInAlbum,
                        failureReason = null,
                        verifiedSuccessAtEpochMs = nowMs,
                        updatedAtEpochMs = nowMs
                    )
                )
                SingleItemCloudResult.Uploaded(currentToken)
            }
            is PhotosApiOutcome.Unauthorized -> SingleItemCloudResult.AuthError(createRes.message)
            is PhotosApiOutcome.StorageQuotaExceeded -> SingleItemCloudResult.QuotaError(createRes.message)
            is PhotosApiOutcome.RateLimitedExhausted -> markRetryOrFail(workingItem, createRes.message)
            is PhotosApiOutcome.NetworkOrServerFailure -> markRetryOrFail(workingItem, createRes.message)
            is PhotosApiOutcome.PermanentFailure -> {
                backupDao.updateMedia(
                    workingItem.copy(
                        status = MediaStatus.FAILED,
                        uploadToken = null,
                        resumableUploadUrl = null,
                        failureReason = createRes.message,
                        retryCount = workingItem.retryCount + 1,
                        updatedAtEpochMs = System.currentTimeMillis()
                    )
                )
                SingleItemCloudResult.MarkedFailedContinue
            }
        }
    }

    private suspend fun markRetryOrFail(
        item: BackupMediaEntity,
        reason: String
    ): SingleItemCloudResult {
        val nextRetry = item.retryCount + 1
        return if (nextRetry >= MAX_ITEM_WORKER_RETRIES) {
            backupDao.updateMedia(
                item.copy(
                    status = MediaStatus.FAILED,
                    failureReason = reason,
                    retryCount = nextRetry,
                    updatedAtEpochMs = System.currentTimeMillis()
                )
            )
            SingleItemCloudResult.MarkedFailedContinue
        } else {
            backupDao.updateMedia(
                item.copy(
                    status = MediaStatus.UPLOADING,
                    failureReason = reason,
                    retryCount = nextRetry,
                    updatedAtEpochMs = System.currentTimeMillis()
                )
            )
            SingleItemCloudResult.RetryLater(reason)
        }
    }

    /**
     * 무료 대체 백업 모드(V1): 휴대폰 갤러리 폴더(Pictures/KakaoMediaBackup/yyyy-MM-dd_HH-mm-ss/)에 저장한다.
     * 클라우드 업로드 완료가 아닌 '휴대폰 폴더 저장 완료'임을 명확히 표시한다.
     */
    private suspend fun executeLocalBackup(
        startJob: BackupJobEntity,
        isAutomationStillCollecting: Boolean,
        onItemProgress: suspend (Int, String) -> Unit
    ): ExecutionOutcome {
        val jobId = startJob.jobId
        val pendingItems = backupDao.getPendingUploadMediaForJob(jobId)

        for (item in pendingItems) {
            val latestJob = backupDao.getJobById(jobId) ?: break
            if (latestJob.status == BackupJobStatus.PAUSED || latestJob.status == BackupJobStatus.CANCELLED) {
                return ExecutionOutcome.PausedOrCancelled(latestJob)
            }

            onItemProgress(latestJob.totalUploadedCount, item.fileName)
            backupDao.updateJobStatus(
                jobId = jobId,
                status = BackupJobStatus.PROCESSING,
                stepText = "휴대폰 갤러리 백업 폴더에 '${item.fileName}' 파일을 저장하고 있어요."
            )

            val stagedFile = item.stagingFilePath?.let { File(it) }
            if (stagedFile == null || !stagedFile.exists()) {
                backupDao.updateMedia(
                    item.copy(
                        status = MediaStatus.FAILED,
                        failureReason = "임시 보관 파일을 찾을 수 없습니다.",
                        updatedAtEpochMs = System.currentTimeMillis()
                    )
                )
                backupRepository.refreshJobCounters(jobId)
                continue
            }

            backupDao.updateMedia(
                item.copy(
                    status = MediaStatus.UPLOADING,
                    updatedAtEpochMs = System.currentTimeMillis()
                )
            )

            when (
                val saveRes = localMediaStoreSaver.saveToLocalBackupFolder(
                    stagedFile = stagedFile,
                    displayFileName = item.fileName,
                    mimeType = item.mimeType,
                    isVideo = item.isVideo,
                    expectedSha256 = item.sha256,
                    timestampKey = latestJob.timestampKey
                )
            ) {
                is LocalMediaStoreSaver.LocalSaveResult.Success -> {
                    val nowMs = System.currentTimeMillis()
                    backupDao.updateMedia(
                        item.copy(
                            status = MediaStatus.UPLOADED,
                            destinationMode = BackupMode.LOCAL_DEVICE_FOLDER,
                            localSavedUriString = saveRes.savedUri.toString(),
                            uploadedByteOffset = saveRes.verifiedBytes,
                            failureReason = null,
                            verifiedSuccessAtEpochMs = nowMs,
                            updatedAtEpochMs = nowMs
                        )
                    )
                    backupRepository.refreshJobCounters(jobId)
                    backupRepository.cleanupVerifiedStagingFiles()
                }
                is LocalMediaStoreSaver.LocalSaveResult.Failure -> {
                    if (saveRes.isStorageFull) {
                        backupDao.updateMedia(
                            item.copy(
                                status = MediaStatus.VERIFIED,
                                failureReason = saveRes.reason,
                                updatedAtEpochMs = System.currentTimeMillis()
                            )
                        )
                        markQuotaExceeded(jobId, saveRes.reason)
                        return ExecutionOutcome.QuotaExceeded(saveRes.reason)
                    } else {
                        backupDao.updateMedia(
                            item.copy(
                                status = MediaStatus.FAILED,
                                failureReason = saveRes.reason,
                                retryCount = item.retryCount + 1,
                                updatedAtEpochMs = System.currentTimeMillis()
                            )
                        )
                        backupRepository.refreshJobCounters(jobId)
                    }
                }
            }
        }

        return finalizeJobState(jobId, isAutomationStillCollecting)
    }

    private suspend fun finalizeJobState(
        jobId: String,
        isAutomationStillCollecting: Boolean
    ): ExecutionOutcome {
        val refreshed = backupRepository.refreshJobCounters(jobId)
            ?: return ExecutionOutcome.TransientRetryNeeded("작업 상태를 갱신하지 못했습니다.")

        val allItems = backupDao.getMediaForJob(jobId)
        val hasPendingChoices = allItems.any { it.status == MediaStatus.PENDING }
        val hasRemainingUploads = allItems.any { it.status in listOf(MediaStatus.VERIFIED, MediaStatus.UPLOADING) }

        if (isAutomationStillCollecting || hasPendingChoices || hasRemainingUploads) {
            val stepText = when {
                hasPendingChoices -> "중복된 사진 처리 방법을 선택해 주세요."
                isAutomationStillCollecting -> "카카오톡에서 다음 사진과 동영상을 계속 찾고 있어요."
                else -> "남은 사진과 동영상을 처리하고 있어요."
            }
            val collectingJob = refreshed.copy(
                status = if (isAutomationStillCollecting) BackupJobStatus.COLLECTING else BackupJobStatus.PROCESSING,
                currentStepText = stepText,
                updatedAtEpochMs = System.currentTimeMillis()
            )
            backupDao.updateJob(collectingJob)
            return ExecutionOutcome.Completed(collectingJob)
        }

        val nowMs = System.currentTimeMillis()
        val hasIssues = refreshed.failedCount > 0 || refreshed.unavailableCount > 0
        val finalStatus = if (hasIssues) {
            BackupJobStatus.COMPLETED_WITH_ISSUES
        } else {
            BackupJobStatus.COMPLETED
        }

        val completionText = when (refreshed.mode) {
            BackupMode.GOOGLE_PHOTOS_CLOUD -> {
                if (hasIssues) {
                    "Google 포토 클라우드 백업이 끝났습니다 (일부 확인 필요 항목 있음)."
                } else {
                    "Google 포토 클라우드 앨범 백업이 모두 완료되었습니다."
                }
            }
            BackupMode.LOCAL_DEVICE_FOLDER -> {
                if (hasIssues) {
                    "휴대폰 갤러리 폴더 저장이 끝났습니다 (일부 확인 필요 항목 있음)."
                } else {
                    "휴대폰 갤러리 백업 폴더 저장이 완료되었습니다 (클라우드 직접 업로드 아님)."
                }
            }
        }

        val completedJob = refreshed.copy(
            status = finalStatus,
            currentStepText = completionText,
            completedAtEpochMs = nowMs,
            updatedAtEpochMs = nowMs
        )
        backupDao.updateJob(completedJob)
        return ExecutionOutcome.Completed(completedJob)
    }

    private suspend fun markAuthRequired(jobId: String, reason: String) {
        val current = backupDao.getJobById(jobId) ?: return
        backupDao.updateJob(
            current.copy(
                status = BackupJobStatus.AUTH_REQUIRED,
                currentStepText = "Google 계정 다시 연결이 필요합니다.",
                lastErrorMessage = reason,
                updatedAtEpochMs = System.currentTimeMillis()
            )
        )
    }

    private suspend fun markQuotaExceeded(jobId: String, reason: String) {
        val current = backupDao.getJobById(jobId) ?: return
        backupDao.updateJob(
            current.copy(
                status = BackupJobStatus.QUOTA_EXCEEDED,
                currentStepText = "저장 공간이 부족하여 백업이 멈추었습니다.",
                lastErrorMessage = reason,
                updatedAtEpochMs = System.currentTimeMillis()
            )
        )
    }

    companion object {
        private const val MAX_ITEM_WORKER_RETRIES = 3
    }
}
