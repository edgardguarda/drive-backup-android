package com.seuapp.backup.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.seuapp.backup.R
import com.seuapp.backup.data.local.FileFilter
import com.seuapp.backup.data.remote.RemoteFile
import com.seuapp.backup.domain.FileKind

/** Tudo o que as telas podem pedir. */
class AppActions(
    val connect: () -> Unit = {},
    val disconnect: () -> Unit = {},
    val addShortcut: (path: String) -> Unit = {},
    val pickFolder: () -> Unit = {},
    val allowStorage: () -> Unit = {},
    val removeFolder: (Uri) -> Unit = {},
    val toggleKind: (FileKind) -> Unit = {},
    val runNow: () -> Unit = {},
    val runNowOnAnyNetwork: () -> Unit = {},
    val stop: () -> Unit = {},
    val setAutoBackup: (Boolean) -> Unit = {},
    val setWifiOnly: (Boolean) -> Unit = {},
    val setChargingOnly: (Boolean) -> Unit = {},
    val setAppLock: (Boolean) -> Unit = {},
    val allowBackground: () -> Unit = {},
    val setFilter: (FileFilter) -> Unit = {},
    val setSearch: (String) -> Unit = {},
    val openInDrive: (id: String) -> Unit = {},
    val openDrive: () -> Unit = {},
    val openPrivacy: () -> Unit = {},
    val openCloudConsole: () -> Unit = {},
    val sendFiles: () -> Unit = {},
    val recheck: () -> Unit = {},
    val openRestore: () -> Unit = {},
    val restoreOpen: (RemoteFile) -> Unit = {},
    val restoreBack: () -> Unit = {},
    val restoreReload: () -> Unit = {},
    val restore: (RemoteFile, path: List<String>) -> Unit = { _, _ -> },
    val stopRestore: () -> Unit = {},
    val messageShown: () -> Unit = {}
)

enum class Tab(val label: String, val icon: Int) {
    HOME("Início", R.drawable.ic_home),
    FOLDERS("Pastas", R.drawable.ic_folder),
    FILES("Arquivos", R.drawable.ic_files),
    SETTINGS("Ajustes", R.drawable.ic_settings)
}

@Composable
fun MainScreen(state: UiState, actions: AppActions, startTab: Tab = Tab.HOME) {
    var tab by rememberSaveable { mutableStateOf(startTab) }
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(state.message) {
        state.message?.let {
            snackbar.showSnackbar(it)
            actions.messageShown()
        }
    }
    BackHandler(tab != Tab.HOME) { tab = Tab.HOME }
    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                Tab.entries.forEach { item ->
                    NavigationBarItem(
                        selected = tab == item, onClick = { tab = item },
                        icon = {
                            BadgedBox({ if (item == Tab.FILES && state.stats.failed > 0) Badge() }) {
                                Icon(painterResource(item.icon), null)
                            }
                        },
                        label = { Text(item.label) }
                    )
                }
            }
        }
    ) { insets ->
        Box(Modifier.fillMaxSize().padding(insets)) {
            when (tab) {
                Tab.HOME -> HomeScreen(state, actions) { tab = it }
                Tab.FOLDERS -> FoldersScreen(state, actions)
                Tab.FILES -> FilesScreen(state, actions)
                Tab.SETTINGS -> SettingsScreen(state, actions)
            }
        }
    }
}

/** Respeita a câmera e a barra de status nas telas cheias. */
@Composable
fun SafeTop(content: @Composable () -> Unit) =
    Surface(Modifier.fillMaxWidth()) { Box(Modifier.statusBarsPadding()) { content() } }

@Composable
fun SafeBottom(content: @Composable () -> Unit) =
    Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainer) {
        Box(Modifier.navigationBarsPadding().padding(horizontal = Edge, vertical = 12.dp)) { content() }
    }

@Composable
fun LockScreen(onUnlock: () -> Unit) {
    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().padding(Edge), Arrangement.Center, Alignment.CenterHorizontally
        ) {
            LogoMark(88.dp)
            Text("GGdrive bloqueado", Modifier.padding(top = 24.dp, bottom = 24.dp), style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
            PrimaryButton("Desbloquear", onUnlock)
        }
    }
}
