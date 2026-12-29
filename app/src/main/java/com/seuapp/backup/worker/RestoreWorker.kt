package com.seuapp.backup.worker

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.seuapp.backup.MainActivity
import com.seuapp.backup.R
import com.seuapp.backup.data.remote.DriveAuthException
import com.seuapp.backup.data.remote.DriveClient
import com.seuapp.backup.data.remote.GoogleTokenProvider
import com.seuapp.backup.data.remote.RemoteFile
import com.seuapp.backup.data.remote.TransientDriveException
import com.seuapp.backup.domain.FileRestore
import com.seuapp.backup.domain.RestorePaths
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

sealed interface RestoreActivity {
    data object Idle : RestoreActivity
    data class Running(val done: Int, val total: Int, val bytesDone: Long, val bytesTotal: Long) : RestoreActivity
    data class Finished(val message: String, val ok: Boolean) : RestoreActivity
}

/** Traz arquivos ou pastas do Drive para Download/GGdrive. */
class RestoreWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private val notifications = applicationContext.getSystemService(NotificationManager::class.java)
    private val done = AtomicInteger(0)
    private val bytes = AtomicLong(0)

    override suspend fun getForegroundInfo(): ForegroundInfo {
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, "Restauração", NotificationManager.IMPORTANCE_LOW)
        )
        val notification = notification(0, 0)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else ForegroundInfo(NOTIFICATION_ID, notification)
    }

    override suspend fun doWork(): Result {
        val foreground = try {
            setForeground(getForegroundInfo())
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
        val item = RemoteFile(
            id = inputData.getString(KEY_ID) ?: return finish("Nada para restaurar.", false),
            name = inputData.getString(KEY_NAME).orEmpty(),
            md5 = inputData.getString(KEY_MD5),
            isFolder = inputData.getBoolean(KEY_IS_FOLDER, false),
            size = inputData.getLong(KEY_SIZE, 0),
            modifiedAt = inputData.getLong(KEY_MODIFIED, 0)
        )
        val parents = inputData.getStringArray(KEY_PATH).orEmpty().toList()
        @Suppress("DEPRECATION")
        val base = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), RestorePaths.FOLDER)
        val client = DriveClient(GoogleTokenProvider(applicationContext))
        val restore = FileRestore(client, base)

        return try {
            val files = restore.plan(item, parents)
            val total = files.sumOf { it.file.size }
            if (total > base.usableSpaceOnDisk()) return finish("Não há espaço suficiente no celular.", false)
            val failures = downloadAll(files, total, restore, foreground)
            when {
                files.isEmpty() -> finish("Essa pasta está vazia.", false)
                failures == 0 -> finish((if (files.size == 1) "1 arquivo voltou" else "${files.size} arquivos voltaram") + " para Download/GGdrive.", true)
                else -> finish("${files.size - failures} de ${files.size} arquivos voltaram. Restaure de novo para completar.", false)
            }
        } catch (e: DriveAuthException) {
            finish(e.message!!, false)
        } catch (e: TransientDriveException) {
            if (runAttemptCount < 5) Result.retry() else finish(e.message!!, false)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            finish("Não foi possível restaurar: ${e.message}", false)
        }
    }

    private suspend fun downloadAll(
        files: List<FileRestore.Item>, total: Long, restore: FileRestore, foreground: Boolean
    ): Int {
        val queue = ConcurrentLinkedQueue(files)
        val failures = AtomicInteger(0)
        val saved = ConcurrentLinkedQueue<String>()
        coroutineScope {
            val reporter = launch {
                while (true) {
                    setProgress(
                        workDataOf(
                            KEY_DONE to done.get(), KEY_TOTAL to files.size,
                            KEY_BYTES to bytes.get().coerceAtMost(total), KEY_BYTES_TOTAL to total
                        )
                    )
                    if (foreground) notifications.notify(NOTIFICATION_ID, notification(done.get(), files.size))
                    delay(1_000)
                }
            }
            List(4) {
                launch {
                    while (true) {
                        val item = queue.poll() ?: break
                        try {
                            saved += restore.download(item) { bytes.addAndGet(it) }.path
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: DriveAuthException) {
                            throw e
                        } catch (e: Exception) {
                            failures.incrementAndGet()
                        }
                        done.incrementAndGet()
                    }
                }
            }.joinAll()
            reporter.cancel()
        }
        // Faz as fotos aparecerem na galeria
        saved.chunked(200).forEach { MediaScannerConnection.scanFile(applicationContext, it.toTypedArray(), null, null) }
        return failures.get()
    }

    private fun File.usableSpaceOnDisk(): Long = apply { mkdirs() }.usableSpace

    private fun finish(message: String, ok: Boolean): Result {
        notifications.notify(
            DONE_ID,
            base(if (ok) "Arquivos restaurados" else "A restauração precisa de atenção").setContentText(message)
                .setStyle(NotificationCompat.BigTextStyle().bigText(message)).setAutoCancel(true).build()
        )
        return Result.success(workDataOf(KEY_MESSAGE to message, KEY_OK to ok))
    }

    private fun notification(done: Int, total: Int): Notification =
        base("Trazendo arquivos do Drive")
            .setContentText(if (total == 0) "Preparando…" else "$done de $total")
            .setProgress(total, done, total == 0)
            .setOngoing(true).setOnlyAlertOnce(true)
            .addAction(0, "Parar", WorkManager.getInstance(applicationContext).createCancelPendingIntent(id))
            .build()

    private fun base(title: String) = NotificationCompat.Builder(applicationContext, CHANNEL)
        .setContentTitle(title)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentIntent(
            PendingIntent.getActivity(
                applicationContext, 0, Intent(applicationContext, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
            )
        )

    companion object {
        private const val WORK = "gdrive_restore"
        private const val CHANNEL = "restore_channel"
        private const val NOTIFICATION_ID = 1003
        private const val DONE_ID = 1004
        private const val KEY_ID = "id"
        private const val KEY_NAME = "name"
        private const val KEY_MD5 = "md5"
        private const val KEY_SIZE = "size"
        private const val KEY_MODIFIED = "modified"
        private const val KEY_IS_FOLDER = "folder"
        private const val KEY_PATH = "path"
        private const val KEY_DONE = "done"
        private const val KEY_TOTAL = "total"
        private const val KEY_BYTES = "bytes"
        private const val KEY_BYTES_TOTAL = "bytes_total"
        private const val KEY_MESSAGE = "message"
        private const val KEY_OK = "ok"

        /** [path] são as pastas acima do item, para recriar a mesma estrutura no celular. */
        fun start(context: Context, item: RemoteFile, path: List<String>) {
            val request = OneTimeWorkRequestBuilder<RestoreWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setInputData(
                    workDataOf(
                        KEY_ID to item.id, KEY_NAME to item.name, KEY_MD5 to item.md5, KEY_IS_FOLDER to item.isFolder,
                        KEY_SIZE to item.size, KEY_MODIFIED to item.modifiedAt, KEY_PATH to path.toTypedArray()
                    )
                ).build()
            WorkManager.getInstance(context).enqueueUniqueWork(WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }

        fun stop(context: Context) = WorkManager.getInstance(context).cancelUniqueWork(WORK)

        fun observe(context: Context): Flow<RestoreActivity> =
            WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(WORK).map { infos ->
                val active = infos.firstOrNull { it.state == WorkInfo.State.RUNNING }
                    ?: infos.firstOrNull { it.state == WorkInfo.State.ENQUEUED }
                val last = infos.lastOrNull { it.state == WorkInfo.State.SUCCEEDED }
                when {
                    active != null -> with(active.progress) {
                        RestoreActivity.Running(getInt(KEY_DONE, 0), getInt(KEY_TOTAL, 0), getLong(KEY_BYTES, 0), getLong(KEY_BYTES_TOTAL, 0))
                    }
                    last?.outputData?.getString(KEY_MESSAGE) != null ->
                        RestoreActivity.Finished(last.outputData.getString(KEY_MESSAGE)!!, last.outputData.getBoolean(KEY_OK, false))
                    else -> RestoreActivity.Idle
                }
            }
    }
}
