package com.seuapp.backup.ui

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.seuapp.backup.data.local.FileFilter
import com.seuapp.backup.data.remote.DriveAccount
import com.seuapp.backup.worker.BackupActivity
import com.seuapp.backup.worker.RestoreActivity

@Composable
fun HomeScreen(state: UiState, actions: AppActions, openTab: (Tab) -> Unit) {
    val settings = state.settings
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = Edge, vertical = 20.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            LogoMark(34.dp)
            Text("GGdrive", Modifier.padding(start = 10.dp), style = MaterialTheme.typography.headlineSmall)
        }

        RestoreNotice(state.restore, actions)
        val ready = settings.connected && settings.folders.isNotEmpty()
        if (ready) Dashboard(state, actions, openTab) else FirstSteps(state, actions, openTab)
        state.setupSha1?.let { SetupHelp(it, actions) }
    }
}

// ---------- Primeiro uso ----------

@Composable
private fun FirstSteps(state: UiState, actions: AppActions, openTab: (Tab) -> Unit) {
    val settings = state.settings
    Column(Modifier.fillMaxWidth()) {
        Text(
            "Guarde o seu celular no Google Drive.",
            Modifier.padding(horizontal = Edge).padding(top = 12.dp, bottom = 20.dp),
            style = MaterialTheme.typography.headlineMedium
        )
        if (!settings.connected) settings.problem?.let { Notice(it, error = true) }
        Step(
            1, "Conecte o Google Drive", "O app só vê os arquivos que ele mesmo enviar.",
            done = settings.connected, current = !settings.connected, "Conectar", actions.connect
        )
        Step(
            2, "Escolha as pastas", "Câmera, WhatsApp, Documentos ou o celular inteiro.",
            done = settings.folders.isNotEmpty(), current = settings.connected, "Escolher pastas"
        ) { openTab(Tab.FOLDERS) }
        Step(
            3, "Ligue o backup automático", "Fotos e arquivos novos sobem sozinhos.",
            done = settings.autoBackup, current = false, "Abrir ajustes"
        ) { openTab(Tab.SETTINGS) }
    }
}

@Composable
private fun Step(number: Int, title: String, detail: String, done: Boolean, current: Boolean, action: String, onAction: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(horizontal = Edge, vertical = 12.dp).alpha(if (done || current) 1f else 0.72f)) {
        Surface(
            Modifier.size(36.dp), CircleShape,
            color = if (current) colors.primary else colors.surfaceContainerHighest,
            contentColor = if (current) colors.onPrimary else colors.onSurface
        ) {
            Column(verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                Text(if (done) "✓" else "$number", style = MaterialTheme.typography.titleMedium)
            }
        }
        Column(Modifier.weight(1f).padding(start = 16.dp, top = 5.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(if (done) "Pronto" else detail, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            if (current && !done) PrimaryButton(action, onAction, Modifier.padding(top = 14.dp))
        }
    }
}

// ---------- Uso normal ----------

@Composable
private fun Dashboard(state: UiState, actions: AppActions, openTab: (Tab) -> Unit) {
    val context = LocalContext.current
    val settings = state.settings
    val stats = state.stats
    val running = state.activity as? BackupActivity.Running
    val colors = MaterialTheme.colorScheme
    val total = stats.uploadedBytes + stats.pendingBytes + stats.failedBytes
    val left = stats.pending + stats.failed
    val fraction = when {
        stats.uploaded + left == 0 -> 0f
        left == 0 -> 1f
        total > 0 -> (stats.uploadedBytes.toDouble() / total).toFloat()
        else -> stats.uploaded.toFloat() / (stats.uploaded + left)
    }

    GuardGauge(fraction, moving = running != null, size = 236.dp) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("${percent(fraction)}%", style = MaterialTheme.typography.displayMedium)
            Text("guardado", style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
        }
    }

    Text(
        headline(state), Modifier.padding(horizontal = Edge).padding(top = 22.dp),
        style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center
    )
    val detail = when {
        running != null && running.total > 0 -> "${context.bytes(running.bytesPerSecond)}/s, ${remaining(running.secondsLeft)}"
        running != null -> "Procurando arquivos novos ou alterados"
        else -> waitingText(state)
    }
    if (detail != null) Text(
        detail, Modifier.padding(horizontal = Edge).padding(top = 4.dp),
        style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, textAlign = TextAlign.Center
    )
    Text(
        running?.fileName.orEmpty(), Modifier.padding(horizontal = Edge * 2).padding(top = 2.dp),
        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
        maxLines = 1, overflow = TextOverflow.Ellipsis
    )

    Column(Modifier.fillMaxWidth().padding(Edge), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        when (state.activity) {
            is BackupActivity.Running -> SecondaryButton("Parar", actions.stop)
            is BackupActivity.Waiting -> {
                if (settings.wifiOnly) PrimaryButton("Usar dados móveis agora", actions.runNowOnAnyNetwork)
                else if (state.activity.automatic) PrimaryButton("Fazer backup agora", actions.runNow)
                SecondaryButton("Cancelar", actions.stop)
            }
            else -> PrimaryButton("Fazer backup agora", actions.runNow)
        }
    }

    if (running != null && running.driveFree in 0 until running.bytesTotal) Notice(
        "Não cabe tudo: o Drive tinha ${context.bytes(running.driveFree)} livres. Fotos, vídeos e documentos recentes vão primeiro.",
        error = true
    )
    if (running == null) settings.problem?.let { Notice(it, error = true) }
    if (!settings.autoBackup) Notice("O backup automático está desligado.", "Ligar agora") { actions.setAutoBackup(true) }
    else if (settings.batteryRestricted) Notice(
        "A economia de bateria do celular pode parar o backup com o app fechado.", "Permitir em segundo plano", onAction = actions.allowBackground
    )

    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Fact("Guardados", stats.uploaded, stats.uploadedBytes) { actions.setFilter(FileFilter.SAVED); openTab(Tab.FILES) }
        HorizontalDivider(Modifier.padding(horizontal = Edge), color = colors.outlineVariant)
        Fact("Na fila", stats.pending, stats.pendingBytes) { actions.setFilter(FileFilter.QUEUE); openTab(Tab.FILES) }
        if (stats.failed > 0) {
            HorizontalDivider(Modifier.padding(horizontal = Edge), color = colors.outlineVariant)
            Fact("Com erro", stats.failed, stats.failedBytes, error = true) { actions.setFilter(FileFilter.FAILED); openTab(Tab.FILES) }
        }
        settings.account?.let { SpaceBar(it) }
    }
}

