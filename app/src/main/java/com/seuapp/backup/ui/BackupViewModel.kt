package com.seuapp.backup.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.DocumentsContract
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.seuapp.backup.data.local.BackupDatabase
import com.seuapp.backup.data.local.BackupFileEntity
import com.seuapp.backup.data.local.BackupPrefs
import com.seuapp.backup.data.local.BackupStats
import com.seuapp.backup.data.remote.DriveAuthManager
import com.seuapp.backup.domain.BackupPaths
import com.seuapp.backup.worker.BackupActivity
import com.seuapp.backup.worker.BackupScheduler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class BackupFolder(val uri: Uri, val label: String)

data class Settings(
    val connected: Boolean = false,
    val folders: List<BackupFolder> = emptyList(),
    val autoBackup: Boolean = false,
    val wifiOnly: Boolean = true,
    val batteryRestricted: Boolean = false,
    val lastRunAt: Long = 0,
    val problem: String? = null
)

data class UiState(
    val settings: Settings = Settings(),
    val stats: BackupStats = BackupStats(),
    val activity: BackupActivity = BackupActivity.Idle,
    val recent: List<BackupFileEntity> = emptyList(),
    val message: String? = null,
    val setupSha1: String? = null
)

class BackupViewModel(app: Application) : AndroidViewModel(app) {
    private val context: Context get() = getApplication()
    private val prefs = BackupPrefs(app)
    private val dao = BackupDatabase.getInstance(app).backupDao()
    private val settings = MutableStateFlow(readSettings())
    private val message = MutableStateFlow<String?>(null)
    private val setupSha1 = MutableStateFlow<String?>(null)

    val state: StateFlow<UiState> = combine(
        settings, dao.observeStats(), BackupScheduler.observe(app), dao.observeRecentFiles(), message, ::UiState
    ).combine(setupSha1) { ui, sha1 -> ui.copy(setupSha1 = sha1) }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), UiState(settings.value))

    init {
        // O resultado do último backup fica nas preferências; relê quando o trabalho muda de estado
        viewModelScope.launch {
            var last: Class<*>? = null
            BackupScheduler.observe(app).collect {
                if (it.javaClass != last) refresh()
                last = it.javaClass
            }
        }
    }

    fun refresh() = settings.update { readSettings() }

    fun messageShown() = message.update { null }

    /** Devolve o que a tela precisa abrir para o usuário autorizar, ou null se já está autorizado. */
    suspend fun connect(): AuthorizationResult? = try {
        val result = DriveAuthManager.authorize(context)
        if (result.hasResolution()) result else null.also { onConnected() }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null.also { onFailed(e) }
    }

    fun onAuthorizationResult(data: Intent?) {
        if (data == null) {
            // O Google também "cancela" quando não reconhece o app, então mostra a ajuda junto
            prefs.recordRun("O login não foi concluído.")
            refresh()
            setupSha1.value = installedSha1(context)
            return
        }
        try {
            Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(data)
            onConnected()
        } catch (e: Exception) {
            onFailed(e)
        }
    }

    /** Fica no cartão principal até conectar: um aviso passageiro é fácil de perder. */
    private fun onFailed(e: Exception) {
        prefs.recordRun(DriveAuthManager.describe(e))
        refresh()
        if (DriveAuthManager.isMissingSetup(e)) setupSha1.value = installedSha1(context)
    }

    fun showMessage(text: String) {
        message.value = text
    }

    private fun onConnected() {
        setupSha1.value = null
        prefs.driveConnected = true
        prefs.recordConnected()
        message.value = "Google Drive conectado."
        refresh()
    }

    fun addFolder(uri: Uri) {
        try {
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (e: SecurityException) {
            message.value = "O Android não liberou essa pasta. Escolha outra."
            return
        }
        prefs.addFolderUri(uri)
        refresh()
    }

    fun removeFolder(uri: Uri) {
        prefs.removeFolderUri(uri)
        runCatching {
            context.contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        viewModelScope.launch { dao.deleteUnder("$uri/document/") }
        message.value = "Pasta removida. O que já foi enviado continua no Drive."
        refresh()
    }

    fun setAutoBackup(enabled: Boolean) {
        prefs.autoBackup = enabled
        BackupScheduler.applyAutoBackup(context)
        refresh()
    }

    fun setWifiOnly(enabled: Boolean) {
        prefs.wifiOnly = enabled
        BackupScheduler.applyAutoBackup(context)
        // Quem estava esperando Wi-Fi passa a valer com a nova regra
        if (state.value.activity == BackupActivity.WaitingForNetwork) BackupScheduler.runNow(context)
        refresh()
    }

    fun runNow() = BackupScheduler.runNow(context)

    fun stop() = BackupScheduler.stop(context)

    private fun readSettings() = Settings(
        connected = prefs.driveConnected,
        folders = prefs.getFolderUris().map { uri ->
            BackupFolder(uri, BackupPaths.label(uri.authority, DocumentsContract.getTreeDocumentId(uri)))
        },
        autoBackup = prefs.autoBackup,
        wifiOnly = prefs.wifiOnly,
        batteryRestricted = !getApplication<Application>().getSystemService(PowerManager::class.java)
            .isIgnoringBatteryOptimizations(getApplication<Application>().packageName),
        lastRunAt = prefs.lastRunAt,
        problem = prefs.lastRunProblem
    )
}
