package com.seuapp.backup

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.annotation.RequiresApi
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.seuapp.backup.domain.BackupPaths
import com.seuapp.backup.domain.StorageAccess
import com.seuapp.backup.ui.BackupActions
import com.seuapp.backup.ui.BackupScreen
import com.seuapp.backup.ui.BackupViewModel
import com.seuapp.backup.ui.DriveBackupTheme
import com.seuapp.backup.ui.FolderPicker
import com.seuapp.backup.ui.StorageDialog
import com.seuapp.backup.ui.crashView
import kotlinx.coroutines.launch
import java.io.File

class MainActivity : ComponentActivity() {
    private val viewModel: BackupViewModel by viewModels()
    private var started = false

    /** O que fazer assim que a pessoa liberar o acesso aos arquivos. */
    private var afterPermission: (() -> Unit)? = null
    private var askingPermission by mutableStateOf(false)
    private var pickingFolders by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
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
                ActivityResultContracts.RequestPermission()
            ) { onPermissionResult() }
            fun openPermission() {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) openAllFilesSettings()
                else readStorage.launch(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
            fun askNotifications() {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }

            DriveBackupTheme {
                if (askingPermission) {
                    StorageDialog(
                        onAllow = {
                            askingPermission = false
                            openPermission()
                        },
                        onUseSystemPicker = {
                            askingPermission = false
                            afterPermission = null
                            pickFolder.launch(DocumentsContract.buildDocumentUri(BackupPaths.EXTERNAL_STORAGE, "primary:DCIM"))
                        },
                        onDismiss = {
                            askingPermission = false
                            afterPermission = null
                        }
                    )
                }
                if (pickingFolders) {
                    FolderPicker(
                        volumes = remember { StorageAccess.volumes(this) },
                        onClose = { pickingFolders = false },
                        onConfirm = {
                            pickingFolders = false
                            viewModel.addPaths(it)
                        }
                    )
                } else BackupScreen(
                    state,
                    BackupActions(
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
                        openBatterySettings = ::allowBackground,
                        openDrive = { open(Intent(Intent.ACTION_VIEW, Uri.parse("https://drive.google.com/drive/my-drive"))) },
                        sendFiles = { pickFiles.launch(arrayOf("*/*")) },
                        openCloudConsole = {
                            open(Intent(Intent.ACTION_VIEW, Uri.parse("https://console.cloud.google.com/apis/credentials")))
                        },
                        messageShown = { viewModel.messageShown() }
                    )
                )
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

    private fun withStorage(action: () -> Unit) {
        if (StorageAccess.granted(this)) return action()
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
    }
}
