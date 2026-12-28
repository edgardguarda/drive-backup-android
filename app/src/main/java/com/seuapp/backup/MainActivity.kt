package com.seuapp.backup

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.seuapp.backup.domain.BackupPaths
import com.seuapp.backup.ui.BackupActions
import com.seuapp.backup.ui.BackupScreen
import com.seuapp.backup.ui.BackupViewModel
import com.seuapp.backup.ui.DriveBackupTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val viewModel: BackupViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            val state by viewModel.state.collectAsStateWithLifecycle()
            val scope = rememberCoroutineScope()

            val authorize = rememberLauncherForActivityResult(
                ActivityResultContracts.StartIntentSenderForResult()
            ) { viewModel.onAuthorizationResult(it.data.takeIf { _ -> it.resultCode == Activity.RESULT_OK }) }
            val pickFolder = rememberLauncherForActivityResult(
                ActivityResultContracts.OpenDocumentTree()
            ) { uri -> if (uri != null) viewModel.addFolder(uri) }
            val notifications = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission()
            ) { }
            fun askNotifications() {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }

            DriveBackupTheme {
                BackupScreen(
                    state,
                    BackupActions(
                        connect = {
                            scope.launch {
                                viewModel.connect()?.pendingIntent?.let {
                                    authorize.launch(IntentSenderRequest.Builder(it.intentSender).build())
                                }
                            }
                        },
                        pickFolder = { path -> pickFolder.launch(path?.let(::startFolder)) },
                        removeFolder = viewModel::removeFolder,
                        runNow = {
                            askNotifications()
                            viewModel.runNow()
                        },
                        stop = viewModel::stop,
                        setAutoBackup = {
                            if (it) askNotifications()
                            viewModel.setAutoBackup(it)
                        },
                        setWifiOnly = viewModel::setWifiOnly,
                        openBatterySettings = { open(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) },
                        openDrive = { open(Intent(Intent.ACTION_VIEW, Uri.parse("https://drive.google.com/drive/my-drive"))) },
                        messageShown = { viewModel.messageShown() }
                    )
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.refresh()
    }

    private fun startFolder(path: String): Uri =
        DocumentsContract.buildDocumentUri(BackupPaths.EXTERNAL_STORAGE, "primary:$path")

    private fun open(intent: Intent) {
        try {
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            // Alguns fabricantes removem essa tela
        }
    }
}
