package com.seuapp.backup.ui

import android.net.Uri
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.seuapp.backup.data.local.BackupFileEntity
import com.seuapp.backup.data.local.BackupStats
import com.seuapp.backup.data.local.BackupStatus
import com.seuapp.backup.worker.BackupActivity

/** Atalhos que abrem o seletor já na pasta certa. */
private val SHORTCUTS = listOf(
    "Câmera" to "DCIM",
    "Imagens" to "Pictures",
    "Documentos" to "Documents",
    "WhatsApp" to "Android/media/com.whatsapp/WhatsApp/Media"
)

class BackupActions(
    val connect: () -> Unit = {},
    val pickFolder: (startPath: String?) -> Unit = {},
    val removeFolder: (Uri) -> Unit = {},
    val runNow: () -> Unit = {},
    val stop: () -> Unit = {},
    val setAutoBackup: (Boolean) -> Unit = {},
    val setWifiOnly: (Boolean) -> Unit = {},
    val openBatterySettings: () -> Unit = {},
    val openDrive: () -> Unit = {},
    val sendFiles: () -> Unit = {},
    val openCloudConsole: () -> Unit = {},
    val messageShown: () -> Unit = {}
)

@Composable
fun BackupScreen(state: UiState, actions: BackupActions) {
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(state.message) {
        state.message?.let {
            snackbar.showSnackbar(it)
            actions.messageShown()
        }
    }
    Scaffold(snackbarHost = { SnackbarHost(snackbar) }) { insets ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(insets),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item { StatusCard(state, actions) }
            state.setupSha1?.let { item { SetupCard(it, actions) } }
            item { FoldersCard(state.settings.folders, actions) }
            item { OptionsCard(state.settings, actions) }
            item { SendCard(actions) }
            if (state.recent.isNotEmpty()) {
                item {
                    Text(
                        "Últimos arquivos",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(top = 8.dp)
                    )
                }
                items(state.recent, key = { it.uriString }) { FileRow(it) }
            }
        }
    }
}

@Composable
private fun StatusCard(state: UiState, actions: BackupActions) {
    val settings = state.settings
    val activity = state.activity
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer
        )
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(headline(state), style = MaterialTheme.typography.headlineSmall)

            when {
                !settings.connected -> {
                    Text(settings.problem ?: "O app só acessa os arquivos que ele mesmo enviar para o seu Drive.")
                    MainButton("Conectar Google Drive", actions.connect)
                }

                activity is BackupActivity.Running -> {
                    if (activity.total > 0) {
                        LinearProgressIndicator(
                            progress = { activity.done.toFloat() / activity.total },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text("${activity.done} de ${activity.total} arquivos")
                    } else {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text("Procurando arquivos novos ou alterados…")
                    }
                    activity.fileName?.let {
                        Text(
                            it, style = MaterialTheme.typography.bodySmall,
                            maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                    }
                    OutlinedButton(actions.stop, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Parar") }
                }

                settings.folders.isEmpty() -> Text("Adicione abaixo as pastas que quer guardar no Drive.")

                else -> {
                    if (activity == BackupActivity.WaitingForNetwork) {
                        Text(if (settings.wifiOnly) "Começa assim que houver Wi-Fi." else "Começa assim que houver internet.")
                    } else {
                        settings.problem?.let { Text(it) }
                    }
                    Text(summary(state.stats), style = MaterialTheme.typography.bodyMedium)
                    if (activity == BackupActivity.WaitingForNetwork) {
                        OutlinedButton(actions.stop, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Cancelar") }
                    } else {
                        MainButton("Fazer backup agora", actions.runNow)
                    }
                    if (state.stats.uploaded > 0) {
                        TextButton(actions.openDrive, Modifier.fillMaxWidth()) { Text("Abrir o Google Drive") }
                    }
                }
            }
        }
    }
}

@Composable
private fun headline(state: UiState): String {
    val settings = state.settings
    return when {
        !settings.connected && settings.problem != null -> "Falta conectar o Google Drive"
        !settings.connected -> "Guarde seus arquivos no Google Drive"
        state.activity is BackupActivity.Running -> "Fazendo backup"
        settings.folders.isEmpty() -> "Escolha o que guardar"
        state.activity == BackupActivity.Retrying -> "Tentando de novo em instantes"
        state.activity == BackupActivity.WaitingForNetwork ->
            if (settings.wifiOnly) "Esperando Wi-Fi" else "Esperando internet"
        settings.problem != null -> "O backup precisa de atenção"
        settings.lastRunAt == 0L -> "Pronto para o primeiro backup"
        else -> "Último backup " + DateUtils.getRelativeTimeSpanString(
            settings.lastRunAt, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS
        ).toString().replaceFirstChar { it.lowercase() }
    }
}

@Composable
private fun summary(stats: BackupStats): String {
    val context = LocalContext.current
    val parts = buildList {
        add("${stats.uploaded} ${if (stats.uploaded == 1) "arquivo" else "arquivos"} no Drive (${Formatter.formatShortFileSize(context, stats.uploadedBytes)})")
        if (stats.pending > 0) {
            add("${stats.pending} na fila (${Formatter.formatShortFileSize(context, stats.pendingBytes)})")
        }
        if (stats.failed > 0) add("${stats.failed} com erro")
    }
    return parts.joinToString("\n")
}

@Composable
private fun MainButton(label: String, onClick: () -> Unit) {
    Button(onClick, Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text(label) }
}

@Composable
private fun FoldersCard(folders: List<BackupFolder>, actions: BackupActions) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Pastas", style = MaterialTheme.typography.titleMedium)
            folders.forEachIndexed { index, folder ->
                if (index > 0) HorizontalDivider()
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        folder.label, modifier = Modifier.weight(1f),
                        maxLines = 2, overflow = TextOverflow.Ellipsis
                    )
                    TextButton({ actions.removeFolder(folder.uri) }) { Text("Remover") }
                }
            }
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SHORTCUTS.forEach { (label, path) ->
                    AssistChip(onClick = { actions.pickFolder(path) }, label = { Text(label) })
                }
            }
            OutlinedButton({ actions.pickFolder(null) }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text("Escolher outra pasta")
            }
            Text(
                "As subpastas entram junto. O Android não libera a pasta Download inteira: escolha uma subpasta dela.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** O login só funciona depois que o dono do app o cadastra no Google; aqui estão os dados prontos. */
@Composable
private fun SetupCard(sha1: String, actions: BackupActions) {
    val context = LocalContext.current
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Libere o app no Google", style = MaterialTheme.typography.titleMedium)
            Text(
                "Se o login não abriu ou fechou sozinho, falta cadastrar o app no Google Cloud:\n" +
                    "1. Ative a Google Drive API.\n" +
                    "2. Na tela de permissão OAuth, inclua seu e-mail como usuário de teste.\n" +
                    "3. Crie um ID do cliente OAuth do tipo Android com os dados abaixo.",
                style = MaterialTheme.typography.bodyMedium
            )
            CopyRow("Pacote", context.packageName)
            CopyRow("SHA-1", sha1)
            OutlinedButton(actions.openCloudConsole, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text("Abrir o Google Cloud")
            }
        }
    }
}

