package com.seuapp.backup.domain

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import java.io.File

/** Uma pasta escolhida: caminho direto (file://) ou liberada pelo seletor do Android (content://). */
object BackupRoots {
    fun isFile(root: Uri) = root.scheme == "file"

    fun segments(root: Uri): List<String> =
        if (isFile(root)) BackupPaths.fileSegments(root.path.orEmpty())
        else BackupPaths.rootSegments(root.authority, DocumentsContract.getTreeDocumentId(root), null)

    fun label(root: Uri): String =
        if (isFile(root)) segments(root).let { if (it.size == 1) "${it[0]} (tudo)" else it.drop(1).joinToString("/") }
        else BackupPaths.label(root.authority, DocumentsContract.getTreeDocumentId(root))

    /** Começo do endereço de todos os arquivos dessa pasta no banco. */
    fun filePrefix(root: Uri) = if (isFile(root)) "$root/" else "$root/document/"

    /** Copiar do Drive para o Drive não é backup. */
    fun isGoogleDrive(root: Uri) = root.authority?.startsWith("com.google.android.apps.docs") == true
}

object StorageAccess {
    /** Antes do Android 11. Escrever só é usado para restaurar arquivos. */
    val OLD_PERMISSIONS = arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE)

    fun granted(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Environment.isExternalStorageManager()
        else context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    /** Memória interna e cartões SD. */
    fun volumes(context: Context): List<File> =
        context.getExternalFilesDirs(null).filterNotNull()
            .map { File(it.path.substringBefore("/Android/data")) }.distinct()
}
