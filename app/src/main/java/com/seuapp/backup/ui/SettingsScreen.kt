package com.seuapp.backup.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.seuapp.backup.BuildConfig

@Composable
fun SettingsScreen(state: UiState, actions: AppActions) {
    val settings = state.settings
    var confirm by remember { mutableStateOf<Confirm?>(null) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
        ScreenTitle("Ajustes")

        SectionTitle("Backup automático")
        SwitchRow("Fazer backup sozinho", "A cada hora e logo após fotos e vídeos novos", settings.autoBackup, actions.setAutoBackup)
        SwitchRow("Só no Wi-Fi", "Não gasta seus dados móveis", settings.wifiOnly, actions.setWifiOnly)
        SwitchRow("Só carregando", "O automático espera o celular estar na tomada", settings.chargingOnly, actions.setChargingOnly)
        if (settings.autoBackup && settings.batteryRestricted) Notice(
            "A economia de bateria do celular pode parar o backup com o app fechado.", "Permitir em segundo plano", onAction = actions.allowBackground
        )

        SectionTitle("Segurança")
        SwitchRow(
            "Bloquear o app", "Pede a senha ou a digital do celular e esconde o app na lista de recentes", settings.appLock, actions.setAppLock
        )

        SectionTitle("Conta")
        if (settings.connected) {
            ItemRow("Google Drive", settings.account?.email ?: "Conectado") {
                RowAction("Desconectar") { confirm = Confirm.DISCONNECT }
            }
            settings.account?.let { SpaceBar(it) }
            LinkRow("Abrir o Google Drive", null, actions.openDrive)
        } else ItemRow("Google Drive", "Não conectado") { RowAction("Conectar", actions.connect) }

        SectionTitle("Ferramentas")
        LinkRow("Restaurar do Drive", "Traga arquivos de volta para o celular", actions.openRestore)
        LinkRow("Conferir com o Drive", "Relê tudo e reenvia o que estiver faltando lá") { confirm = Confirm.RECHECK }
        LinkRow("Enviar arquivos avulsos", "Pelo app do Google Drive, sem entrar no backup", actions.sendFiles)

        SectionTitle("Sobre")
        LinkRow("Política de privacidade", null, actions.openPrivacy)
        ItemRow("GGdrive ${BuildConfig.VERSION_NAME}", "Fonte Lexend, licença SIL Open Font. O GGdrive é independente e não é um produto do Google.")
    }

    confirm?.let {
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(it.title) },
            text = { Text(it.text) },
            confirmButton = {
                TextButton({
                    confirm = null
                    if (it == Confirm.DISCONNECT) actions.disconnect() else actions.recheck()
                }) { Text(it.action) }
            },
            dismissButton = { TextButton({ confirm = null }) { Text("Cancelar") } }
        )
    }
}

private enum class Confirm(val title: String, val text: String, val action: String) {
    DISCONNECT(
        "Desconectar do Google Drive?",
        "O backup para e o app perde o acesso à sua conta. O que já foi enviado continua no Drive.", "Desconectar"
    ),
    RECHECK(
        "Conferir com o Drive?",
        "O app relê todos os arquivos do celular e compara com o Drive. Com muitos arquivos, pode demorar horas.", "Conferir"
    )
}

@Composable
private fun LinkRow(title: String, detail: String?, onClick: () -> Unit) = ItemRow(title, detail, onClick = onClick) {
    Chevron()
}
