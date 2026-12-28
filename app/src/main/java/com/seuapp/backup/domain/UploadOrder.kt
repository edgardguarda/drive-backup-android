package com.seuapp.backup.domain

import com.seuapp.backup.data.local.BackupFileEntity
import java.util.concurrent.ConcurrentLinkedQueue

/** Fotos, vídeos e documentos antes do resto, sempre dos mais novos para os mais antigos. */
object UploadOrder {
    private val MEDIA_FOLDERS = setOf("DCIM", "Pictures", "Movies")
    private val DOCUMENTS = setOf(
        "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "ods", "txt", "csv", "rtf", "epub", "zip", "rar", "7z"
    )

    fun rank(relativePath: String, mimeType: String): Int {
        val folders = relativePath.split('/')
        val media = mimeType.startsWith("image/") || mimeType.startsWith("video/")
        val extension = relativePath.substringAfterLast('.', "").lowercase()
        return when {
            media && folders.getOrNull(1) in MEDIA_FOLDERS -> 0
            extension in DOCUMENTS && extension != "txt" || folders.getOrNull(1) == "Documents" -> 1
            media || mimeType.startsWith("audio/") || extension in DOCUMENTS -> 2
            else -> 3
        }
    }

    fun sort(files: List<BackupFileEntity>): List<BackupFileEntity> =
        files.map { rank(it.relativePath, it.mimeType) to it }
            .sortedWith(compareBy<Pair<Int, BackupFileEntity>> { it.first }.thenByDescending { it.second.lastModified })
            .map { it.second }
}

/**
 * Duas filas ao mesmo tempo. Arquivo pequeno é limitado pelo número de requisições, e grande pela
 * velocidade da internet: juntos, um não espera o outro. Quem esvazia a sua ajuda na outra.
 */
class UploadQueues(files: List<BackupFileEntity>) {
    private val small = ConcurrentLinkedQueue<BackupFileEntity>()
    private val large = ConcurrentLinkedQueue<BackupFileEntity>()

    init {
        for (file in UploadOrder.sort(files)) (if (file.sizeBytes <= SMALL_LIMIT) small else large).add(file)
    }

    fun next(preferLarge: Boolean): BackupFileEntity? =
        if (preferLarge) large.poll() ?: small.poll() else small.poll() ?: large.poll()

    companion object {
        const val SMALL_LIMIT = 1024 * 1024L
    }
}
