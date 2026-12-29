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
import android.net.wifi.WifiManager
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
import com.seuapp.backup.data.local.Sent
import com.seuapp.backup.data.remote.DriveAuthException
import com.seuapp.backup.data.remote.DriveClient
import com.seuapp.backup.data.remote.DriveFolders
import com.seuapp.backup.data.remote.DriveQuotaException
import com.seuapp.backup.data.remote.GoogleTokenProvider
import com.seuapp.backup.data.remote.NoRoomException
import com.seuapp.backup.data.remote.TransientDriveException
import com.seuapp.backup.data.remote.UploadSource
import com.seuapp.backup.data.remote.syncAccount
import com.seuapp.backup.domain.BackupPaths
import com.seuapp.backup.domain.BackupRoots
import com.seuapp.backup.domain.FileBackup
import com.seuapp.backup.domain.FileScanner
import com.seuapp.backup.domain.StorageAccess
import com.seuapp.backup.domain.UploadQueues
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

class BackupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    private val prefs = BackupPrefs(applicationContext)
    private val notifications = applicationContext.getSystemService(NotificationManager::class.java)
    private var inForeground = false

    // O manual e o automático nunca rodam ao mesmo tempo
    override suspend fun doWork(): Result = running.withLock {
        val wifi = keepWifiFast()
        try {
            run()
        } finally {
            wifi?.release()
        }
    }

    /** Sem isto, o Android reduz o ritmo do Wi-Fi quando a tela apaga. */
    @Suppress("DEPRECATION")
    private fun keepWifiFast(): WifiManager.WifiLock? = runCatching {
        applicationContext.getSystemService(WifiManager::class.java)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "GGdrive:envio")
            .apply { setReferenceCounted(false); acquire() }
    }.getOrNull()

    override suspend fun getForegroundInfo() = foregroundInfo(progressNotification("Procurando arquivos novos…", null))

    private suspend fun run(): Result {
        val roots = prefs.getFolderUris()
        if (roots.isEmpty() || !prefs.driveConnected) return Result.success() // nada a fazer até o usuário configurar
        createChannels()
        enterForeground()

        val dao = BackupDatabase.getInstance(applicationContext).backupDao()
        dao.resetInterruptedUploads()
        val unreadable = FileScanner(applicationContext, dao, prefs.kinds).scan(roots)
        val outcome = try {
            uploadPending(dao)
        } catch (e: DriveAuthException) {
            prefs.driveConnected = false
            return stopWith(e.message!!)
        } catch (e: DriveQuotaException) {
            return stopWith("${e.message}. Libere espaço e tente de novo.")
        } catch (e: TransientDriveException) {
            return retryOrGiveUp(e.message!!)
        }

        outcome.transient?.let { return retryOrGiveUp(it) }
        if (outcome.withoutRoom > 0) {
            return stopWith(
                "Não coube no Google Drive: ${files(outcome.withoutRoom)}, ${size(outcome.bytesWithoutRoom)}. " +
                    "Libere espaço ou escolha menos pastas."
            )
        }
        if (unreadable.isNotEmpty()) {
            val lostAccess = unreadable.any { BackupRoots.isFile(it) } && !StorageAccess.granted(applicationContext)
            return stopWith(
                if (lostAccess) "Libere o acesso aos arquivos para o backup continuar."
                else "Não foi possível ler: ${unreadable.joinToString { BackupRoots.label(it) }}. Remova e adicione de novo em Pastas."
            )
        }
        val failures = outcome.failed
        prefs.recordRun(if (failures > 0) "Não foi possível enviar ${files(failures)}. Veja o motivo em Arquivos." else null)
        notifications.cancel(ALERT_ID)
        return Result.success()
    }

    private class Outcome(val transient: String?, val failed: Int, val withoutRoom: Int, val bytesWithoutRoom: Long)

    /** Repete a fila enquanto houver avanço, em vez de recomeçar o trabalho por causa de poucas falhas de rede. */
    private suspend fun uploadPending(dao: BackupDao): Outcome {
        val client = DriveClient(GoogleTokenProvider(applicationContext))
        if (dao.getPending().isEmpty()) return Outcome(null, 0, 0, 0)
        val backup = FileBackup(client, DriveFolders(client))
        while (true) {
            val room = Room(syncAccount(applicationContext, client).free)
            val pending = dao.getPending()
            val progress = Progress(pending.size, pending.sumOf { it.sizeBytes }, room.free)
            val outcome = uploadAll(pending, backup, dao, progress, room)
            if (outcome.transient == null || progress.uploaded.get() == 0) {
                // Mostra na tela o espaço depois do envio; se falhar, fica o valor anterior
                if (progress.uploaded.get() > 0) try {
                    syncAccount(applicationContext, client)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // sem importância: o envio já terminou
                }
                return outcome
            }
            delay(15_000)
        }
    }

    private suspend fun uploadAll(
        pending: List<BackupFileEntity>, backup: FileBackup, dao: BackupDao, progress: Progress, room: Room
    ): Outcome {
        val device = BackupPaths.deviceFolder(Build.MODEL, androidId())
        val queues = UploadQueues(pending)
        val transient = AtomicReference<String?>(null)
        val failed = AtomicInteger(0)
        val withoutRoom = AtomicInteger(0)
        val bytesWithoutRoom = AtomicLong(0)
        val confirmed = ConcurrentLinkedQueue<Sent>()

        suspend fun saveConfirmed() {
            val batch = generateSequence { confirmed.poll() }.toList()
            if (batch.isNotEmpty()) dao.markAllUploaded(batch)
        }

        try {
            coroutineScope {
                val reporter = launch {
                    while (true) {
                        delay(1_000)
                        saveConfirmed()
                        report(progress)
                    }
                }
                report(progress)
                val workers = List(SMALL_WORKERS + LARGE_WORKERS) { index ->
                    launch {
                        while (true) {
                            val file = queues.next(preferLarge = index < LARGE_WORKERS) ?: break
                            progress.fileName = file.displayName
                            try {
                                confirmed += uploadOne(file, device, backup, dao, progress, room)
                                progress.uploaded.incrementAndGet()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: DriveAuthException) {
                                throw e // para tudo: vale para todos os arquivos
                            } catch (e: DriveQuotaException) {
                                throw e
                            } catch (e: NoRoomException) {
                                withoutRoom.incrementAndGet()
                                bytesWithoutRoom.addAndGet(file.sizeBytes)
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
        } finally {
            // Mesmo se o backup for interrompido, o que o Drive já confirmou fica anotado
            withContext(NonCancellable) { saveConfirmed() }
        }
        return Outcome(transient.get(), failed.get(), withoutRoom.get(), bytesWithoutRoom.get())
    }

    private suspend fun uploadOne(
        file: BackupFileEntity, device: String, backup: FileBackup, dao: BackupDao, progress: Progress, room: Room
    ): Sent {
        val uri = Uri.parse(file.uriString)
        val source = UploadSource(file.displayName, file.mimeType, file.sizeBytes, file.lastModified) {
            if (uri.scheme == "file") FileInputStream(uri.path!!)
            else applicationContext.contentResolver.openInputStream(uri) ?: throw FileNotFoundException(file.uriString)
        }
        // Uma pasta por aparelho; o nome do arquivo não faz parte do caminho
        val folder = file.relativePath.removeSuffix("/${file.displayName}").split('/')
        val remote = backup.backup(
            source, listOf(device) + folder, file.uploadSessionUri,
            beforeUpload = { room.reserve(file.sizeBytes) },
            onSession = { dao.saveSession(file.uriString, it) },
            onBytes = { progress.sent.addAndGet(it) }
        )
        return Sent(file.uriString, remote.id, remote.md5)
    }

    /** O espaço é dividido com o Gmail, que para de receber e-mails se lotar. Por isso sobra uma reserva. */
    private class Room(val free: Long?) {
        private val left = AtomicLong(((free ?: Long.MAX_VALUE) - RESERVE).coerceAtLeast(0))

        fun reserve(size: Long) {
            while (true) {
                val current = left.get()
                if (size > current) throw NoRoomException()
                if (left.compareAndSet(current, current - size)) return
            }
        }
    }

    /** Andamento somado de todos os envios, lido uma vez por segundo. */
    private class Progress(val total: Int, val bytesTotal: Long, val driveFree: Long?) {
        val sent = AtomicLong(0)
        val done = AtomicInteger(0)
        val uploaded = AtomicInteger(0)
        val bytesDone = AtomicLong(0)
        @Volatile var fileName: String? = null
        private val samples = ArrayDeque<Triple<Long, Long, Int>>()
        var bytesPerSecond = 0L
            private set
        var secondsLeft = -1L
            private set

        fun finished(size: Long) {
            bytesDone.addAndGet(size)
            done.incrementAndGet()
        }

        /** Média do último minuto. O fim depende do que demorar mais: os bytes ou a quantidade de arquivos. */
        fun update() {
            samples.addLast(Triple(System.nanoTime(), sent.get(), done.get()))
            if (samples.size > 60) samples.removeFirst()
            val (time, bytes, files) = samples.first()
            val seconds = (System.nanoTime() - time) / 1e9
            if (seconds < 2) return
            val byteRate = (sent.get() - bytes) / seconds
            val fileRate = (done.get() - files) / seconds
            bytesPerSecond = byteRate.toLong()
            secondsLeft = if (seconds < 20 || byteRate <= 0 || fileRate <= 0) -1
            else maxOf((bytesTotal - visibleBytes()) / byteRate, if (total > 1000) (total - done.get()) / fileRate else 0.0).toLong()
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
            .setOnlyAlertOnce(true)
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
        progress.update()
        setProgress(
            workDataOf(
                KEY_DONE to progress.done.get(), KEY_TOTAL to progress.total, KEY_FILE to progress.fileName,
                KEY_BYTES_DONE to progress.visibleBytes(), KEY_BYTES_TOTAL to progress.bytesTotal, KEY_SPEED to progress.bytesPerSecond,
                KEY_SECONDS_LEFT to progress.secondsLeft, KEY_DRIVE_FREE to (progress.driveFree ?: -1L)
            )
        )
        if (inForeground) notifications.notify(PROGRESS_ID, progressNotification(size(progress.bytesPerSecond) + "/s", progress))
    }

    private fun files(count: Int) = if (count == 1) "1 arquivo" else "$count arquivos"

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
        const val KEY_SECONDS_LEFT = "seconds_left"
        const val KEY_DRIVE_FREE = "drive_free"
        private const val SMALL_WORKERS = 10
        private const val LARGE_WORKERS = 4
        private const val RESERVE = 1024L * 1024 * 1024
        private const val MAX_ATTEMPTS = 5
        private val running = Mutex()
    }
}
