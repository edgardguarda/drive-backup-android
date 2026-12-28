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
import android.text.format.Formatter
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
import com.seuapp.backup.domain.BackupRoots
import com.seuapp.backup.domain.FileBackup
import com.seuapp.backup.domain.FileScanner
import com.seuapp.backup.domain.StorageAccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

class BackupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    private val prefs = BackupPrefs(applicationContext)
    private val notifications = applicationContext.getSystemService(NotificationManager::class.java)
    private var inForeground = false

    // O manual e o automático nunca rodam ao mesmo tempo
    override suspend fun doWork(): Result = running.withLock { run() }

    override suspend fun getForegroundInfo() = foregroundInfo(progressNotification("Procurando arquivos novos…", null))

    private suspend fun run(): Result {
        val roots = prefs.getFolderUris()
        if (roots.isEmpty() || !prefs.driveConnected) return Result.success() // nada a fazer até o usuário configurar
        createChannels()
        enterForeground()

        val dao = BackupDatabase.getInstance(applicationContext).backupDao()
        dao.resetInterruptedUploads()
        val unreadable = FileScanner(applicationContext, dao).scan(roots)
        val pending = dao.getPending()

        val transient = AtomicReference<String?>(null)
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

        transient.get()?.let { return retryOrGiveUp(it) }
        if (unreadable.isNotEmpty()) {
            val lostAccess = unreadable.any { BackupRoots.isFile(it) } && !StorageAccess.granted(applicationContext)
            return stopWith(
                if (lostAccess) "Libere o acesso aos arquivos para o backup continuar."
                else "Não foi possível ler: ${unreadable.joinToString { BackupRoots.label(it) }}. Remova e adicione de novo."
            )
        }
        val failures = failed.get()
        prefs.recordRun(if (failures > 0) "$failures arquivo(s) não puderam ser enviados" else null)
        notifications.cancel(ALERT_ID)
        return Result.success()
    }

    private suspend fun uploadAll(
        pending: List<BackupFileEntity>,
        dao: BackupDao,
        transient: AtomicReference<String?>,
        failed: AtomicInteger
    ) {
        val client = DriveClient(GoogleTokenProvider(applicationContext))
        val backup = FileBackup(client, DriveFolders(client))
        val device = BackupPaths.deviceFolder(Build.MODEL, androidId())
        val next = AtomicInteger(0)
        val progress = Progress(pending.size, pending.sumOf { it.sizeBytes })

        coroutineScope {
            val reporter = launch {
                while (true) {
                    report(progress)
                    delay(1_000)
                }
            }
            // Poucos trabalhadores puxando da fila, em vez de uma tarefa por arquivo
            val workers = List(MAX_CONCURRENT_UPLOADS) {
                launch {
                    while (true) {
                        val file = pending.getOrNull(next.getAndIncrement()) ?: break
                        progress.fileName = file.displayName
                        try {
                            uploadOne(file, device, backup, dao, progress)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: DriveAuthException) {
                            throw e // para tudo: vale para todos os arquivos
                        } catch (e: DriveQuotaException) {
                            throw e
                        } catch (e: TransientDriveException) {
                            transient.set(e.message)
                            dao.markFailed(file.uriString, e.message!!, keepSession = true)
                        } catch (e: Exception) {
                            failed.incrementAndGet()
                            dao.markFailed(file.uriString, describe(e), keepSession = false)
                        }
                        progress.finished(file.sizeBytes)
                    }
                }
            }
            workers.joinAll()
            reporter.cancel()
        }
    }

    private suspend fun uploadOne(
        file: BackupFileEntity, device: String, backup: FileBackup, dao: BackupDao, progress: Progress
    ) {
        val uri = Uri.parse(file.uriString)
        val source = UploadSource(file.displayName, file.mimeType, file.sizeBytes, file.lastModified) {
            if (uri.scheme == "file") FileInputStream(uri.path!!)
            else applicationContext.contentResolver.openInputStream(uri) ?: throw FileNotFoundException(file.uriString)
        }
        // Uma pasta por aparelho; o nome do arquivo não faz parte do caminho
        val folder = file.relativePath.removeSuffix("/${file.displayName}").split('/')
        val remote = backup.backup(
            source, listOf(device) + folder, file.uploadSessionUri,
            onSession = { dao.saveSession(file.uriString, it) },
            onBytes = { progress.sent.addAndGet(it) }
        )
        dao.markUploaded(file.uriString, remote.id, remote.md5)
    }

    /** Andamento somado de todos os envios, lido uma vez por segundo. */
    private class Progress(val total: Int, val bytesTotal: Long) {
        val sent = AtomicLong(0)
        val done = AtomicInteger(0)
        val bytesDone = AtomicLong(0)
        @Volatile var fileName: String? = null
        var speed = 0L
            private set
        private var lastSent = 0L
        private var lastTime = System.nanoTime()

        fun finished(size: Long) {
            bytesDone.addAndGet(size)
            done.incrementAndGet()
        }

        /** Média móvel, para o número não pular a cada segundo. */
        fun updateSpeed() {
            val now = System.nanoTime()
            val seconds = (now - lastTime) / 1e9
            if (seconds < 0.5) return
            val current = sent.get()
            val instant = (current - lastSent) / seconds
            speed = (if (speed == 0L) instant else speed * 0.7 + instant * 0.3).toLong()
            lastSent = current
            lastTime = now
        }

        /** Inclui o que já subiu dos arquivos grandes ainda em andamento. */
        fun visibleBytes() = maxOf(bytesDone.get(), sent.get()).coerceAtMost(bytesTotal)
    }

    private fun describe(e: Exception) = when (e) {
        is FileNotFoundException -> "Arquivo não encontrado no celular"
        is SecurityException -> "Sem permissão para ler o arquivo"
        else -> e.message ?: "Erro desconhecido"
    }

    private fun retryOrGiveUp(problem: String): Result {
        if (runAttemptCount < MAX_ATTEMPTS) {
            prefs.recordRun("${problem.trimEnd('.')}. Vou tentar de novo automaticamente.")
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

    private suspend fun report(progress: Progress) {
        progress.updateSpeed()
        setProgress(
            workDataOf(
                KEY_DONE to progress.done.get(), KEY_TOTAL to progress.total, KEY_FILE to progress.fileName,
                KEY_BYTES_DONE to progress.visibleBytes(), KEY_BYTES_TOTAL to progress.bytesTotal, KEY_SPEED to progress.speed
            )
        )
        if (inForeground) notifications.notify(PROGRESS_ID, progressNotification(size(progress.speed) + "/s", progress))
    }

    private fun size(bytes: Long) = Formatter.formatShortFileSize(applicationContext, bytes)

    private fun progressNotification(text: String, progress: Progress?): Notification =
        NotificationCompat.Builder(applicationContext, PROGRESS_CHANNEL)
            .setContentTitle(
                if (progress == null) "Fazendo backup" else "Fazendo backup: ${progress.done.get()} de ${progress.total}"
            )
            .setContentText(text)
            .setProgress(100, progress?.run { if (bytesTotal > 0) (visibleBytes() * 100 / bytesTotal).toInt() else 0 } ?: 0, progress == null)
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
        const val KEY_BYTES_DONE = "bytes_done"
        const val KEY_BYTES_TOTAL = "bytes_total"
        const val KEY_SPEED = "speed"
        private const val PROGRESS_CHANNEL = "backup_sync_channel"
        private const val ALERT_CHANNEL = "backup_alerts"
        private const val PROGRESS_ID = 1001
        private const val ALERT_ID = 1002
        private const val MAX_CONCURRENT_UPLOADS = 6
        private const val MAX_ATTEMPTS = 5
        private val running = Mutex()
    }
}
