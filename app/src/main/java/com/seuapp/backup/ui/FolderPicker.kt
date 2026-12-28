package com.seuapp.backup.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.seuapp.backup.domain.BackupPaths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

private class Folder(val file: File, val name: String, val detail: String)

/** Navega pelas pastas do próprio celular. Toque abre a pasta; a caixa marca para o backup. */
@Composable
fun FolderPicker(volumes: List<File>, onClose: () -> Unit, onConfirm: (List<File>) -> Unit) {
    // null = lista de memórias; com uma só, já entra nela
    var current by remember { mutableStateOf(volumes.singleOrNull()) }
    val selected = remember { mutableStateListOf<File>() }
    fun goUp() {
        val here = current
        current = when {
            here == null -> return onClose()
            here in volumes -> if (volumes.size == 1) return onClose() else null
            else -> here.parentFile
        }
    }
    BackHandler { goUp() }

    val folders by produceState<List<Folder>?>(null, current) {
        value = null
        value = withContext(Dispatchers.IO) { current?.let(::subfolders) ?: volumes.map { Folder(it, title(it), "") } }
    }

    Scaffold(
        topBar = {
            Column(Modifier.fillMaxWidth()) {
                Row(
                    Modifier.fillMaxWidth().padding(top = 40.dp, start = 8.dp, end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton({ goUp() }) { Text("Voltar") }
                    Text(
                        current?.let(::title) ?: "Escolha as pastas",
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(horizontal = 8.dp)
                    )
                }
                HorizontalDivider()
            }
        },
        bottomBar = {
            Column(Modifier.fillMaxWidth().padding(16.dp).padding(bottom = 24.dp)) {
                Button(
                    { onConfirm(selected.toList()) },
                    Modifier.fillMaxWidth().heightIn(min = 52.dp),
                    enabled = selected.isNotEmpty()
                ) {
                    Text(
                        when (selected.size) {
                            0 -> "Marque as pastas para guardar"
                            1 -> "Guardar 1 pasta"
                            else -> "Guardar ${selected.size} pastas"
                        }
                    )
                }
            }
        }
    ) { insets ->
        LazyColumn(Modifier.fillMaxSize().padding(insets)) {
            current?.let { here ->
                item {
                    FolderRow("Esta pasta inteira", "Inclui tudo o que está dentro", here in selected, { toggle(selected, here) }) {
                        toggle(selected, here)
                    }
                    HorizontalDivider()
                }
            }
            if (folders?.isEmpty() == true) {
                item { Text("Não há subpastas aqui.", Modifier.padding(24.dp)) }
            }
            items(folders.orEmpty(), key = { it.file.path }) { folder ->
                FolderRow(folder.name, folder.detail, folder.file in selected, { toggle(selected, folder.file) }) {
                    current = folder.file
                }
            }
        }
    }
}

@Composable
private fun FolderRow(name: String, detail: String, checked: Boolean, onCheck: () -> Unit, onOpen: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onOpen).heightIn(min = 60.dp).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(checked, { onCheck() }, Modifier.semantics { contentDescription = "Marcar $name" })
        Column(Modifier.weight(1f).padding(start = 8.dp)) {
            Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (detail.isNotEmpty()) {
                Text(
                    detail, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

private fun toggle(selected: MutableList<File>, folder: File) {
    if (!selected.remove(folder)) selected.add(folder)
}

private fun title(folder: File) = BackupPaths.fileSegments(folder.path).last()

private fun subfolders(parent: File): List<Folder> =
    parent.listFiles().orEmpty()
        .filter { it.isDirectory && !BackupPaths.shouldSkipFolder(BackupPaths.fileSegments(it.path)) }
        .sortedBy { it.name.lowercase() }
        .map {
            val count = it.list()?.size ?: 0
            Folder(it, it.name, if (count == 1) "1 item" else "$count itens")
        }
