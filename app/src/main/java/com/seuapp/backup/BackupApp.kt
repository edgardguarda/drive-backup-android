package com.seuapp.backup

import android.app.Application
import android.os.Build
import java.io.File

/** Guarda o motivo de um fechamento inesperado, para o app mostrar na próxima abertura. */
class BackupApp : Application() {
    override fun onCreate() {
        super.onCreate()
        val system = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                crashFile.writeText(
                    "DriveBackup ${BuildConfig.VERSION_NAME}, Android ${Build.VERSION.RELEASE}, " +
                        "${Build.MANUFACTURER} ${Build.MODEL}\n\n${error.stackTraceToString().take(6_000)}"
                )
            }
            system?.uncaughtException(thread, error)
        }
    }

    private val crashFile get() = File(filesDir, "ultimo_erro.txt")

    fun takeCrash(): String? = runCatching {
        crashFile.takeIf { it.exists() }?.readText()?.also { crashFile.delete() }
    }.getOrNull()
}
