package com.seuapp.backup.domain

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.seuapp.backup.data.local.BackupDao
import com.seuapp.backup.data.local.BackupFileEntity
import com.seuapp.backup.data.local.BackupStatus

class FileScanner(
    private val context: Context,
    private val dao: BackupDao
) {
    suspend fun scanTrees(rootUris: List<Uri>): Int {
        var enqueued = 0
        for (rootUri in rootUris) {
            val rootDoc = DocumentFile.fromTreeUri(context, rootUri) ?: continue
            enqueued += scanDirectory(rootDoc, parentPath = rootDoc.name ?: "root")
        }
        return enqueued
    }

    private suspend fun scanDirectory(dir: DocumentFile, parentPath: String): Int {
        var count = 0
        for (child in dir.listFiles()) {
            val name = child.name ?: continue
            val currentPath = "$parentPath/$name"
            if (child.isDirectory) {
                count += scanDirectory(child, currentPath)
            } else if (child.isFile) {
                val uriStr = child.uri.toString()
                val size = child.length()
                val lastMod = child.lastModified()
                val existing = dao.getByUri(uriStr)

                val unchanged = existing != null &&
                    existing.status == BackupStatus.UPLOADED &&
                    existing.sizeBytes == size &&
                    existing.lastModified == lastMod

                if (!unchanged && existing?.status != BackupStatus.UPLOADING) {
                    val keepSession = existing != null &&
                        existing.sizeBytes == size &&
                        existing.lastModified == lastMod

                    dao.upsert(
                        BackupFileEntity(
                            uriString = uriStr,
                            relativePath = currentPath,
                            displayName = name,
                            mimeType = child.type ?: "application/octet-stream",
                            sizeBytes = size,
                            lastModified = lastMod,
                            uploadSessionUri = if (keepSession) existing?.uploadSessionUri else null,
                            bytesUploaded = if (keepSession) existing?.bytesUploaded ?: 0L else 0L,
                            status = BackupStatus.PENDING
                        )
                    )
                    count++
                }
            }
        }
        return count
    }
}
