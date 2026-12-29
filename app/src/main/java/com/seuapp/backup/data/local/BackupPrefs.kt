package com.seuapp.backup.data.local

import android.content.Context
import android.net.Uri
import com.seuapp.backup.data.remote.DriveAccount
import com.seuapp.backup.domain.FileKind

class BackupPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("drive_backup_prefs", Context.MODE_PRIVATE)

    fun getFolderUris(): List<Uri> =
        prefs.getStringSet(KEY_FOLDER_URIS, emptySet()).orEmpty().sorted().map(Uri::parse)

    fun addFolderUri(uri: Uri) = editFolders { it + uri.toString() }

    fun removeFolderUri(uri: Uri) = editFolders { it - uri.toString() }

    private fun editFolders(change: (Set<String>) -> Set<String>) {
        val current = prefs.getStringSet(KEY_FOLDER_URIS, emptySet()).orEmpty().toSet()
        prefs.edit().putStringSet(KEY_FOLDER_URIS, change(current)).apply()
    }

    var autoBackup: Boolean
        get() = prefs.getBoolean("auto_backup", false)
        set(value) = prefs.edit().putBoolean("auto_backup", value).apply()

    var wifiOnly: Boolean
        get() = prefs.getBoolean("wifi_only", true)
        set(value) = prefs.edit().putBoolean("wifi_only", value).apply()

    var driveConnected: Boolean
        get() = prefs.getBoolean("drive_connected", false)
        set(value) = prefs.edit().putBoolean("drive_connected", value).apply()

    /** Vale para o automático; o manual roda mesmo fora da tomada. */
    var chargingOnly: Boolean
        get() = prefs.getBoolean("charging_only", false)
        set(value) = prefs.edit().putBoolean("charging_only", value).apply()

    /** Pede a senha ou a digital do celular para abrir o app. */
    var appLock: Boolean
        get() = prefs.getBoolean("app_lock", false)
        set(value) = prefs.edit().putBoolean("app_lock", value).apply()

    var kinds: Set<FileKind>
        get() = prefs.getStringSet("kinds", null)?.mapNotNull { name -> FileKind.entries.find { it.name == name } }?.toSet()
            ?: FileKind.entries.toSet()
        set(value) = prefs.edit().putStringSet("kinds", value.map { it.name }.toSet()).apply()

    /** Continua guardado depois de desconectar, para perceber uma troca de conta. */
    val lastEmail: String? get() = prefs.getString("account_email", null)

    val account: DriveAccount?
        get() = lastEmail?.takeIf { driveConnected }?.let {
            DriveAccount(it, prefs.getLong("account_used", 0), prefs.getLong("account_limit", -1).takeIf { limit -> limit >= 0 })
        }

    fun saveAccount(account: DriveAccount) = prefs.edit()
        .putString("account_email", account.email)
        .putLong("account_used", account.used)
        .putLong("account_limit", account.limit ?: -1)
        .apply()

    /** Quando o último backup terminou (0 = nunca) e o problema dele, se houve. */
    val lastRunAt: Long get() = prefs.getLong("last_run_at", 0L)
    val lastRunProblem: String? get() = prefs.getString("last_run_problem", null)

    fun recordRun(problem: String?) {
        prefs.edit().apply {
            if (problem == null) putLong("last_run_at", System.currentTimeMillis())
            putString("last_run_problem", problem)
        }.apply()
    }

    fun recordConnected() = prefs.edit().remove("last_run_problem").apply()

    private companion object {
        const val KEY_FOLDER_URIS = "folder_uris"
    }
}
