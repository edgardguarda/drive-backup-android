package com.seuapp.backup.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.seuapp.backup.R
import com.seuapp.backup.data.local.BackupFileEntity
import com.seuapp.backup.data.local.BackupStatus
import com.seuapp.backup.data.local.FileFilter
import com.seuapp.backup.domain.FileKind

@Composable
fun FilesScreen(state: UiState, actions: AppActions) {
    val stats = state.stats
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item { ScreenTitle("Arquivos") }
        item {
            ItemRow(
                "Restaurar do Drive", "Traga arquivos ou pastas de volta para o celular",
                icon = R.drawable.ic_download, onClick = actions.openRestore
            ) { Chevron() }
        }
        item {
            OutlinedTextField(
                state.search, actions.setSearch, Modifier.fillMaxWidth().padding(horizontal = Edge, vertical = 4.dp),
                placeholder = { Text("Procurar pelo nome") }, singleLine = true, shape = MaterialTheme.shapes.medium,
                leadingIcon = { Icon(painterResource(R.drawable.ic_search), null) },
                trailingIcon = if (state.search.isEmpty()) null else ({ TextButton({ actions.setSearch("") }) { Text("Limpar") } })
            )
        }
        item {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = Edge, vertical = 6.dp),
                Arrangement.spacedBy(8.dp)
            ) {
                FileFilter.entries.forEach { filter ->
                    val amount = when (filter) {
                        FileFilter.ALL -> null
                        FileFilter.SAVED -> stats.uploaded
                        FileFilter.QUEUE -> stats.pending
                        FileFilter.FAILED -> stats.failed
                    }
                    FilterChip(
                        state.filter == filter, { actions.setFilter(filter) },
                        { Text(if (amount == null) filter.label else "${filter.label} ${count(amount)}") }
                    )
                }
            }
        }
        if (state.filter == FileFilter.FAILED && stats.failed > 0) item {
            Notice("O app tenta de novo a cada backup.", "Tentar agora", onAction = actions.runNow)
        }
        if (state.files.isEmpty()) item {
            Text(
                when {
                    state.search.isNotEmpty() -> "Nenhum arquivo com \"${state.search}\"."
                    state.filter == FileFilter.FAILED -> "Nenhum arquivo com erro."
                    state.filter == FileFilter.QUEUE -> "Nada esperando para subir."
                    else -> "Os arquivos aparecem aqui depois do primeiro backup."
                },
                Modifier.padding(Edge), color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        items(state.files, key = { it.uriString }) { FileRow(it, actions) }
        if (state.files.size >= 200) item {
            Text(
                "Mostrando os 200 mais recentes. Use a busca para achar outros.", Modifier.padding(Edge),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun FileRow(file: BackupFileEntity, actions: AppActions) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val size = context.bytes(file.sizeBytes)
    val failed = file.status == BackupStatus.FAILED
    ItemRow(
        file.displayName,
        when (file.status) {
            BackupStatus.UPLOADED -> "Guardado, $size"
            BackupStatus.UPLOADING -> "Enviando, $size"
            BackupStatus.PENDING -> "Na fila, $size"
            BackupStatus.FAILED -> file.lastError ?: "Não foi enviado"
        },
        icon = FileKind.of(file.displayName, file.mimeType).icon(),
        iconTint = when (file.status) {
            BackupStatus.UPLOADED -> colors.primary
            BackupStatus.UPLOADING -> Brand.Tangerine
            BackupStatus.PENDING -> colors.outline
            BackupStatus.FAILED -> colors.error
        },
        detailColor = if (failed) colors.error else colors.onSurfaceVariant,
        onClick = file.driveFileId?.takeIf { file.status == BackupStatus.UPLOADED }?.let { id -> { actions.openInDrive(id) } }
    )
}
