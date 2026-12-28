package com.seuapp.backup.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

data class BackupStats(
    val pending: Int = 0,
    val uploading: Int = 0,
    val uploaded: Int = 0,
    val failed: Int = 0
)

@Dao
interface BackupDao {

    @Query("SELECT * FROM backup_files WHERE uriString = :uriString LIMIT 1")
    suspend fun getByUri(uriString: String): BackupFileEntity?

    @Query(
        "SELECT * FROM backup_files " +
            "WHERE status IN ('PENDING', 'FAILED', 'UPLOADING') " +
            "ORDER BY sizeBytes ASC, updatedAt ASC"
    )
    suspend fun getPendingBatch(): List<BackupFileEntity>

    @Query("SELECT * FROM backup_files ORDER BY updatedAt DESC LIMIT 50")
    fun observeRecentFiles(): Flow<List<BackupFileEntity>>

    @Query(
        "SELECT " +
            "SUM(CASE WHEN status = 'PENDING' THEN 1 ELSE 0 END) AS pending, " +
            "SUM(CASE WHEN status = 'UPLOADING' THEN 1 ELSE 0 END) AS uploading, " +
            "SUM(CASE WHEN status = 'UPLOADED' THEN 1 ELSE 0 END) AS uploaded, " +
            "SUM(CASE WHEN status = 'FAILED' THEN 1 ELSE 0 END) AS failed " +
            "FROM backup_files"
    )
    fun observeStats(): Flow<BackupStats?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: BackupFileEntity)

    @Query(
        "UPDATE backup_files " +
            "SET status = :status, bytesUploaded = :bytesUploaded, " +
            "uploadSessionUri = :sessionUri, lastError = :error, updatedAt = :updatedAt " +
            "WHERE uriString = :uriString"
    )
    suspend fun updateProgress(
        uriString: String,
        status: BackupStatus,
        bytesUploaded: Long,
        sessionUri: String?,
        error: String? = null,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query(
        "UPDATE backup_files " +
            "SET status = 'UPLOADED', driveFileId = :driveFileId, localMd5 = :md5, " +
            "uploadSessionUri = NULL, bytesUploaded = sizeBytes, lastError = NULL, " +
            "retryCount = 0, updatedAt = :updatedAt " +
            "WHERE uriString = :uriString"
    )
    suspend fun markUploaded(
        uriString: String,
        driveFileId: String,
        md5: String,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query(
        "UPDATE backup_files " +
            "SET status = 'FAILED', retryCount = retryCount + 1, " +
            "lastError = :error, updatedAt = :updatedAt " +
            "WHERE uriString = :uriString"
    )
    suspend fun markFailed(
        uriString: String,
        error: String,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query("UPDATE backup_files SET status = 'PENDING', lastError = NULL WHERE status = 'FAILED'")
    suspend fun resetFailed()

    @Query("UPDATE backup_files SET status = 'PENDING' WHERE status = 'UPLOADING'")
    suspend fun resetInterruptedUploads()
}
