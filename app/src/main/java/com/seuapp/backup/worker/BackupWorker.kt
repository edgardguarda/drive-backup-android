package com.seuapp.backup.worker

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.seuapp.backup.data.local.BackupDatabase
import com.seuapp.backup.data.local.BackupPrefs
import com.seuapp.backup.data.remote.DriveAuthManager
import com.seuapp.backup.data.remote.DriveUploader
import com.seuapp.backup.data.remote.TransientUploadException
import com.seuapp.backup.domain.FileScanner
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

class BackupWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    companion object {
        private const val CHANNEL_ID = "backup_sync_channel"
        private const val NOTIFICATION_ID = 1001
        private const val MAX_CONCURRENT_UPLOADS = 3
    }

    override suspend fun doWork(): Result {
        setForeground(createForegroundInfo("Preparando backup..."))

        val prefs = BackupPrefs(applicationContext)
        val dao = BackupDatabase.getInstance(applicationContext).backupDao()
        dao.resetInterruptedUploads()

        val rootUris = prefs.getFolderUris()
        if (rootUris.isNotEmpty()) {
            FileScanner(applicationContext, dao).scanTrees(rootUris)
        }

        val pending = dao.getPendingBatch()
        if (pending.isEmpty()) return Result.success()

        val authResult = try {
            DriveAuthManager.authorize(applicationContext)
        } catch (e: Exception) {
            return Result.retry()
        }

        val accessToken = authResult.accessToken
            ?: return Result.failure()

        val uploader = DriveUploader(applicationContext.contentResolver, dao)
        val folderId = try {
            prefs.getDriveFolderId() ?: uploader.getOrCreateBackupFolder(accessToken).also {
                prefs.setDriveFolderId(it)
            }
        } catch (e: TransientUploadException) {
            return Result.retry()
        } catch (e: Exception) {
            return Result.failure()
        }

        val semaphore = Semaphore(MAX_CONCURRENT_UPLOADS)
        var hasTransientError = false

        coroutineScope {
            pending.mapIndexed { index, file ->
                async {
                    semaphore.withPermit {
                        setForeground(
                            createForegroundInfo("Enviando ${index + 1}/${pending.size}: ${file.displayName}")
                        )
                        try {
                            uploader.uploadFile(file, accessToken, folderId)
                        } catch (e: TransientUploadException) {
                            hasTransientError = true
                            dao.markFailed(file.uriString, e.message ?: "Erro temporário")
                        } catch (e: Exception) {
                            dao.markFailed(file.uriString, e.message ?: "Erro permanente")
                        }
                    }
                }
            }.awaitAll()
        }

        return if (hasTransientError) Result.retry() else Result.success()
    }

    private fun createForegroundInfo(text: String): ForegroundInfo {
        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Backup Google Drive",
            NotificationManager.IMPORTANCE_LOW
        )
        manager.createNotificationChannel(channel)

        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setContentTitle("Backup em andamento")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setOngoing(true)
            .build()

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }
}
