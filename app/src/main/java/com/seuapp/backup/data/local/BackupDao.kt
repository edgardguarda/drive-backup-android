package com.seuapp.backup.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

data class BackupStats(
    val pending: Int = 0,
    val pendingBytes: Long = 0,
    val uploaded: Int = 0,
    val uploadedBytes: Long = 0,
    val failed: Int = 0,
    val failedBytes: Long = 0
)

enum class FileFilter(val label: String) { ALL("Todos"), SAVED("Guardados"), QUEUE("Na fila"), FAILED("Com erro") }

/** Arquivo confirmado pelo Drive, à espera de ser anotado no banco. */
data class Sent(val uriString: String, val driveFileId: String, val md5: String?)

@Dao
interface BackupDao {

    // substr em vez de LIKE: os URIs têm '%', que o LIKE trataria como curinga
    @Query("SELECT * FROM backup_files WHERE substr(uriString, 1, length(:prefix)) = :prefix")
    suspend fun getUnder(prefix: String): List<BackupFileEntity>

    @Query("SELECT * FROM backup_files WHERE status != 'UPLOADED'")
    suspend fun getPending(): List<BackupFileEntity>

    /** [group] é o nome de um [FileFilter]; [text] procura no nome do arquivo. */
    @Query(
        "SELECT * FROM backup_files WHERE " +
            "(:group = 'ALL' OR (:group = 'SAVED' AND status = 'UPLOADED') " +
            "OR (:group = 'QUEUE' AND status IN ('PENDING', 'UPLOADING')) OR (:group = 'FAILED' AND status = 'FAILED')) " +
            "AND (:text = '' OR instr(lower(displayName), lower(:text)) > 0) ORDER BY updatedAt DESC LIMIT 200"
    )
    fun observeFiles(group: String, text: String): Flow<List<BackupFileEntity>>

    /** Volta tudo para a fila. O que já está igual no Drive é reconhecido e não sobe de novo. */
    @Query("UPDATE backup_files SET status = 'PENDING', uploadSessionUri = NULL")
    suspend fun requeueAll()

    @Query(
        "SELECT " +
            "COALESCE(SUM(status IN ('PENDING', 'UPLOADING')), 0) AS pending, " +
            "COALESCE(SUM(CASE WHEN status IN ('PENDING', 'UPLOADING') THEN sizeBytes ELSE 0 END), 0) AS pendingBytes, " +
            "COALESCE(SUM(status = 'UPLOADED'), 0) AS uploaded, " +
            "COALESCE(SUM(CASE WHEN status = 'UPLOADED' THEN sizeBytes ELSE 0 END), 0) AS uploadedBytes, " +
            "COALESCE(SUM(status = 'FAILED'), 0) AS failed, " +
            "COALESCE(SUM(CASE WHEN status = 'FAILED' THEN sizeBytes ELSE 0 END), 0) AS failedBytes " +
            "FROM backup_files"
    )
    fun observeStats(): Flow<BackupStats>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<BackupFileEntity>)

    @Query("DELETE FROM backup_files WHERE uriString IN (:uris)")
    suspend fun deleteAll(uris: List<String>)

    @Query("DELETE FROM backup_files WHERE substr(uriString, 1, length(:prefix)) = :prefix")
    suspend fun deleteUnder(prefix: String)

    @Query(
        "UPDATE backup_files SET status = 'UPLOADING', uploadSessionUri = :sessionUri, " +
            "lastError = NULL, updatedAt = :updatedAt WHERE uriString = :uriString"
    )
    suspend fun saveSession(
        uriString: String,
        sessionUri: String,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query(
        "UPDATE backup_files SET status = 'UPLOADED', driveFileId = :driveFileId, localMd5 = :md5, " +
            "uploadSessionUri = NULL, bytesUploaded = sizeBytes, lastError = NULL, retryCount = 0, " +
            "updatedAt = :updatedAt WHERE uriString = :uriString"
    )
    suspend fun markUploaded(
        uriString: String,
        driveFileId: String,
        md5: String?,
        updatedAt: Long = System.currentTimeMillis()
    )

    /** Grava muitos de uma vez: uma gravação por arquivo atrasaria o envio e a tela. */
    @Transaction
    suspend fun markAllUploaded(files: List<Sent>) = files.forEach { markUploaded(it.uriString, it.driveFileId, it.md5) }

    @Query(
        "UPDATE backup_files SET status = 'FAILED', retryCount = retryCount + 1, lastError = :error, " +
            "uploadSessionUri = CASE WHEN :keepSession THEN uploadSessionUri ELSE NULL END, " +
            "updatedAt = :updatedAt WHERE uriString = :uriString"
    )
    suspend fun markFailed(
        uriString: String,
        error: String,
        keepSession: Boolean,
        updatedAt: Long = System.currentTimeMillis()
    )

    @Query("UPDATE backup_files SET status = 'PENDING' WHERE status = 'UPLOADING'")
    suspend fun resetInterruptedUploads()
}
