package com.seuapp.backup.worker

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.seuapp.backup.data.local.BackupPrefs
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import java.util.concurrent.TimeUnit

sealed interface BackupActivity {
    data object Idle : BackupActivity
    data object WaitingForNetwork : BackupActivity
    /** Falhou por algo passageiro e tenta de novo sozinho em instantes. */
    data object Retrying : BackupActivity
    data class Running(val done: Int, val total: Int, val fileName: String?) : BackupActivity
}

object BackupScheduler {
    private const val PERIODIC = "gdrive_periodic_backup"
    private const val MANUAL = "gdrive_manual_backup"

    private fun constraints(prefs: BackupPrefs) = Constraints.Builder()
        .setRequiredNetworkType(if (prefs.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
        .build()

    /** Aplica as preferências atuais ao backup automático. */
    fun applyAutoBackup(context: Context) {
        val wm = WorkManager.getInstance(context)
        val prefs = BackupPrefs(context)
        if (!prefs.autoBackup) {
            wm.cancelUniqueWork(PERIODIC)
            return
        }
        val request = PeriodicWorkRequestBuilder<BackupWorker>(6, TimeUnit.HOURS)
            .setConstraints(constraints(prefs))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
            .build()
        wm.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    fun runNow(context: Context) {
        val request = OneTimeWorkRequestBuilder<BackupWorker>()
            .setConstraints(constraints(BackupPrefs(context)))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(MANUAL, ExistingWorkPolicy.REPLACE, request)
    }

    /** Para o que está em andamento; o automático volta no próximo horário. */
    fun stop(context: Context) {
        val wm = WorkManager.getInstance(context)
        wm.cancelUniqueWork(MANUAL)
        wm.cancelUniqueWork(PERIODIC)
        applyAutoBackupLater(context)
    }

    private fun applyAutoBackupLater(context: Context) {
        val prefs = BackupPrefs(context)
        if (!prefs.autoBackup) return
        val request = PeriodicWorkRequestBuilder<BackupWorker>(6, TimeUnit.HOURS)
            .setInitialDelay(6, TimeUnit.HOURS)
            .setConstraints(constraints(prefs))
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context)
            .enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE, request)
    }

    fun observe(context: Context): Flow<BackupActivity> {
        val wm = WorkManager.getInstance(context)
        return combine(
            wm.getWorkInfosForUniqueWorkFlow(MANUAL),
            wm.getWorkInfosForUniqueWorkFlow(PERIODIC)
        ) { manual, periodic ->
            val running = (manual + periodic).filter { it.state == WorkInfo.State.RUNNING }
            val active = running.firstOrNull { it.progress.getInt(BackupWorker.KEY_TOTAL, 0) > 0 } ?: running.firstOrNull()
            when {
                active != null -> BackupActivity.Running(
                    done = active.progress.getInt(BackupWorker.KEY_DONE, 0),
                    total = active.progress.getInt(BackupWorker.KEY_TOTAL, 0),
                    fileName = active.progress.getString(BackupWorker.KEY_FILE)
                )
                manual.any { it.state == WorkInfo.State.ENQUEUED && it.runAttemptCount > 0 } -> BackupActivity.Retrying
                manual.any { it.state == WorkInfo.State.ENQUEUED } -> BackupActivity.WaitingForNetwork
                else -> BackupActivity.Idle
            }
        }
    }
}
