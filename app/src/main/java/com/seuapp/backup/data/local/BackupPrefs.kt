package com.seuapp.backup.data.local

import android.content.Context
import android.net.Uri

class BackupPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("drive_backup_prefs", Context.MODE_PRIVATE)

    fun getFolderUris(): List<Uri> {
        val set = prefs.getStringSet(KEY_FOLDER_URIS, emptySet()).orEmpty()
        return set.mapNotNull { runCatching { Uri.parse(it) }.getOrNull() }.sortedBy { it.toString() }
    }

    fun addFolderUri(uri: Uri) {
        val current = prefs.getStringSet(KEY_FOLDER_URIS, emptySet()).orEmpty().toMutableSet()
        current.add(uri.toString())
        prefs.edit().putStringSet(KEY_FOLDER_URIS, current).apply()
    }

    fun removeFolderUri(uri: Uri) {
        val current = prefs.getStringSet(KEY_FOLDER_URIS, emptySet()).orEmpty().toMutableSet()
        current.remove(uri.toString())
        prefs.edit().putStringSet(KEY_FOLDER_URIS, current).apply()
    }

    fun getDriveFolderId(): String? = prefs.getString(KEY_DRIVE_FOLDER_ID, null)

    fun setDriveFolderId(id: String) {
        prefs.edit().putString(KEY_DRIVE_FOLDER_ID, id).apply()
    }

    fun isAutoBackupEnabled(): Boolean = prefs.getBoolean(KEY_AUTO_BACKUP, false)

    fun setAutoBackupEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_BACKUP, enabled).apply()
    }

    fun isDriveConnected(): Boolean = prefs.getBoolean(KEY_DRIVE_CONNECTED, false)

    fun setDriveConnected(connected: Boolean) {
        prefs.edit().putBoolean(KEY_DRIVE_CONNECTED, connected).apply()
    }

    companion object {
        private const val KEY_FOLDER_URIS = "folder_uris"
        private const val KEY_DRIVE_FOLDER_ID = "drive_folder_id"
        private const val KEY_AUTO_BACKUP = "auto_backup"
        private const val KEY_DRIVE_CONNECTED = "drive_connected"
    }
}
