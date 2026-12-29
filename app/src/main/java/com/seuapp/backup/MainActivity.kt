package com.seuapp.backup

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.KeyguardManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.annotation.RequiresApi
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.seuapp.backup.data.local.BackupPrefs
import com.seuapp.backup.domain.BackupPaths
import com.seuapp.backup.domain.StorageAccess
import com.seuapp.backup.ui.AppActions
import com.seuapp.backup.ui.BackupViewModel
import com.seuapp.backup.ui.FolderPicker
import com.seuapp.backup.ui.GGdriveTheme
import com.seuapp.backup.ui.LockScreen
import com.seuapp.backup.ui.MainScreen
import com.seuapp.backup.ui.RestoreScreen
import com.seuapp.backup.ui.StorageDialog
import com.seuapp.backup.ui.crashView
import com.seuapp.backup.worker.RestoreWorker
import kotlinx.coroutines.launch
import java.io.File

class MainActivity : ComponentActivity() {
    private val viewModel: BackupViewModel by viewModels()
    private var started = false

    /** O que fazer assim que a pessoa liberar o acesso aos arquivos. */
    private var afterPermission: (() -> Unit)? = null
    private var askingPermission by mutableStateOf(false)
    private var pickingFolders by mutableStateOf(false)
    private var permissionForFolders = true

