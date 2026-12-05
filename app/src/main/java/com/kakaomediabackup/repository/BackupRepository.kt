package com.kakaomediabackup.repository

import android.net.Uri
import com.kakaomediabackup.data.BackupJobStatus
import com.kakaomediabackup.data.BackupMode
import com.kakaomediabackup.data.DuplicatePolicy
import com.kakaomediabackup.data.MediaStatus
import com.kakaomediabackup.data.TempFileCleanupPolicy
import com.kakaomediabackup.database.BackupDao
import com.kakaomediabackup.database.BackupJobEntity
import com.kakaomediabackup.database.BackupMediaEntity
import com.kakaomediabackup.integrity.MediaIntegrityInspector
import com.kakaomediabackup.integrity.Sha256Hasher
import com.kakaomediabackup.media.StagingFileManager
import com.kakaomediabackup.util.FormatUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.time.Instant
import java.util.UUID

/**
 * 백업 작업 생성, 수신 파일 무결성·중복 검증, 상태 집계, 작업 중단/재개 및 임시 파일 정리를 담당하는 핵심 리포지토리.
 */
class BackupRepository(
    private val backupDao: BackupDao,
    private val stagingFileManager: StagingFileManager,
    private val settingsRepository: SettingsRepository
) {

    data class IngestionSummary(
        val jobId: String,
        val totalReceived: Int,
        val verifiedReadyCount: Int,
        val duplicateCount: Int,
        val pendingDuplicateChoiceCount: Int,
        val unavailableOrThumbnailCount: Int,
        val storageShortageDetected: Boolean
    )

    val latestJobFlow: Flow<BackupJobEntity?> = backupDao.observeLatestJob()
    val allJobsFlow: Flow<List<BackupJobEntity>> = backupDao.observeAllJobs()

    fun observeJob(jobId: String): Flow<BackupJobEntity?> = backupDao.observeJobById(jobId)
    fun observeMediaForJob(jobId: String): Flow<List<BackupMediaEntity>> = backupDao.observeMediaForJob(jobId)

    /**
     * 새로운 백업 세션을 시작한다.
     * Google 포토 앨범명('카카오톡 백업_yyyy-MM-dd_HH-mm-ss')과
     * 로컬 저장 폴더('Pictures/KakaoMediaBackup/yyyy-MM-dd_HH-mm-ss/')를 기기 현재 시간대로 생성한다.
     */
    suspend fun createNewBackupJob(
        mode: BackupMode,
        duplicatePolicy: DuplicatePolicy,
        isTotalCountKnown: Boolean = false,
        knownTotalCount: Int = 0
    ): BackupJobEntity = withContext(Dispatchers.IO) {
        val nowInstant = Instant.now()
        val nowMs = nowInstant.toEpochMilli()
        val timestampKey = FormatUtils.formatBackupTimestamp(nowInstant)
        val albumTitle = FormatUtils.buildGooglePhotosAlbumTitle(nowInstant)
        val localPath = FormatUtils.buildLocalBackupRelativePath(timestampKey)
        val jobId = "job_${timestampKey}_${UUID.randomUUID().toString().take(6)}"

        val stepMessage = when (mode) {
            BackupMode.GOOGLE_PHOTOS_CLOUD -> "Google 포토 백업 앨범을 준비하고 있어요."
            BackupMode.LOCAL_DEVICE_FOLDER -> "휴대폰 갤러리 백업 폴더를 준비하고 있어요."
        }

        val job = BackupJobEntity(
            jobId = jobId,
            mode = mode,
            status = BackupJobStatus.COLLECTING,
            timestampKey = timestampKey,
            albumTitle = albumTitle,
            remoteAlbumId = null,
            localRelativePath = localPath,
            duplicatePolicy = duplicatePolicy,
            isTotalCountKnown = isTotalCountKnown,
            knownTotalCount = if (isTotalCountKnown) knownTotalCount else 0,
            currentStepText = stepMessage,
            createdAtEpochMs = nowMs,
            updatedAtEpochMs = nowMs
        )
        backupDao.upsertJob(job)
        job
    }

    /**
     * 진행 중이거나 재개 가능한 백업 작업이 있으면 반환하고, 없으면 새로 생성한다.
     * 카카오톡에서 여러 번 분할 공유(Batch Share)될 때 동일한 백업 작업 ID와 앨범 ID를 유지해 준다.
     */
    suspend fun getOrCreateTargetJobForIncomingShare(
        fallbackMode: BackupMode,
        duplicatePolicy: DuplicatePolicy,
        batchSize: Int
    ): BackupJobEntity = withContext(Dispatchers.IO) {
        val active = backupDao.getActiveResumableJob()
        if (active != null && active.status in listOf(
                BackupJobStatus.COLLECTING,
                BackupJobStatus.PROCESSING,
                BackupJobStatus.PAUSED
            )
        ) {
            return@withContext active
        }
        // 사용자가 직접 카카오톡에서 공유하기를 눌러 전달한 단일 배치인 경우 수신 개수가 확정됨
        createNewBackupJob(
            mode = fallbackMode,
            duplicatePolicy = duplicatePolicy,
            isTotalCountKnown = true,
            knownTotalCount = batchSize
        )
    }

    suspend fun getActiveResumableJob(): BackupJobEntity? = withContext(Dispatchers.IO) {
        backupDao.getActiveResumableJob()
    }

    suspend fun getJobById(jobId: String): BackupJobEntity? = withContext(Dispatchers.IO) {
        backupDao.getJobById(jobId)
    }

    /**
     * 공유 Intent로 전달된 미디어 URI 목록을 임시 저장소에 무변환 복사하고,
     * SHA-256 해시 검사, EXIF/원본 검사, 썸네일/만료 판별, 중복 파일 검사를 순차 수행한다.
     */
    suspend fun ingestSharedUris(
        jobId: String,
        uris: List<Uri>
    ): IngestionSummary = withContext(Dispatchers.IO) {
        val job = backupDao.getJobById(jobId)
            ?: throw IllegalStateException("백업 작업을 찾을 수 없습니다: $jobId")

        var verifiedCount = 0
        var duplicateCount = 0
        var pendingDuplicateChoiceCount = 0
        var unavailableCount = 0
        var storageShortage = false

        backupDao.updateJobStatus(
            jobId = jobId,
            status = BackupJobStatus.PROCESSING,
            stepText = "전달받은 사진·동영상 ${uris.size}개의 원본 상태를 확인하고 있어요."
        )

        uris.forEachIndexed { index, uri ->
            val uriHash = Sha256Hasher.hashString(uri.toString())
            val nowMs = System.currentTimeMillis()

            when (val stageOutcome = stagingFileManager.stageSharedUri(jobId, uri, index)) {
                is StagingFileManager.StageOutcome.InsufficientStorage -> {
                    storageShortage = true
                    backupDao.insertMedia(
                        BackupMediaEntity(
                            jobId = jobId,
                            sourceUriHash = uriHash,
                            fileName = stageOutcome.originalFileName,
                            mimeType = "application/octet-stream",
                            isVideo = false,
                            fileSizeBytes = 0L,
                            sha256 = "",
                            receivedAtEpochMs = nowMs,
                            status = MediaStatus.FAILED,
                            destinationMode = job.mode,
                            failureReason = stageOutcome.reason,
                            updatedAtEpochMs = nowMs
                        )
                    )
                }

                is StagingFileManager.StageOutcome.Unavailable -> {
                    unavailableCount++
                    backupDao.insertMedia(
                        BackupMediaEntity(
                            jobId = jobId,
                            sourceUriHash = uriHash,
                            fileName = stageOutcome.originalFileName,
                            mimeType = stageOutcome.reportedMimeType ?: "application/octet-stream",
                            isVideo = stageOutcome.reportedMimeType?.startsWith("video/") == true,
                            fileSizeBytes = 0L,
                            sha256 = "",
                            receivedAtEpochMs = nowMs,
                            originalityNote = stageOutcome.reason,
                            status = MediaStatus.UNAVAILABLE,
                            destinationMode = job.mode,
                            failureReason = stageOutcome.reason,
                            updatedAtEpochMs = nowMs
                        )
                    )
                }

                is StagingFileManager.StageOutcome.Success -> {
                    val inspection = MediaIntegrityInspector.inspectStagedFile(
                        file = stageOutcome.stagedFile,
                        originalFileName = stageOutcome.originalFileName,
                        reportedMimeType = stageOutcome.reportedMimeType
                    )

                    if (inspection.verdict != MediaIntegrityInspector.VerificationVerdict.VALID_ORIGINAL_OR_SHARED) {
                        // 썸네일만 확보되었거나 만료·손상된 파일은 정상 원본 백업으로 절대 집계하지 않음
                        unavailableCount++
                        stagingFileManager.deleteVerifiedStagingFile(stageOutcome.stagedFile.absolutePath)
                        backupDao.insertMedia(
                            BackupMediaEntity(
                                jobId = jobId,
                                sourceUriHash = uriHash,
                                fileName = stageOutcome.originalFileName,
                                mimeType = inspection.detectedMimeType,
                                isVideo = inspection.isVideo,
                                fileSizeBytes = stageOutcome.fileSizeBytes,
                                sha256 = stageOutcome.sha256,
                                receivedAtEpochMs = nowMs,
                                exifMetadataJson = inspection.metadataJson,
                                isThumbnailSuspected = inspection.isThumbnailSuspected,
                                originalityNote = inspection.originalityNote,
                                stagingFilePath = null,
                                status = MediaStatus.UNAVAILABLE,
                                destinationMode = job.mode,
                                failureReason = inspection.failureExplanation,
                                updatedAtEpochMs = nowMs
                            )
                        )
                    } else {
                        // 1) 동일 백업 세션 내 중복 수신 검사
                        val sameJobExisting = backupDao.findMediaInSameJobBySha256(jobId, stageOutcome.sha256)
                        if (sameJobExisting != null) {
                            duplicateCount++
                            stagingFileManager.deleteVerifiedStagingFile(stageOutcome.stagedFile.absolutePath)
                            backupDao.insertMedia(
                                BackupMediaEntity(
                                    jobId = jobId,
                                    sourceUriHash = uriHash,
                                    fileName = stageOutcome.originalFileName,
                                    mimeType = inspection.detectedMimeType,
                                    isVideo = inspection.isVideo,
                                    fileSizeBytes = stageOutcome.fileSizeBytes,
                                    sha256 = stageOutcome.sha256,
                                    receivedAtEpochMs = nowMs,
                                    exifMetadataJson = inspection.metadataJson,
                                    originalityNote = "이번 백업에서 이미 선택된 동일 파일입니다.",
                                    stagingFilePath = null,
                                    status = MediaStatus.DUPLICATE,
                                    destinationMode = job.mode,
                                    remoteMediaItemId = sameJobExisting.remoteMediaItemId,
                                    isRegisteredInAlbum = true,
                                    verifiedSuccessAtEpochMs = nowMs,
                                    updatedAtEpochMs = nowMs
                                )
                            )
                        } else {
                            // 2) 이전 백업 이력과의 SHA-256 중복 검사
                            val previousBackup = backupDao.findPreviouslyBackedUpBySha256(
                                sha256 = stageOutcome.sha256,
                                mode = job.mode
                            )

                            if (previousBackup != null) {
                                when (job.duplicatePolicy) {
                                    DuplicatePolicy.SKIP_UPLOAD_KEEP_ALBUM_LINK -> {
                                        duplicateCount++
                                        // 중복 업로드는 제외하되, 클라우드 모드에서 이전 remoteMediaItemId가 있으면 새 앨범 연결 대기
                                        stagingFileManager.deleteVerifiedStagingFile(stageOutcome.stagedFile.absolutePath)
                                        backupDao.insertMedia(
                                            BackupMediaEntity(
                                                jobId = jobId,
                                                sourceUriHash = uriHash,
                                                fileName = stageOutcome.originalFileName,
                                                mimeType = inspection.detectedMimeType,
                                                isVideo = inspection.isVideo,
                                                fileSizeBytes = stageOutcome.fileSizeBytes,
                                                sha256 = stageOutcome.sha256,
                                                receivedAtEpochMs = nowMs,
                                                exifMetadataJson = inspection.metadataJson,
                                                originalityNote = "이전에 이미 백업된 동일 파일입니다 (재업로드 제외).",
                                                stagingFilePath = null,
                                                status = MediaStatus.DUPLICATE,
                                                destinationMode = job.mode,
                                                remoteMediaItemId = previousBackup.remoteMediaItemId,
                                                isRegisteredInAlbum = false,
                                                verifiedSuccessAtEpochMs = nowMs,
                                                updatedAtEpochMs = nowMs
                                            )
                                        )
                                    }

                                    DuplicatePolicy.REUPLOAD_ALL -> {
                                        verifiedCount++
                                        backupDao.insertMedia(
                                            BackupMediaEntity(
                                                jobId = jobId,
                                                sourceUriHash = uriHash,
                                                fileName = stageOutcome.originalFileName,
                                                mimeType = inspection.detectedMimeType,
                                                isVideo = inspection.isVideo,
                                                fileSizeBytes = stageOutcome.fileSizeBytes,
                                                sha256 = stageOutcome.sha256,
                                                receivedAtEpochMs = nowMs,
                                                exifMetadataJson = inspection.metadataJson,
                                                originalityNote = inspection.originalityNote,
                                                stagingFilePath = stageOutcome.stagedFile.absolutePath,
                                                status = MediaStatus.VERIFIED,
                                                destinationMode = job.mode,
                                                updatedAtEpochMs = nowMs
                                            )
                                        )
                                    }

                                    DuplicatePolicy.ASK_EVERY_TIME -> {
                                        pendingDuplicateChoiceCount++
                                        backupDao.insertMedia(
                                            BackupMediaEntity(
                                                jobId = jobId,
                                                sourceUriHash = uriHash,
                                                fileName = stageOutcome.originalFileName,
                                                mimeType = inspection.detectedMimeType,
                                                isVideo = inspection.isVideo,
                                                fileSizeBytes = stageOutcome.fileSizeBytes,
                                                sha256 = stageOutcome.sha256,
                                                receivedAtEpochMs = nowMs,
                                                exifMetadataJson = inspection.metadataJson,
                                                originalityNote = "이전 백업과 동일한 파일입니다. 중복 업로드 선택 대기 중입니다.",
                                                stagingFilePath = stageOutcome.stagedFile.absolutePath,
                                                status = MediaStatus.PENDING,
                                                destinationMode = job.mode,
                                                remoteMediaItemId = previousBackup.remoteMediaItemId,
                                                failureReason = DUPLICATE_CHOICE_MARKER,
                                                updatedAtEpochMs = nowMs
                                            )
                                        )
                                    }
                                }
                            } else {
                                verifiedCount++
                                backupDao.insertMedia(
                                    BackupMediaEntity(
                                        jobId = jobId,
                                        sourceUriHash = uriHash,
                                        fileName = stageOutcome.originalFileName,
                                        mimeType = inspection.detectedMimeType,
                                        isVideo = inspection.isVideo,
                                        fileSizeBytes = stageOutcome.fileSizeBytes,
                                        sha256 = stageOutcome.sha256,
                                        receivedAtEpochMs = nowMs,
                                        exifMetadataJson = inspection.metadataJson,
                                        originalityNote = inspection.originalityNote,
                                        stagingFilePath = stageOutcome.stagedFile.absolutePath,
                                        status = MediaStatus.VERIFIED,
                                        destinationMode = job.mode,
                                        updatedAtEpochMs = nowMs
                                    )
                                )
                            }
                        }
                    }
                }
            }
        }

        val refreshed = refreshJobCounters(jobId)
        if (storageShortage && refreshed != null) {
            backupDao.updateJob(
                refreshed.copy(
                    status = BackupJobStatus.QUOTA_EXCEEDED,
                    currentStepText = "휴대폰 저장 공간이 부족하여 백업을 잠시 멈추었어요.",
                    lastErrorMessage = "휴대폰 여유 공간을 확보한 뒤 '실패한 사진 다시 백업하기'를 눌러 주세요.",
                    updatedAtEpochMs = System.currentTimeMillis()
                )
            )
        }

        IngestionSummary(
            jobId = jobId,
            totalReceived = uris.size,
            verifiedReadyCount = verifiedCount,
            duplicateCount = duplicateCount,
            pendingDuplicateChoiceCount = pendingDuplicateChoiceCount,
            unavailableOrThumbnailCount = unavailableCount,
            storageShortageDetected = storageShortage
        )
    }

    /**
     * 사용자가 중복 파일 처리 팝업에서 '건너뛰기' 또는 '다시 백업하기'를 선택했을 때 반영한다.
     */
    suspend fun resolvePendingDuplicateDecisions(
        jobId: String,
        reuploadDuplicates: Boolean
    ) = withContext(Dispatchers.IO) {
        val items = backupDao.getMediaForJob(jobId)
            .filter { it.status == MediaStatus.PENDING && it.failureReason == DUPLICATE_CHOICE_MARKER }
        val nowMs = System.currentTimeMillis()

        items.forEach { item ->
            if (reuploadDuplicates) {
                backupDao.updateMedia(
                    item.copy(
                        status = MediaStatus.VERIFIED,
                        failureReason = null,
                        updatedAtEpochMs = nowMs
                    )
                )
            } else {
                stagingFileManager.deleteVerifiedStagingFile(item.stagingFilePath)
                backupDao.updateMedia(
                    item.copy(
                        status = MediaStatus.DUPLICATE,
                        stagingFilePath = null,
                        failureReason = null,
                        verifiedSuccessAtEpochMs = nowMs,
                        updatedAtEpochMs = nowMs
                    )
                )
            }
        }
        refreshJobCounters(jobId)
    }

    /**
     * 개별 미디어 테이블 집계를 기반으로 BackupJobEntity의 완료·중복·실패·용량 수치를 정확히 갱신한다.
     */
    suspend fun refreshJobCounters(jobId: String): BackupJobEntity? = withContext(Dispatchers.IO) {
        val current = backupDao.getJobById(jobId) ?: return@withContext null
        val photos = backupDao.countUploadedPhotos(jobId)
        val videos = backupDao.countUploadedVideos(jobId)
        val duplicates = backupDao.countByStatus(jobId, MediaStatus.DUPLICATE)
        val failed = backupDao.countByStatus(jobId, MediaStatus.FAILED)
        val unavailable = backupDao.countByStatus(jobId, MediaStatus.UNAVAILABLE)
        val totalBytes = backupDao.sumUploadedBytes(jobId)
        val allItems = backupDao.getMediaForJob(jobId)

        val updatedTotalCount = if (current.isTotalCountKnown) {
            maxOf(current.knownTotalCount, allItems.size)
        } else {
            0
        }

        val updated = current.copy(
            knownTotalCount = updatedTotalCount,
            photoUploadedCount = photos,
            videoUploadedCount = videos,
            duplicateCount = duplicates,
            failedCount = failed,
            unavailableCount = unavailable,
            totalBackedUpBytes = totalBytes,
            updatedAtEpochMs = System.currentTimeMillis()
        )
        backupDao.updateJob(updated)
        updated
    }

    suspend fun pauseJob(jobId: String, message: String = "백업을 잠시 멈추었어요. 언제든 이어서 진행할 수 있습니다.") =
        withContext(Dispatchers.IO) {
            backupDao.updateJobStatus(jobId, BackupJobStatus.PAUSED, message)
        }

    suspend fun resumeJobState(jobId: String) = withContext(Dispatchers.IO) {
        backupDao.updateJobStatus(jobId, BackupJobStatus.PROCESSING, "마지막 완료 지점부터 백업을 이어서 진행하고 있어요.")
    }

    suspend fun cancelJob(jobId: String) = withContext(Dispatchers.IO) {
        backupDao.updateJobStatus(jobId, BackupJobStatus.CANCELLED, "사용자가 백업을 중단했습니다.")
    }

    /**
     * 실패한 항목을 VERIFIED로 초기화하여 재시도할 수 있게 준비한다.
     */
    suspend fun prepareFailedItemsForRetry(jobId: String): Int = withContext(Dispatchers.IO) {
        val resetCount = backupDao.resetFailedItemsForRetry(jobId)
        if (resetCount > 0) {
            backupDao.updateJobStatus(
                jobId = jobId,
                status = BackupJobStatus.PROCESSING,
                stepText = "실패했던 사진·동영상 ${resetCount}개를 다시 백업하고 있어요."
            )
            refreshJobCounters(jobId)
        }
        resetCount
    }

    /**
     * 백업 성공이 검증된(UPLOADED / DUPLICATE) 항목에 한해서만 사용자 설정 정책에 따라 임시 파일을 삭제한다.
     * 실패(FAILED) 또는 진행 중(VERIFIED, UPLOADING)인 파일은 절대 삭제하지 않는다.
     */
    suspend fun cleanupVerifiedStagingFiles() = withContext(Dispatchers.IO) {
        val settings = settingsRepository.getCurrentSettings()
        val nowMs = System.currentTimeMillis()
        val cutoffMs = when (settings.tempCleanupPolicy) {
            TempFileCleanupPolicy.IMMEDIATE_AFTER_VERIFIED_SUCCESS -> nowMs
            TempFileCleanupPolicy.KEEP_FOR_24_HOURS -> nowMs - (24L * 60L * 60L * 1000L)
        }
        val eligible = backupDao.getVerifiedItemsEligibleForStagingCleanup(cutoffMs)
        eligible.forEach { item ->
            if (stagingFileManager.deleteVerifiedStagingFile(item.stagingFilePath)) {
                backupDao.clearStagingFilePath(item.id)
            }
        }
    }

    companion object {
        const val DUPLICATE_CHOICE_MARKER = "DUPLICATE_DECISION_NEEDED"
    }
}
