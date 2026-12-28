package com.seuapp.backup.domain

import com.seuapp.backup.data.remote.DriveClient
import com.seuapp.backup.data.remote.DriveFolders
import com.seuapp.backup.data.remote.FileChangedException
import com.seuapp.backup.data.remote.RemoteFile
import com.seuapp.backup.data.remote.UploadSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.security.MessageDigest

/** Leva um arquivo ao Drive: ignora se já está igual, atualiza se mudou, cria se não existe. */
class FileBackup(private val client: DriveClient, private val folders: DriveFolders) {

    suspend fun backup(
        source: UploadSource,
        folderPath: List<String>,
        resumeSession: String?,
        onProgress: suspend (session: String, sent: Long) -> Unit
    ): RemoteFile {
        val localMd5 = md5(source.open)
        val folder = folders.resolve(folderPath)
        val existing = folder.files[source.name]
        if (existing != null && existing.md5.equals(localMd5, ignoreCase = true)) return existing

        val uploaded = client.upload(source, folder.id, existing?.id, resumeSession, onProgress)
        folder.files[source.name] = uploaded
        if (uploaded.md5 != null && !uploaded.md5.equals(localMd5, ignoreCase = true)) throw FileChangedException()
        return uploaded
    }

    companion object {
        suspend fun md5(open: () -> InputStream): String = withContext(Dispatchers.IO) {
            val digest = MessageDigest.getInstance("MD5")
            val buffer = ByteArray(256 * 1024)
            open().use { input ->
                while (true) {
                    ensureActive()
                    val read = input.read(buffer)
                    if (read < 0) break
                    digest.update(buffer, 0, read)
                }
            }
            digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
