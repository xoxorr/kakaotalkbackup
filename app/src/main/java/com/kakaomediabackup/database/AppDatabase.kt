package com.kakaomediabackup.database

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.Update
import com.kakaomediabackup.data.BackupJobStatus
import com.kakaomediabackup.data.BackupMode
import com.kakaomediabackup.data.MediaStatus
import kotlinx.coroutines.flow.Flow

@Dao
interface BackupDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertJob(job: BackupJobEntity)

    @Update
    suspend fun updateJob(job: BackupJobEntity)

    @Query("SELECT * FROM backup_jobs WHERE jobId = :jobId LIMIT 1")
    suspend fun getJobById(jobId: String): BackupJobEntity?

    @Query("SELECT * FROM backup_jobs WHERE jobId = :jobId LIMIT 1")
    fun observeJobById(jobId: String): Flow<BackupJobEntity?>

    @Query("SELECT * FROM backup_jobs ORDER BY createdAtEpochMs DESC LIMIT 1")
    fun observeLatestJob(): Flow<BackupJobEntity?>

    @Query("SELECT * FROM backup_jobs ORDER BY createdAtEpochMs DESC")
    fun observeAllJobs(): Flow<List<BackupJobEntity>>

    @Query(
        """
        SELECT * FROM backup_jobs
        WHERE status IN ('COLLECTING', 'PROCESSING', 'PAUSED', 'AUTH_REQUIRED', 'QUOTA_EXCEEDED')
        ORDER BY updatedAtEpochMs DESC
        LIMIT 1
        """
    )
    suspend fun getActiveResumableJob(): BackupJobEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMedia(media: BackupMediaEntity): Long

    @Update
    suspend fun updateMedia(media: BackupMediaEntity)

    @Query("SELECT * FROM backup_media_items WHERE id = :id LIMIT 1")
    suspend fun getMediaById(id: Long): BackupMediaEntity?

    @Query("SELECT * FROM backup_media_items WHERE jobId = :jobId ORDER BY id ASC")
    suspend fun getMediaForJob(jobId: String): List<BackupMediaEntity>

    @Query("SELECT * FROM backup_media_items WHERE jobId = :jobId ORDER BY id ASC")
    fun observeMediaForJob(jobId: String): Flow<List<BackupMediaEntity>>

    /**
     * 동일 작업(jobId) 안에서 같은 SHA-256 파일이 이미 수신되었는지 검사한다.
     */
    @Query(
        """
        SELECT * FROM backup_media_items
        WHERE jobId = :jobId AND sha256 = :sha256 AND sha256 != ''
        LIMIT 1
        """
    )
    suspend fun findMediaInSameJobBySha256(jobId: String, sha256: String): BackupMediaEntity?

    /**
     * 과거 완료된 백업에서 동일한 SHA-256 해시로 정상 백업(UPLOADED)된 항목을 조회한다.
     * 같은 백업 모드(클라우드 vs 로컬)에서 백업된 이력을 우선 확인한다.
     */
    @Query(
        """
        SELECT * FROM backup_media_items
        WHERE sha256 = :sha256
          AND sha256 != ''
          AND status = 'UPLOADED'
          AND destinationMode = :mode
        ORDER BY verifiedSuccessAtEpochMs DESC
        LIMIT 1
        """
    )
    suspend fun findPreviouslyBackedUpBySha256(
        sha256: String,
        mode: BackupMode
    ): BackupMediaEntity?

    /**
     * 업로드를 수행하거나 재개해야 할 항목 목록을 조회한다 (VERIFIED, UPLOADING, 또는 재시도 대상 FAILED).
     */
    @Query(
        """
        SELECT * FROM backup_media_items
        WHERE jobId = :jobId
          AND status IN ('VERIFIED', 'UPLOADING')
        ORDER BY id ASC
        """
    )
    suspend fun getPendingUploadMediaForJob(jobId: String): List<BackupMediaEntity>

    /**
     * 실패한 항목을 다시 백업하기 위해 VERIFIED 상태로 되돌린다 (임시 파일이 남아있는 항목 대상).
     */
    @Query(
        """
        UPDATE backup_media_items
        SET status = 'VERIFIED',
            failureReason = NULL,
            retryCount = 0,
            updatedAtEpochMs = :nowMs
        WHERE jobId = :jobId
          AND status = 'FAILED'
          AND stagingFilePath IS NOT NULL
        """
    )
    suspend fun resetFailedItemsForRetry(jobId: String, nowMs: Long = System.currentTimeMillis()): Int

    /**
     * 보존 기한이 지난 검증 완료 임시 파일 목록 조회 (백업 성공 검증 완료 항목만 대상).
     */
    @Query(
        """
        SELECT * FROM backup_media_items
        WHERE status IN ('UPLOADED', 'DUPLICATE')
          AND verifiedSuccessAtEpochMs IS NOT NULL
          AND verifiedSuccessAtEpochMs <= :cutoffEpochMs
          AND stagingFilePath IS NOT NULL
        """
    )
    suspend fun getVerifiedItemsEligibleForStagingCleanup(cutoffEpochMs: Long): List<BackupMediaEntity>

    @Query("UPDATE backup_media_items SET stagingFilePath = NULL WHERE id = :id")
    suspend fun clearStagingFilePath(id: Long)

    @Query("SELECT COUNT(*) FROM backup_media_items WHERE jobId = :jobId AND status = :status")
    suspend fun countByStatus(jobId: String, status: MediaStatus): Int

    @Query("SELECT COUNT(*) FROM backup_media_items WHERE jobId = :jobId AND status = 'UPLOADED' AND isVideo = 0")
    suspend fun countUploadedPhotos(jobId: String): Int

    @Query("SELECT COUNT(*) FROM backup_media_items WHERE jobId = :jobId AND status = 'UPLOADED' AND isVideo = 1")
    suspend fun countUploadedVideos(jobId: String): Int

    @Query("SELECT COALESCE(SUM(fileSizeBytes), 0) FROM backup_media_items WHERE jobId = :jobId AND status = 'UPLOADED'")
    suspend fun sumUploadedBytes(jobId: String): Long

    @Query("UPDATE backup_jobs SET status = :status, currentStepText = :stepText, updatedAtEpochMs = :nowMs WHERE jobId = :jobId")
    suspend fun updateJobStatus(
        jobId: String,
        status: BackupJobStatus,
        stepText: String,
        nowMs: Long = System.currentTimeMillis()
    )
}

@Database(
    entities = [BackupJobEntity::class, BackupMediaEntity::class],
    version = 1,
    exportSchema = true
)
@TypeConverters(BackupTypeConverters::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun backupDao(): BackupDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        fun getInstance(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "kakao_media_backup.db"
                )
                    .fallbackToDestructiveMigrationOnDowngrade(dropAllTables = true)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