@Composable
private fun CopyRow(label: String, value: String) {
    val context = LocalContext.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.labelMedium)
            Text(value, style = MaterialTheme.typography.bodySmall)
        }
        TextButton({ copyText(context, value) }) { Text("Copiar") }
    }
}

@Composable
private fun SendCard(actions: BackupActions) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Enviar arquivos avulsos", style = MaterialTheme.typography.titleMedium)
            Text(
                "Escolha os arquivos e o app do Google Drive faz o envio. Não precisa conectar, " +
                    "mas também não é automático nem evita repetidos.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedButton(actions.sendFiles, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text("Escolher arquivos")
            }
        }
    }
}

@Composable
private fun OptionsCard(settings: Settings, actions: BackupActions) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Option("Backup automático", "A cada 6 horas", settings.autoBackup, actions.setAutoBackup)
            Option("Só no Wi-Fi", "Não gasta seus dados móveis", settings.wifiOnly, actions.setWifiOnly)
            if (settings.autoBackup && settings.batteryRestricted) {
                HorizontalDivider()
                Text(
                    "A economia de bateria pode interromper backups longos com o app fechado. " +
                        "Na lista, encontre o DriveBackup e escolha não otimizar.",
                    style = MaterialTheme.typography.bodySmall
                )
                TextButton(actions.openBatterySettings) { Text("Abrir ajustes de bateria") }
            }
        }
    }
}

@Composable
private fun Option(title: String, detail: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title)
            Text(
                detail, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
private fun FileRow(file: BackupFileEntity) {
    val context = LocalContext.current
    val size = Formatter.formatShortFileSize(context, file.sizeBytes)
    val failed = file.status == BackupStatus.FAILED
    Column(Modifier.fillMaxWidth()) {
        Text(file.displayName, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            text = when (file.status) {
                BackupStatus.UPLOADED -> "No Drive, $size"
                BackupStatus.UPLOADING ->
                    "Enviando ${if (file.sizeBytes > 0) file.bytesUploaded * 100 / file.sizeBytes else 0}% de $size"
                BackupStatus.FAILED -> file.lastError ?: "Não foi enviado"
                BackupStatus.PENDING -> "Na fila, $size"
            },
            style = MaterialTheme.typography.bodySmall,
            color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
