package com.seuapp.backup

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.google.android.gms.auth.api.identity.Identity
import com.seuapp.backup.data.local.BackupDatabase
import com.seuapp.backup.data.local.BackupPrefs
import com.seuapp.backup.data.local.BackupStats
import com.seuapp.backup.data.remote.DriveAuthManager
import com.seuapp.backup.worker.BackupScheduler
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                DriveBackupScreen()
            }
        }
    }
}

@Composable
private fun DriveBackupScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { BackupPrefs(context) }
    val dao = remember { BackupDatabase.getInstance(context).backupDao() }

    var driveConnected by remember { mutableStateOf(prefs.isDriveConnected()) }
    var autoBackup by remember { mutableStateOf(prefs.isAutoBackupEnabled()) }
    var folders by remember { mutableStateOf(prefs.getFolderUris()) }
    var statusMessage by remember { mutableStateOf<String?>(null) }

    val stats by dao.observeStats().collectAsState(initial = BackupStats())
    val recentFiles by dao.observeRecentFiles().collectAsState(initial = emptyList())

    val notificationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { }

    val authIntentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            runCatching {
                Identity.getAuthorizationClient(context)
                    .getAuthorizationResultFromIntent(result.data!!)
            }.onSuccess {
                prefs.setDriveConnected(true)
                driveConnected = true
                statusMessage = "Google Drive conectado com sucesso."
            }.onFailure { err ->
                statusMessage = "Falha na autorização: ${err.message}"
            }
        } else {
            statusMessage = "Autorização cancelada."
        }
    }

    val folderPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri: Uri? ->
        if (uri != null) {
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri, flags)
            }
            prefs.addFolderUri(uri)
            folders = prefs.getFolderUris()
            statusMessage = "Pasta adicionada para backup."
        }
    }

    fun requestNotificationIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    Scaffold { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Text(
                    text = "DriveBackup",
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Backup rápido e confiável para Google Drive",
                    style = MaterialTheme.typography.bodyMedium
                )
            }

            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = if (driveConnected) "Google Drive: Conectado" else "Google Drive: Não conectado",
                            fontWeight = FontWeight.SemiBold
                        )
                        Button(
                            onClick = {
                                scope.launch {
                                    runCatching { DriveAuthManager.authorize(context) }
                                        .onSuccess { res ->
                                            if (res.hasResolution()) {
                                                val req = IntentSenderRequest.Builder(res.pendingIntent!!.intentSender).build()
                                                authIntentLauncher.launch(req)
                                            } else {
                                                prefs.setDriveConnected(true)
                                                driveConnected = true
                                                statusMessage = "Google Drive conectado."
                                            }
                                        }
                                        .onFailure { err ->
                                            statusMessage = "Erro OAuth (configure SHA-1 no Cloud Console): ${err.message}"
                                        }
                                }
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(if (driveConnected) "Revalidar acesso ao Drive" else "Conectar Google Drive")
                        }
                    }
                }
            }

            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text("Pastas monitoradas (${folders.size})", fontWeight = FontWeight.SemiBold)
                        folders.forEach { uri ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = uri.lastPathSegment ?: uri.toString(),
                                    modifier = Modifier.weight(1f),
                                    style = MaterialTheme.typography.bodySmall
                                )
                                TextButton(onClick = {
                                    prefs.removeFolderUri(uri)
                                    folders = prefs.getFolderUris()
                                }) {
                                    Text("Remover")
                                }
                            }
                        }
                        OutlinedButton(
                            onClick = { folderPickerLauncher.launch(null) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Adicionar pasta")
                        }
                    }
                }
            }

            item {
                val safeStats = stats ?: BackupStats()
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text("Resumo da fila", fontWeight = FontWeight.SemiBold)
                        Text("Pendentes: ${safeStats.pending}  •  Enviando: ${safeStats.uploading}")
                        Text("Concluídos: ${safeStats.uploaded}  •  Erros: ${safeStats.failed}")

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("Backup automático (Wi-Fi / 6h)")
                            Switch(
                                checked = autoBackup,
                                onCheckedChange = { checked ->
                                    autoBackup = checked
                                    prefs.setAutoBackupEnabled(checked)
                                    requestNotificationIfNeeded()
                                    BackupScheduler.setPeriodicEnabled(context, checked)
                                }
                            )
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    requestNotificationIfNeeded()
                                    BackupScheduler.runNow(context)
                                    statusMessage = "Backup iniciado em segundo plano."
                                },
                                modifier = Modifier.weight(1f),
                                enabled = driveConnected && folders.isNotEmpty()
                            ) {
                                Text("Fazer backup agora")
                            }
                            if (safeStats.failed > 0) {
                                OutlinedButton(
                                    onClick = {
                                        scope.launch {
                                            dao.resetFailed()
                                            BackupScheduler.runNow(context)
                                            statusMessage = "Retentando arquivos com erro."
                                        }
                                    }
                                ) {
                                    Text("Retentar")
                                }
                            }
                        }

                        statusMessage?.let {
                            Spacer(Modifier.height(4.dp))
                            Text(it, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }

            if (recentFiles.isNotEmpty()) {
                item {
                    Text("Últimos arquivos", fontWeight = FontWeight.SemiBold)
                }
                items(recentFiles, key = { it.uriString }) { file ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(file.displayName, fontWeight = FontWeight.Medium)
                            Text(
                                text = "${file.status} • ${file.bytesUploaded}/${file.sizeBytes} bytes" +
                                    (file.lastError?.let { " • $it" } ?: ""),
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
            }
        }
    }
}
