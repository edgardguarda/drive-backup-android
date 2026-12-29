package com.seuapp.backup.domain

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.webkit.MimeTypeMap
import com.seuapp.backup.data.local.BackupDao
import com.seuapp.backup.data.local.BackupFileEntity
import com.seuapp.backup.data.local.BackupStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File

/** Compara as pastas escolhidas com o último backup e coloca na fila só o que é novo ou mudou. */
class FileScanner(
    private val context: Context,
    private val dao: BackupDao,
    private val kinds: Set<FileKind> = FileKind.entries.toSet()
) {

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
        val source: FolderReader = if (BackupRoots.isFile(root)) FileReader(root) else DocumentReader(root)
        val known = dao.getUnder(BackupRoots.filePrefix(root)).associateBy { it.uriString }
        val seen = HashSet<String>()
        val changed = ArrayList<BackupFileEntity>()
        val queue = ArrayDeque(listOf(source.rootId to source.rootPath))
        var complete = true

        while (queue.isNotEmpty()) {
            kotlin.coroutines.coroutineContext.ensureActive()
            val (folderId, path) = queue.removeFirst()
            val children = try {
                source.list(folderId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (folderId == source.rootId) throw e
                complete = false
                continue
            }
            for (child in children) {
                if (BackupPaths.shouldSkip(child.name)) continue
                val segments = path + child.name.replace('/', '-')
                if (child.isFolder) {
                    if (!BackupPaths.shouldSkipFolder(segments)) queue.addLast(child.id to segments)
                    continue
                }
                if (FileKind.of(child.name, child.mimeType) !in kinds) continue
                seen += child.uri
                val relativePath = (path + child.name).joinToString("/")
                val old = known[child.uri]
                val same = old != null && old.sizeBytes == child.size &&
                    old.lastModified == child.lastModified && old.relativePath == relativePath
                if (same && old!!.status == BackupStatus.UPLOADED) continue
                changed += BackupFileEntity(
                    uriString = child.uri,
                    relativePath = relativePath,
                    displayName = child.name,
                    mimeType = child.mimeType,
                    sizeBytes = child.size,
                    lastModified = child.lastModified,
                    localMd5 = old?.localMd5,
                    driveFileId = old?.driveFileId,
                    uploadSessionUri = if (same) old!!.uploadSessionUri else null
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

    private class Child(
        val id: String, val uri: String, val name: String, val mimeType: String,
        val size: Long, val lastModified: Long, val isFolder: Boolean
    )

    private interface FolderReader {
        val rootId: String
        val rootPath: List<String>
        fun list(folderId: String): List<Child>
    }

    /** Leitura direta do armazenamento, bem mais rápida que passar pelo seletor do Android. */
    private class FileReader(root: Uri) : FolderReader {
        override val rootId = root.path!!
        override val rootPath = BackupRoots.segments(root)
        private val types = MimeTypeMap.getSingleton()

        override fun list(folderId: String): List<Child> {
            val files = File(folderId).listFiles() ?: throw IllegalStateException("Pasta indisponível")
            return files.map { file ->
                val folder = file.isDirectory
                Child(
                    id = file.path,
                    uri = Uri.fromFile(file).toString(),
                    name = file.name,
                    mimeType = if (folder) "" else types.getMimeTypeFromExtension(file.extension.lowercase()) ?: BINARY,
                    size = if (folder) 0 else file.length(),
                    lastModified = file.lastModified(),
                    isFolder = folder
                )
            }
        }
    }

    /** Pastas liberadas pelo seletor do Android. Uma única consulta por pasta. */
    private inner class DocumentReader(private val root: Uri) : FolderReader {
        override val rootId: String = DocumentsContract.getTreeDocumentId(root)
        override val rootPath = BackupPaths.rootSegments(root.authority, rootId, displayName(root, rootId))

        override fun list(folderId: String): List<Child> {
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
                        val type = it.getString(2) ?: BINARY
                        val child = DocumentsContract.buildDocumentUriUsingTree(root, id).toString()
                        add(Child(id, child, name, type, it.getLong(3), it.getLong(4), type == Document.MIME_TYPE_DIR))
                    }
                }
            }
        }
    }

    private fun displayName(root: Uri, rootId: String): String? = context.contentResolver.query(
        DocumentsContract.buildDocumentUriUsingTree(root, rootId),
        arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null
    )?.use { if (it.moveToFirst()) it.getString(0) else null }

    private companion object {
        const val BINARY = "application/octet-stream"
    }
}
