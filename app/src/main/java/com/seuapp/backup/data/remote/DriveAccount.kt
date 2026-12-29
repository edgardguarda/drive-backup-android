package com.seuapp.backup.data.remote

import android.content.Context
import com.seuapp.backup.data.local.BackupDatabase
import com.seuapp.backup.data.local.BackupPrefs

/** Conta conectada e espaço dela. [limit] é null quando o espaço é ilimitado. */
data class DriveAccount(val email: String, val used: Long, val limit: Long?) {
    val free: Long? get() = limit?.let { (it - used).coerceAtLeast(0) }
}

/**
 * Lê a conta e guarda para a tela. Se a pessoa trocou de conta, confere tudo de novo: o que subiu
 * para a conta anterior não está na nova.
 */
suspend fun syncAccount(context: Context, client: DriveClient): DriveAccount {
    val prefs = BackupPrefs(context)
    val account = client.account()
    val previous = prefs.lastEmail
    if (previous != null && account.email.isNotEmpty() && previous != account.email) {
        BackupDatabase.getInstance(context).backupDao().requeueAll()
    }
    prefs.saveAccount(account)
    return account
}
