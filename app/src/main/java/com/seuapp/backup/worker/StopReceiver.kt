package com.seuapp.backup.worker

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Botão "Parar" da notificação. Cancelar o trabalho direto desligaria também o backup automático. */
class StopReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = BackupScheduler.stop(context)
}
