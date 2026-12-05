package com.kakaomediabackup.database

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.TypeConverter
import com.kakaomediabackup.data.BackupJobStatus
import com.kakaomediabackup.data.BackupMode
import com.kakaomediabackup.data.DuplicatePolicy
import com.kakaomediabackup.data.MediaStatus

/**
 * 백업 작업(세션) 엔티티.
 * 앱이 강제 종료되거나 재부팅되어도 동일한 jobId와 Google 포토 albumId / 로컬 폴더 경로를 유지하여 재개한다.
 */
@Entity(tableName = "backup_jobs")
data class BackupJobEntity(
    @PrimaryKey
    val jobId: String,
    val mode: BackupMode,
    val status: BackupJobStatus,
    val timestampKey: String,           // yyyy-MM-dd_HH-mm-ss
    val albumTitle: String,             // 카카오톡 백업_yyyy-MM-dd_HH-mm-ss
    val remoteAlbumId: String? = null,  // Google Photos API로 생성된 앨범 ID
    val localRelativePath: String,      // Pictures/KakaoMediaBackup/yyyy-MM-dd_HH-mm-ss/
    val duplicatePolicy: DuplicatePolicy = DuplicatePolicy.SKIP_UPLOAD_KEEP_ALBUM_LINK,
    val isTotalCountKnown: Boolean = false, // 전체 개수를 확실히 알 수 없으면 가짜 진행률 표시 금지
    val knownTotalCount: Int = 0,
    val photoUploadedCount: Int = 0,
    val videoUploadedCount: Int = 0,
    val duplicateCount: Int = 0,
    val failedCount: Int = 0,
    val unavailableCount: Int = 0,
    val totalBackedUpBytes: Long = 0L,
    val currentStepText: String = "백업을 준비하고 있어요.",
    val lastErrorMessage: String? = null,
    val createdAtEpochMs: Long = System.currentTimeMillis(),
    val updatedAtEpochMs: Long = System.currentTimeMillis(),
    val completedAtEpochMs: Long? = null
) {
    val totalUploadedCount: Int
        get() = photoUploadedCount + videoUploadedCount

    val totalIssueCount: Int
        get() = failedCount + unavailableCount
}

/**
 * 개별 미디어 파일 백업 상태 엔티티.
 * SHA-256 해시 인덱스를 통해 빠른 중복 검사를 수행하고, Resumable Upload 세션 URL과 오프셋을 영구 보존한다.
 */
@Entity(
    tableName = "backup_media_items",
    foreignKeys = [
        ForeignKey(
            entity = BackupJobEntity::class,
            parentColumns = ["jobId"],
            childColumns = ["jobId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["jobId"]),
        Index(value = ["sha256"]),
        Index(value = ["status"])
    ]
)
data class BackupMediaEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val jobId: String,
    val sourceUriHash: String,
    val fileName: String,
    val mimeType: String,
    val isVideo: Boolean,
    val fileSizeBytes: Long,
    val sha256: String,
    val receivedAtEpochMs: Long,
    val exifMetadataJson: String? = null,
    val isThumbnailSuspected: Boolean = false,
    val originalityNote: String = "",
    val stagingFilePath: String? = null,
    val status: MediaStatus = MediaStatus.RECEIVED,
    val destinationMode: BackupMode,
    // Google Photos Resumable Upload 상태 보존 필드
    val resumableUploadUrl: String? = null,
    val chunkGranularity: Int = 262144,
    val uploadedByteOffset: Long = 0L,
    // API 업로드 토큰 확보(1단계)와 실제 미디어 생성 성공(2단계)을 명확히 구분하여 기록
    val uploadToken: String? = null,
    val remoteMediaItemId: String? = null,
    val isRegisteredInAlbum: Boolean = false,
    // 로컬 MediaStore 저장 결과 URI
    val localSavedUriString: String? = null,
    val retryCount: Int = 0,
    val failureReason: String? = null,
    val verifiedSuccessAtEpochMs: Long? = null,
    val updatedAtEpochMs: Long = System.currentTimeMillis()
)

class BackupTypeConverters {
    @TypeConverter
    fun fromBackupMode(value: BackupMode): String = value.name

    @TypeConverter
    fun toBackupMode(value: String): BackupMode = BackupMode.valueOf(value)

    @TypeConverter
    fun fromJobStatus(value: BackupJobStatus): String = value.name

    @TypeConverter
    fun toJobStatus(value: String): BackupJobStatus = BackupJobStatus.valueOf(value)

    @TypeConverter
    fun fromDuplicatePolicy(value: DuplicatePolicy): String = value.name

    @TypeConverter
    fun toDuplicatePolicy(value: String): DuplicatePolicy = DuplicatePolicy.valueOf(value)

    @TypeConverter
    fun fromMediaStatus(value: MediaStatus): String = value.name

    @TypeConverter
    fun toMediaStatus(value: String): MediaStatus = MediaStatus.valueOf(value)
}
