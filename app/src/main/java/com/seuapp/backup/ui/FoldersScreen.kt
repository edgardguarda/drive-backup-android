package com.seuapp.backup.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.seuapp.backup.R
import com.seuapp.backup.domain.BackupPaths
import com.seuapp.backup.domain.BackupRoots
import com.seuapp.backup.domain.FileKind

/** Pastas mais comuns, a partir da raiz da memória interna. */
private class Shortcut(val label: String, val path: String, val icon: Int) {
    val segments = listOf("Armazenamento interno") + path.split('/').filter { it.isNotEmpty() }
}

private val SHORTCUTS = listOf(
    Shortcut("Câmera", "DCIM", R.drawable.ic_photo),
    Shortcut("Imagens", "Pictures", R.drawable.ic_photo),
    Shortcut("Vídeos", "Movies", R.drawable.ic_video),
    Shortcut("WhatsApp", "Android/media/com.whatsapp/WhatsApp/Media", R.drawable.ic_chat),
    Shortcut("Documentos", "Documents", R.drawable.ic_document),
    Shortcut("Downloads", "Download", R.drawable.ic_download),
    Shortcut("Celular inteiro", "", R.drawable.ic_phone)
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FoldersScreen(state: UiState, actions: AppActions) {
    val settings = state.settings
    val whole = settings.folders.find { it.segments.size == 1 && it.segments[0] == "Armazenamento interno" }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        ScreenTitle("Pastas", "Marque o que o GGdrive deve guardar. As subpastas entram junto.")
        if (!settings.storageGranted && settings.folders.any { BackupRoots.isFile(it.uri) }) {
            Notice("O app está sem acesso aos arquivos do celular.", "Liberar acesso", error = true, onAction = actions.allowStorage)
        }
        for (shortcut in SHORTCUTS) {
            val exact = settings.folders.find { it.segments == shortcut.segments }
            val covered = exact == null && settings.folders.any { BackupPaths.isInside(shortcut.segments, it.segments) }
            ItemRow(
                shortcut.label,
                when {
                    covered && whole != null -> "Incluída no celular inteiro"
                    covered -> "Já incluída em outra pasta"
                    shortcut.path.isEmpty() -> "Tudo o que o Android permite ler"
                    else -> null
                },
                icon = shortcut.icon,
                modifier = Modifier.toggleable(exact != null || covered, enabled = !covered, role = Role.Checkbox) {
                    if (exact != null) actions.removeFolder(exact.uri) else actions.addShortcut(shortcut.path)
                }
            ) { Checkbox(exact != null || covered, null, enabled = !covered) }
        }

        val others = settings.folders.filter { folder -> SHORTCUTS.none { it.segments == folder.segments } }
        if (others.isNotEmpty()) SectionTitle("Outras pastas")
        for (folder in others) ItemRow(folder.label, icon = R.drawable.ic_folder, titleLines = 2) {
            RowAction("Remover") { actions.removeFolder(folder.uri) }
        }
        SecondaryButton("Escolher outras pastas", actions.pickFolder, Modifier.padding(horizontal = Edge, vertical = 12.dp))

        SectionTitle("Tipos de arquivo")
        Text(
            "O que você desligar deixa de subir. O que já está no Drive continua lá.",
            Modifier.padding(horizontal = Edge), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        FlowRow(Modifier.fillMaxWidth().padding(horizontal = Edge, vertical = 8.dp), Arrangement.spacedBy(8.dp)) {
            FileKind.entries.forEach { kind ->
                FilterChip(
                    kind in settings.kinds, { actions.toggleKind(kind) }, { Text(kind.label) },
                    leadingIcon = { Icon(painterResource(kind.icon()), null, Modifier.size(18.dp)) }
                )
            }
        }
    }
}

/** Explica a permissão antes de abrir a tela do Android. */
@Composable
fun StorageDialog(onAllow: () -> Unit, onUseSystemPicker: (() -> Unit)?, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Liberar as pastas do celular") },
        text = {
            Text(
                "Na próxima tela, ative \"Permitir acesso para gerenciar todos os arquivos\" e volte ao app.\n\n" +
                    "O GGdrive só envia as pastas que você escolher. Ele não altera nem apaga seus arquivos: " +
                    "só grava em Download/GGdrive, quando você restaura algo."
            )
        },
        confirmButton = { TextButton(onAllow) { Text("Liberar") } },
        dismissButton = {
            if (onUseSystemPicker != null) TextButton(onUseSystemPicker) { Text("Usar o seletor do Android") }
            else TextButton(onDismiss) { Text("Agora não") }
        }
    )
}
