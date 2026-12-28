package com.seuapp.backup.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

enum class BackupStatus {
    PENDING,
    UPLOADING,
    UPLOADED,
    FAILED
}

@Entity(tableName = "backup_files")
data class BackupFileEntity(
    @PrimaryKey
    val uriString: String,
    val relativePath: String,
    val displayName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val lastModified: Long,
    val localMd5: String? = null,
    val driveFileId: String? = null,
    val uploadSessionUri: String? = null,
    val bytesUploaded: Long = 0L,
    val status: BackupStatus = BackupStatus.PENDING,
    val retryCount: Int = 0,
    val lastError: String? = null,
    val updatedAt: Long = System.currentTimeMillis()
)
