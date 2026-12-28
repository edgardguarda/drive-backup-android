package com.seuapp.backup.worker

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.seuapp.backup.MainActivity
import com.seuapp.backup.R
import com.seuapp.backup.data.local.BackupDao
import com.seuapp.backup.data.local.BackupDatabase
import com.seuapp.backup.data.local.BackupFileEntity
import com.seuapp.backup.data.local.BackupPrefs
import com.seuapp.backup.data.remote.DriveAuthException
import com.seuapp.backup.data.remote.DriveClient
import com.seuapp.backup.data.remote.DriveFolders
import com.seuapp.backup.data.remote.DriveQuotaException
import com.seuapp.backup.data.remote.GoogleTokenProvider
import com.seuapp.backup.data.remote.TransientDriveException
import com.seuapp.backup.data.remote.UploadSource
import com.seuapp.backup.domain.BackupPaths
import com.seuapp.backup.domain.FileBackup
import com.seuapp.backup.domain.FileScanner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.FileNotFoundException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class BackupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    private val prefs = BackupPrefs(applicationContext)
    private val notifications = applicationContext.getSystemService(NotificationManager::class.java)
    private var inForeground = false
    private val lastUpdate = AtomicLong(0)

    // O manual e o automático nunca rodam ao mesmo tempo
    override suspend fun doWork(): Result = running.withLock { run() }

    override suspend fun getForegroundInfo() = foregroundInfo(progressNotification("Preparando backup…", 0, 0))

    private suspend fun run(): Result {
        createChannels()
        enterForeground()

        val dao = BackupDatabase.getInstance(applicationContext).backupDao()
        dao.resetInterruptedUploads()
        val roots = prefs.getFolderUris()
        val unreadable = FileScanner(applicationContext, dao).scan(roots)
        val pending = dao.getPending()

        val transient = AtomicBoolean(false)
        val failed = AtomicInteger(0)
        try {
            if (pending.isNotEmpty()) uploadAll(pending, dao, transient, failed)
        } catch (e: DriveAuthException) {
            prefs.driveConnected = false
            return stopWith(e.message!!)
        } catch (e: DriveQuotaException) {
            return stopWith("${e.message}. Libere espaço e tente de novo.")
        } catch (e: TransientDriveException) {
            return retryOrGiveUp(e.message!!)
        }

        if (transient.get()) return retryOrGiveUp("Alguns arquivos não subiram por falha de conexão")
        if (unreadable.isNotEmpty()) {
            return stopWith("Não foi possível ler ${unreadable.size} pasta(s). Remova e adicione de novo.")
        }
        val failures = failed.get()
        prefs.recordRun(if (failures > 0) "$failures arquivo(s) não puderam ser enviados" else null)
        notifications.cancel(ALERT_ID)
        return Result.success()
    }

    private suspend fun uploadAll(
        pending: List<BackupFileEntity>,
        dao: BackupDao,
        transient: AtomicBoolean,
        failed: AtomicInteger
    ) {
        val client = DriveClient(GoogleTokenProvider(applicationContext))
        val backup = FileBackup(client, DriveFolders(client))
        val device = BackupPaths.deviceFolder(Build.MODEL, androidId())
        val next = AtomicInteger(0)
        val done = AtomicInteger(0)
        report(0, pending.size, null)

        // Poucos trabalhadores puxando da fila, em vez de uma tarefa por arquivo
        coroutineScope {
            repeat(MAX_CONCURRENT_UPLOADS) {
                launch {
                    while (true) {
                        val file = pending.getOrNull(next.getAndIncrement()) ?: break
                        report(done.get(), pending.size, file.displayName)
                        try {
                            uploadOne(file, device, backup, dao)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: DriveAuthException) {
                            throw e // para tudo: vale para todos os arquivos
                        } catch (e: DriveQuotaException) {
                            throw e
                        } catch (e: TransientDriveException) {
                            transient.set(true)
                            dao.markFailed(file.uriString, e.message!!, keepSession = true)
                        } catch (e: Exception) {
                            failed.incrementAndGet()
                            dao.markFailed(file.uriString, describe(e), keepSession = false)
                        }
                        report(done.incrementAndGet(), pending.size, file.displayName)
                    }
                }
            }
        }
    }

    private suspend fun uploadOne(file: BackupFileEntity, device: String, backup: FileBackup, dao: BackupDao) {
        val uri = Uri.parse(file.uriString)
        val source = UploadSource(file.displayName, file.mimeType, file.sizeBytes, file.lastModified) {
            applicationContext.contentResolver.openInputStream(uri) ?: throw FileNotFoundException(file.uriString)
        }
        // Uma pasta por aparelho; o nome do arquivo não faz parte do caminho
        val folder = file.relativePath.removeSuffix("/${file.displayName}").split('/')
        val remote = backup.backup(source, listOf(device) + folder, file.uploadSessionUri) { session, sent ->
            dao.updateProgress(file.uriString, sent, session)
        }
        dao.markUploaded(file.uriString, remote.id, remote.md5)
    }

    private fun describe(e: Exception) = when (e) {
        is FileNotFoundException -> "Arquivo não encontrado no celular"
        is SecurityException -> "Sem permissão para ler o arquivo"
        else -> e.message ?: "Erro desconhecido"
    }

    private fun retryOrGiveUp(problem: String): Result {
        if (runAttemptCount < MAX_ATTEMPTS) {
            prefs.recordRun("$problem. Vou tentar de novo automaticamente.")
            return Result.retry()
        }
        return stopWith(problem)
    }

    private fun stopWith(problem: String): Result {
        prefs.recordRun(problem)
        val notification = NotificationCompat.Builder(applicationContext, ALERT_CHANNEL)
            .setContentTitle("O backup precisa de atenção")
            .setContentText(problem)
            .setStyle(NotificationCompat.BigTextStyle().bigText(problem))
            .setSmallIcon(R.drawable.ic_notification)
            .setContentIntent(openApp())
            .setAutoCancel(true)
            .build()
        notifications.notify(ALERT_ID, notification)
        return Result.failure()
    }

    // ---------- Progresso e notificações ----------

    /**
     * Do Android 12 em diante o sistema pode recusar o serviço em primeiro plano se o app está fechado.
     * Nesse caso o backup segue no tempo normal do WorkManager e continua de onde parou na próxima vez.
     */
    private suspend fun enterForeground() {
        inForeground = try {
            setForeground(getForegroundInfo())
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
    }

    private suspend fun report(done: Int, total: Int, fileName: String?) {
        val now = System.currentTimeMillis()
        val last = lastUpdate.get()
        if (done in 1 until total && (now - last < 700 || !lastUpdate.compareAndSet(last, now))) return
        setProgress(workDataOf(KEY_DONE to done, KEY_TOTAL to total, KEY_FILE to fileName))
        if (inForeground) {
            notifications.notify(PROGRESS_ID, progressNotification(fileName ?: "Enviando arquivos…", done, total))
        }
    }

    private fun progressNotification(text: String, done: Int, total: Int): Notification =
        NotificationCompat.Builder(applicationContext, PROGRESS_CHANNEL)
            .setContentTitle(if (total > 0) "Fazendo backup: $done de $total" else "Fazendo backup")
            .setContentText(text)
            .setProgress(total, done, total == 0)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentIntent(openApp())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0, "Parar", stopBackup())
            .build()

    private fun foregroundInfo(notification: Notification) =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(PROGRESS_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(PROGRESS_ID, notification)
        }

    private fun createChannels() {
        notifications.createNotificationChannel(
            NotificationChannel(PROGRESS_CHANNEL, "Progresso do backup", NotificationManager.IMPORTANCE_LOW)
        )
        notifications.createNotificationChannel(
            NotificationChannel(ALERT_CHANNEL, "Problemas no backup", NotificationManager.IMPORTANCE_DEFAULT)
        )
    }

    private fun openApp() = PendingIntent.getActivity(
        applicationContext, 0, Intent(applicationContext, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
    )

    private fun stopBackup() = PendingIntent.getBroadcast(
        applicationContext, 0, Intent(applicationContext, StopReceiver::class.java), PendingIntent.FLAG_IMMUTABLE
    )

    // Só diferencia dois aparelhos do mesmo modelo no nome da pasta
    @SuppressLint("HardwareIds")
    private fun androidId(): String? =
        Settings.Secure.getString(applicationContext.contentResolver, Settings.Secure.ANDROID_ID)

    companion object {
        const val KEY_DONE = "done"
        const val KEY_TOTAL = "total"
        const val KEY_FILE = "file"
        private const val PROGRESS_CHANNEL = "backup_sync_channel"
        private const val ALERT_CHANNEL = "backup_alerts"
        private const val PROGRESS_ID = 1001
        private const val ALERT_ID = 1002
        private const val MAX_CONCURRENT_UPLOADS = 3
        private const val MAX_ATTEMPTS = 5
        private val running = Mutex()
    }
}
