package com.seuapp.backup.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.seuapp.backup.R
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
        topBar = { SafeTop { BackBar(current?.let(::title) ?: "Escolha as pastas") { goUp() } } },
        bottomBar = {
            SafeBottom {
                PrimaryButton(
                    when (selected.size) {
                        0 -> "Marque as pastas para guardar"
                        1 -> "Guardar 1 pasta"
                        else -> "Guardar ${selected.size} pastas"
                    },
                    { onConfirm(selected.toList()) }, enabled = selected.isNotEmpty()
                )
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
                item { Text("Não há subpastas aqui.", Modifier.padding(Edge)) }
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
    ItemRow(name, detail.ifEmpty { null }, icon = R.drawable.ic_folder, onClick = onOpen) {
        Checkbox(checked, { onCheck() }, Modifier.semantics { contentDescription = "Marcar $name" })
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
