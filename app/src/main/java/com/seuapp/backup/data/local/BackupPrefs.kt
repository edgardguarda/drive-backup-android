package com.seuapp.backup.data.local

import android.content.Context
import android.net.Uri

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
