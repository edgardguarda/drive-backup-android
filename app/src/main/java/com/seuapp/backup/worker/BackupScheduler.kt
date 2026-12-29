package com.seuapp.backup.worker

import android.content.Context
import android.provider.MediaStore
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequest
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.seuapp.backup.data.local.BackupPrefs
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import java.util.concurrent.TimeUnit

sealed interface BackupActivity {
    data object Idle : BackupActivity
    /** Na fila até o celular cumprir as condições; [automatic] também pode depender do carregador. */
    data class Waiting(val automatic: Boolean) : BackupActivity
    /** Falhou por algo passageiro e tenta de novo sozinho em instantes. */
    data object Retrying : BackupActivity
    data class Running(
        val done: Int,
        val total: Int,
        val fileName: String? = null,
        val bytesDone: Long = 0,
        val bytesTotal: Long = 0,
        val bytesPerSecond: Long = 0,
        /** -1 enquanto não dá para estimar. */
        val secondsLeft: Long = -1,
        /** Espaço livre no Drive no começo do envio, ou -1 se for ilimitado. */
        val driveFree: Long = -1
    ) : BackupActivity
}

/**
 * O automático tem três gatilhos: de hora em hora, logo após fotos ou vídeos novos e ao abrir o app.
 */
object BackupScheduler {
    private const val PERIODIC = "gdrive_periodic_backup"
    private const val MANUAL = "gdrive_manual_backup"
    private const val AUTO_NOW = "gdrive_auto_now"
    private const val MEDIA_TRIGGER = "gdrive_media_trigger"
    private const val INTERVAL_HOURS = 1L

    private fun conditions(wifiOnly: Boolean, chargingOnly: Boolean = false) = Constraints.Builder()
        .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
        .setRequiresCharging(chargingOnly)
        .build()

    /** Aplica as preferências atuais ao backup automático. */
    fun applyAutoBackup(context: Context) {
        val wm = WorkManager.getInstance(context)
        if (!BackupPrefs(context).autoBackup) {
            listOf(PERIODIC, AUTO_NOW, MEDIA_TRIGGER).forEach { wm.cancelUniqueWork(it) }
            return
        }
        wm.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, periodic(context))
        watchMedia(context, ExistingWorkPolicy.KEEP)
    }

    /** Um backup automático agora, se já não houver um na fila. */
    fun runAutoNow(context: Context) {
        val prefs = BackupPrefs(context)
        if (!prefs.autoBackup || !prefs.driveConnected || prefs.getFolderUris().isEmpty()) return
        WorkManager.getInstance(context)
            .enqueueUniqueWork(AUTO_NOW, ExistingWorkPolicy.KEEP, oneTime(prefs.wifiOnly, prefs.chargingOnly))
    }

    /** Ao abrir o app, recupera o atraso se o celular impediu o horário normal. */
    fun catchUp(context: Context) {
        val age = System.currentTimeMillis() - BackupPrefs(context).lastRunAt
        if (age > TimeUnit.HOURS.toMillis(INTERVAL_HOURS)) runAutoNow(context)
    }

    fun runNow(context: Context, wifiOnly: Boolean = BackupPrefs(context).wifiOnly) {
        WorkManager.getInstance(context).enqueueUniqueWork(MANUAL, ExistingWorkPolicy.REPLACE, oneTime(wifiOnly))
    }

    /** Para o que está em andamento; o automático volta no próximo horário. */
    fun stop(context: Context) {
        val wm = WorkManager.getInstance(context)
        wm.cancelUniqueWork(MANUAL)
        wm.cancelUniqueWork(AUTO_NOW)
        if (BackupPrefs(context).autoBackup) {
            wm.enqueueUniquePeriodicWork(
                PERIODIC, ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE, periodic(context, delayHours = INTERVAL_HOURS)
            )
        }
    }

    private fun oneTime(wifiOnly: Boolean, chargingOnly: Boolean = false): OneTimeWorkRequest = OneTimeWorkRequestBuilder<BackupWorker>()
        .setConstraints(conditions(wifiOnly, chargingOnly))
        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
        .build()

    private fun periodic(context: Context, delayHours: Long = 0): PeriodicWorkRequest =
        PeriodicWorkRequestBuilder<BackupWorker>(INTERVAL_HOURS, TimeUnit.HOURS)
            .setInitialDelay(delayHours, TimeUnit.HOURS)
            .setConstraints(BackupPrefs(context).let { conditions(it.wifiOnly, it.chargingOnly) })
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
            .build()

    /** O Android acorda o app quando há foto ou vídeo novo, sem o app ficar rodando. */
    internal fun watchMedia(context: Context, policy: ExistingWorkPolicy) {
        val constraints = Constraints.Builder()
            .addContentUriTrigger(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true)
            .addContentUriTrigger(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true)
            .setTriggerContentUpdateDelay(20, TimeUnit.SECONDS)
            .setTriggerContentMaxDelay(3, TimeUnit.MINUTES)
            .build()
        val request = OneTimeWorkRequestBuilder<MediaTriggerWorker>().setConstraints(constraints).build()
        WorkManager.getInstance(context).enqueueUniqueWork(MEDIA_TRIGGER, policy, request)
    }

    fun observe(context: Context): Flow<BackupActivity> {
        val wm = WorkManager.getInstance(context)
        return combine(
            wm.getWorkInfosForUniqueWorkFlow(MANUAL),
            wm.getWorkInfosForUniqueWorkFlow(AUTO_NOW),
            wm.getWorkInfosForUniqueWorkFlow(PERIODIC)
        ) { manual, auto, periodic ->
            val oneTime = manual + auto
            val running = (oneTime + periodic).filter { it.state == WorkInfo.State.RUNNING }
            val active = running.firstOrNull { it.progress.getInt(BackupWorker.KEY_TOTAL, 0) > 0 } ?: running.firstOrNull()
            when {
                active != null -> with(active.progress) {
                    BackupActivity.Running(
                        done = getInt(BackupWorker.KEY_DONE, 0),
                        total = getInt(BackupWorker.KEY_TOTAL, 0),
                        fileName = getString(BackupWorker.KEY_FILE),
                        bytesDone = getLong(BackupWorker.KEY_BYTES_DONE, 0),
                        bytesTotal = getLong(BackupWorker.KEY_BYTES_TOTAL, 0),
                        bytesPerSecond = getLong(BackupWorker.KEY_SPEED, 0),
                        secondsLeft = getLong(BackupWorker.KEY_SECONDS_LEFT, -1),
                        driveFree = getLong(BackupWorker.KEY_DRIVE_FREE, -1)
                    )
                }
                oneTime.any { it.state == WorkInfo.State.ENQUEUED && it.runAttemptCount > 0 } -> BackupActivity.Retrying
                manual.any { it.state == WorkInfo.State.ENQUEUED } -> BackupActivity.Waiting(automatic = false)
                auto.any { it.state == WorkInfo.State.ENQUEUED } -> BackupActivity.Waiting(automatic = true)
                else -> BackupActivity.Idle
            }
        }
    }
}

/** Chamado pelo Android quando há mídia nova: inicia o backup e volta a vigiar. */
class MediaTriggerWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        if (BackupPrefs(applicationContext).autoBackup) {
            BackupScheduler.runAutoNow(applicationContext)
            // APPEND: trocar o trabalho atual cancelaria este mesmo
            BackupScheduler.watchMedia(applicationContext, ExistingWorkPolicy.APPEND_OR_REPLACE)
        }
        return Result.success()
    }
}
