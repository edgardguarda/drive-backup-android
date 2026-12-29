package com.seuapp.backup.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.seuapp.backup.R
import com.seuapp.backup.data.remote.RemoteFile
import com.seuapp.backup.domain.FileKind
import com.seuapp.backup.worker.RestoreActivity

/** Onde a pessoa está dentro da pasta de backup no Drive. */
data class RestoreBrowser(
    val path: List<RemoteFile> = emptyList(),
    val items: List<RemoteFile>? = null,
    val error: String? = null
)

@Composable
fun RestoreScreen(browser: RestoreBrowser, restore: RestoreActivity, actions: AppActions) {
    val context = LocalContext.current
    // O primeiro nível é a própria pasta do app
    val inside = browser.path.size > 1
    BackHandler(onBack = actions.restoreBack)
    Scaffold(
        topBar = { SafeTop { BackBar(if (inside) browser.path.last().name else "Restaurar do Drive", actions.restoreBack) } },
        bottomBar = {
            if (inside) SafeBottom {
                PrimaryButton("Trazer esta pasta para o celular", { actions.restore(browser.path.last(), browser.path.drop(1).dropLast(1).map { it.name }) })
            }
        }
    ) { insets ->
        LazyColumn(Modifier.fillMaxSize().padding(insets)) {
            item {
                RestoreNotice(restore, actions)
                if (restore is RestoreActivity.Finished) Notice(restore.message, error = !restore.ok)
                Text(
                    "Os arquivos vão para Download/GGdrive. Nada no celular é substituído.",
                    Modifier.padding(horizontal = Edge, vertical = 8.dp),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            when {
                browser.error != null -> item { Notice(browser.error, "Tentar de novo", error = true, onAction = actions.restoreReload) }
                browser.items == null -> item { LinearProgressIndicator(Modifier.fillMaxWidth().padding(Edge)) }
                browser.items.isEmpty() -> item {
                    Text(if (inside) "Pasta vazia." else "Ainda não há backup nesta conta.", Modifier.padding(Edge))
                }
                else -> items(browser.items, key = { it.id }) { item ->
                    ItemRow(
                        item.name, if (item.isFolder) null else context.bytes(item.size),
                        icon = if (item.isFolder) R.drawable.ic_folder else FileKind.of(item.name, "").icon(),
                        onClick = if (item.isFolder) ({ actions.restoreOpen(item) }) else null
                    ) {
                        if (item.isFolder) Chevron()
                        else IconButton({ actions.restore(item, browser.path.drop(1).map { it.name }) }) {
                            Icon(painterResource(R.drawable.ic_download), "Trazer ${item.name}")
                        }
                    }
                }
            }
        }
    }
}
