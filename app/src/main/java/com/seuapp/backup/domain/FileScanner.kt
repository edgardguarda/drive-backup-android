package com.seuapp.backup.domain

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import com.seuapp.backup.data.local.BackupDao
import com.seuapp.backup.data.local.BackupFileEntity
import com.seuapp.backup.data.local.BackupStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Compara as pastas escolhidas com o último backup e coloca na fila só o que é novo ou mudou. */
class FileScanner(private val context: Context, private val dao: BackupDao) {

    /** Devolve as pastas que não puderam ser lidas. */
    suspend fun scan(rootUris: List<Uri>): List<Uri> = withContext(Dispatchers.IO) {
        rootUris.filterNot { root ->
            try {
                scanRoot(root)
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                false
            }
        }
    }

    private suspend fun scanRoot(root: Uri) {
        val rootId = DocumentsContract.getTreeDocumentId(root)
        val rootPath = BackupPaths.rootSegments(root.authority, rootId, displayName(root, rootId))
        val prefix = "$root/document/"
        val known = dao.getUnder(prefix).associateBy { it.uriString }
        val seen = HashSet<String>()
        val changed = ArrayList<BackupFileEntity>()
        val queue = ArrayDeque(listOf(rootId to rootPath))
        var complete = true

        while (queue.isNotEmpty()) {
            ensureActiveHere()
            val (folderId, path) = queue.removeFirst()
            val children = try {
                listChildren(root, folderId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (folderId == rootId) throw e
                complete = false
                continue
            }
            for (child in children) {
                if (BackupPaths.shouldSkip(child.name)) continue
                if (child.mimeType == Document.MIME_TYPE_DIR) {
                    queue.addLast(child.id to path + child.name.replace('/', '-'))
                    continue
                }
                val uri = DocumentsContract.buildDocumentUriUsingTree(root, child.id).toString()
                seen += uri
                val relativePath = (path + child.name).joinToString("/")
                val old = known[uri]
                val same = old != null && old.sizeBytes == child.size &&
                    old.lastModified == child.lastModified && old.relativePath == relativePath
                if (same && old!!.status == BackupStatus.UPLOADED) continue
                changed += BackupFileEntity(
                    uriString = uri,
                    relativePath = relativePath,
                    displayName = child.name,
                    mimeType = child.mimeType,
                    sizeBytes = child.size,
                    lastModified = child.lastModified,
                    localMd5 = old?.localMd5,
                    driveFileId = old?.driveFileId,
                    uploadSessionUri = if (same) old!!.uploadSessionUri else null,
                    bytesUploaded = if (same) old!!.bytesUploaded else 0L
                )
            }
        }

        changed.chunked(500).forEach { dao.upsertAll(it) }
        if (complete) {
            // Sai da fila o que foi apagado do celular antes de subir. O que já subiu continua no Drive.
            known.values.filter { it.status != BackupStatus.UPLOADED && it.uriString !in seen }
                .map { it.uriString }.chunked(500).forEach { dao.deleteAll(it) }
        }
    }

    private suspend fun ensureActiveHere() = kotlin.coroutines.coroutineContext.ensureActive()

    private class Child(val id: String, val name: String, val mimeType: String, val size: Long, val lastModified: Long)

    /** Uma única consulta por pasta: muito mais rápido que perguntar arquivo por arquivo. */
    private fun listChildren(root: Uri, folderId: String): List<Child> {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(root, folderId)
        val columns = arrayOf(
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS
        )
        val cursor = context.contentResolver.query(uri, columns, null, null, null)
            ?: throw IllegalStateException("Pasta indisponível")
        return cursor.use {
            buildList {
                while (it.moveToNext()) {
                    if (it.getInt(5) and Document.FLAG_VIRTUAL_DOCUMENT != 0) continue
                    val id = it.getString(0) ?: continue
                    val name = it.getString(1) ?: continue
                    add(Child(id, name, it.getString(2) ?: "application/octet-stream", it.getLong(3), it.getLong(4)))
                }
            }
        }
    }

    private fun displayName(root: Uri, rootId: String): String? = context.contentResolver.query(
        DocumentsContract.buildDocumentUriUsingTree(root, rootId),
        arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null
    )?.use { if (it.moveToFirst()) it.getString(0) else null }
}