@Composable
private fun Fact(label: String, amount: Int, size: Long, error: Boolean = false, onClick: () -> Unit) {
    val context = LocalContext.current
    ItemRow(
        label, "${files(amount)}, ${context.bytes(size)}", onClick = onClick,
        detailColor = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
    ) { Chevron() }
}

@Composable
fun SpaceBar(account: DriveAccount) {
    val context = LocalContext.current
    val limit = account.limit ?: return
    val used = if (limit > 0) (account.used.toDouble() / limit).toFloat().coerceIn(0f, 1f) else 1f
    val full = used > 0.95f
    Column(Modifier.fillMaxWidth().padding(horizontal = Edge, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.Bottom) {
            Text("Espaço no Drive", style = MaterialTheme.typography.bodyLarge)
            Text(
                "${context.bytes(account.free ?: 0)} livres de ${context.bytes(limit)}", style = MaterialTheme.typography.bodySmall,
                color = if (full) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        LinearProgressIndicator(
            { used }, Modifier.fillMaxWidth(), drawStopIndicator = {},
            color = if (full) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            trackColor = MaterialTheme.colorScheme.surfaceVariant
        )
    }
}

@Composable
fun RestoreNotice(restore: RestoreActivity, actions: AppActions) {
    val context = LocalContext.current
    when (restore) {
        is RestoreActivity.Running -> Notice(
            if (restore.total == 0) "Preparando a restauração…"
            else "Trazendo do Drive: ${restore.done} de ${files(restore.total)}, ${context.bytes(restore.bytesDone)} de ${context.bytes(restore.bytesTotal)}.",
            "Parar restauração", onAction = actions.stopRestore
        )
        else -> Unit
    }
}

/** 100 só quando não falta nada, e nunca 0 depois de começar. */
private fun percent(fraction: Float) = when {
    fraction >= 1f -> 100
    fraction <= 0f -> 0
    else -> (fraction * 100).toInt().coerceIn(1, 99)
}

private fun headline(state: UiState): String {
    val settings = state.settings
    return when (state.activity) {
        is BackupActivity.Running -> state.activity.run { if (total > 0) "Guardando ${count(done)} de ${count(total)}" else "Fazendo backup" }
        BackupActivity.Retrying -> "Tentando de novo em instantes"
        is BackupActivity.Waiting -> "Esperando a hora certa"
        BackupActivity.Idle -> when {
            settings.problem != null -> "O backup precisa de atenção"
            settings.lastRunAt == 0L -> "Pronto para o primeiro backup"
            state.stats.pending + state.stats.failed > 0 -> "Ainda há arquivos para guardar"
            else -> "Tudo guardado"
        }
    }
}

private fun waitingText(state: UiState): String? {
    val settings = state.settings
    val network = if (settings.wifiOnly) "houver Wi-Fi" else "houver internet"
    return when (val activity = state.activity) {
        is BackupActivity.Waiting ->
            if (activity.automatic && settings.chargingOnly) "Começa quando $network e o celular estiver carregando"
            else "Começa quando $network"
        BackupActivity.Idle -> settings.lastRunAt.takeIf { it > 0 }?.let {
            "Último backup " + DateUtils.getRelativeTimeSpanString(it, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
                .toString().replaceFirstChar { c -> c.lowercase() }
        }
        else -> null
    }
}

private fun remaining(seconds: Long) = when {
    seconds < 0 -> "calculando o tempo"
    seconds < 60 -> "falta menos de 1 min"
    seconds < 3600 -> "faltam cerca de ${seconds / 60} min"
    seconds < 48 * 3600 -> "faltam cerca de ${(seconds + 1800) / 3600} h"
    else -> "faltam cerca de ${(seconds + 43_200) / 86_400} dias"
}

/** O login só funciona depois que o dono do app o cadastra no Google; aqui estão os dados prontos. */
@Composable
private fun SetupHelp(sha1: String, actions: AppActions) {
    val context = LocalContext.current
    Column(Modifier.fillMaxWidth()) {
        SectionTitle("Se o login não abrir")
        Text(
            "O app precisa estar cadastrado no Google Cloud com estes dados, em um cliente OAuth do tipo Android.",
            Modifier.padding(horizontal = Edge), style = MaterialTheme.typography.bodyMedium
        )
        ItemRow("Pacote", context.packageName) { RowAction("Copiar") { copyText(context, context.packageName) } }
        ItemRow("SHA-1", sha1) { RowAction("Copiar") { copyText(context, sha1) } }
        SecondaryButton("Abrir o Google Cloud", actions.openCloudConsole, Modifier.padding(horizontal = Edge))
    }
}