    /** Com o bloqueio ligado, o conteúdo só aparece depois da senha ou digital do celular. */
    private var locked by mutableStateOf(false)
    private var leftAt = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        locked = BackupPrefs(this).appLock
        applyPrivacy()
        val crash = (application as BackupApp).takeCrash()
        if (crash == null) showApp() else setContentView(crashView(this, crash, ::showApp))
    }

    private fun showApp() {
        started = true
        setContent {
            val state by viewModel.state.collectAsStateWithLifecycle()
            val scope = rememberCoroutineScope()

            val authorize = rememberLauncherForActivityResult(
                ActivityResultContracts.StartIntentSenderForResult()
            ) { viewModel.onAuthorizationResult(it.data.takeIf { _ -> it.resultCode == Activity.RESULT_OK }) }
            val pickFolder = rememberLauncherForActivityResult(
                LocalFolder()
            ) { uri -> if (uri != null) viewModel.addFolder(uri) }
            val pickFiles = rememberLauncherForActivityResult(
                LocalFiles()
            ) { uris -> if (uris.isNotEmpty()) sendToDrive(uris) }
            val notifications = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission()
            ) { }
            val readStorage = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestMultiplePermissions()
            ) { onPermissionResult() }
            val unlock = rememberLauncherForActivityResult(
                ActivityResultContracts.StartActivityForResult()
            ) { if (it.resultCode == Activity.RESULT_OK) locked = false }
            val browser by viewModel.browser.collectAsStateWithLifecycle()
            fun openPermission() {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) openAllFilesSettings()
                else readStorage.launch(StorageAccess.OLD_PERMISSIONS)
            }
            fun askNotifications() {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }

            GGdriveTheme {
                if (locked) {
                    LockScreen { credentialIntent()?.let(unlock::launch) ?: run { locked = false } }
                    LaunchedEffect(Unit) { credentialIntent()?.let(unlock::launch) ?: run { locked = false } }
                    return@GGdriveTheme
                }
                if (askingPermission) {
                    StorageDialog(
                        onAllow = {
                            askingPermission = false
                            openPermission()
                        },
                        onUseSystemPicker = if (!permissionForFolders) null else ({
                            askingPermission = false
                            afterPermission = null
                            pickFolder.launch(DocumentsContract.buildDocumentUri(BackupPaths.EXTERNAL_STORAGE, "primary:DCIM"))
                        }),
                        onDismiss = {
                            askingPermission = false
                            afterPermission = null
                        }
                    )
                }
                val actions = AppActions(
                    connect = {
                        scope.launch {
                            viewModel.connect()?.pendingIntent?.let {
                                authorize.launch(IntentSenderRequest.Builder(it.intentSender).build())
                            }
                        }
                    },
                    addShortcut = { path -> withStorage { addShortcut(path) } },
                    pickFolder = { withStorage { pickingFolders = true } },
                    allowStorage = ::openPermission,
                    removeFolder = viewModel::removeFolder,
                    runNow = {
                        askNotifications()
                        viewModel.runNow()
                    },
                    runNowOnAnyNetwork = viewModel::runNowOnAnyNetwork,
                    stop = viewModel::stop,
                    setAutoBackup = {
                        if (it) askNotifications()
                        viewModel.setAutoBackup(it)
                    },
                    setWifiOnly = viewModel::setWifiOnly,
                    allowBackground = ::allowBackground,
                    openDrive = { open(Intent(Intent.ACTION_VIEW, Uri.parse("https://drive.google.com/drive/my-drive"))) },
                    sendFiles = { pickFiles.launch(arrayOf("*/*")) },
                    openCloudConsole = {
                        open(Intent(Intent.ACTION_VIEW, Uri.parse("https://console.cloud.google.com/apis/credentials")))
                    },
                    disconnect = viewModel::disconnect,
                    toggleKind = viewModel::toggleKind,
                    setChargingOnly = viewModel::setChargingOnly,
                    setAppLock = ::setAppLock,
                    setFilter = viewModel::setFilter,
                    setSearch = viewModel::setSearch,
                    openInDrive = { id -> open(Intent(Intent.ACTION_VIEW, Uri.parse("https://drive.google.com/file/d/${Uri.encode(id)}/view"))) },
                    openPrivacy = {
                        open(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/edgardguarda/drive-backup-android/blob/main/PRIVACY.md")))
                    },
                    recheck = viewModel::recheck,
                    openRestore = viewModel::openRestore,
                    restoreOpen = viewModel::restoreOpen,
                    restoreBack = viewModel::restoreBack,
                    restoreReload = viewModel::restoreReload,
                    restore = { item, path -> withStorage(forFolders = false) { viewModel.restore(item, path) } },
                    stopRestore = { RestoreWorker.stop(this) },
                    messageShown = { viewModel.messageShown() }
                )
                val restoring = browser
                if (restoring != null) RestoreScreen(restoring, state.restore, actions)
                else if (pickingFolders) {
                    FolderPicker(
                        volumes = remember { StorageAccess.volumes(this) },
                        onClose = { pickingFolders = false },
                        onConfirm = {
                            pickingFolders = false
                            viewModel.addPaths(it)
                        }
                    )
                } else MainScreen(state, actions)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (started) {
            onPermissionResult()
            viewModel.onOpen()
        }
    }

    override fun onStop() {
        super.onStop()
        leftAt = SystemClock.elapsedRealtime()
    }

    override fun onStart() {
        super.onStart()
        // Uma saída rápida, como a tela de permissão, não pede a senha de novo
        if (leftAt > 0 && SystemClock.elapsedRealtime() - leftAt > LOCK_AFTER_MS && BackupPrefs(this).appLock) locked = true
    }

    /** Tela de senha do próprio Android; null se o celular não tem bloqueio. */
    @Suppress("DEPRECATION")
    private fun credentialIntent(): Intent? = getSystemService(KeyguardManager::class.java)
        .createConfirmDeviceCredentialIntent("GGdrive", "Confirme que é você")

    private fun setAppLock(enabled: Boolean) {
        if (enabled && !getSystemService(KeyguardManager::class.java).isDeviceSecure) {
            viewModel.showMessage("Crie antes uma senha de tela nas configurações do celular.")
            return
        }
        viewModel.setAppLock(enabled)
        applyPrivacy()
    }

    /** Esconde o conteúdo em capturas e na lista de apps recentes. */
    private fun applyPrivacy() {
        val secure = WindowManager.LayoutParams.FLAG_SECURE
        if (BackupPrefs(this).appLock) window.addFlags(secure) else window.clearFlags(secure)
    }

    private fun withStorage(forFolders: Boolean = true, action: () -> Unit) {
        if (StorageAccess.granted(this)) return action()
        permissionForFolders = forFolders
        afterPermission = action
        askingPermission = true
    }

    private fun onPermissionResult() {
        viewModel.refresh()
        if (!StorageAccess.granted(this)) return
        afterPermission?.invoke()
        afterPermission = null
    }

    private fun addShortcut(path: String) {
        val folder = File(Environment.getExternalStorageDirectory(), path)
        if (folder.isDirectory) viewModel.addPaths(listOf(folder))
        else viewModel.showMessage("Essa pasta não existe neste celular.")
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun openAllFilesSettings() {
        val app = Uri.parse("package:$packageName")
        try {
            startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, app))
        } catch (e: ActivityNotFoundException) {
            open(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
        }
    }

    // É um app de backup: precisa rodar fechado. Mostra a pergunta do Android, com um toque
    @SuppressLint("BatteryLife")
    private fun allowBackground() {
        try {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        } catch (e: ActivityNotFoundException) {
            open(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    /** Entrega os arquivos ao app oficial do Drive, que usa o login que já existe no celular. */
    private fun sendToDrive(uris: List<Uri>) {
        if (uris.size > MAX_SHARED) {
            viewModel.showMessage("Escolha até $MAX_SHARED arquivos por vez.")
            return
        }
        val intent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "*/*"
            setPackage("com.google.android.apps.docs")
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
            clipData = ClipData.newRawUri(null, uris.first()).apply {
                uris.drop(1).forEach { addItem(ClipData.Item(it)) }
            }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            viewModel.showMessage("Instale ou ative o app do Google Drive.")
        }
    }

    private fun open(intent: Intent) {
        try {
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            // Alguns fabricantes removem essa tela
        }
    }

    /** Seletores do Android só com o armazenamento do celular, sem Google Drive e outras nuvens. */
    private class LocalFolder : ActivityResultContracts.OpenDocumentTree() {
        override fun createIntent(context: Context, input: Uri?) =
            super.createIntent(context, input).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
    }

    private class LocalFiles : ActivityResultContracts.OpenMultipleDocuments() {
        override fun createIntent(context: Context, input: Array<String>) =
            super.createIntent(context, input).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
    }

    private companion object {
        const val MAX_SHARED = 100
        const val LOCK_AFTER_MS = 60_000L
    }
}
