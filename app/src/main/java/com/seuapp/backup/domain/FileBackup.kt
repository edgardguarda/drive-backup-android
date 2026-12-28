package com.seuapp.backup.domain

import com.seuapp.backup.data.remote.DriveClient
import com.seuapp.backup.data.remote.DriveFolders
import com.seuapp.backup.data.remote.FileChangedException
import com.seuapp.backup.data.remote.RemoteFile
import com.seuapp.backup.data.remote.UploadSource
import com.seuapp.backup.data.remote.readFully
import com.seuapp.backup.data.remote.toHex
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.security.MessageDigest

/** Leva um arquivo ao Drive: ignora se já está igual, atualiza se mudou, cria se não existe. */
class FileBackup(
    private val client: DriveClient,
    private val folders: DriveFolders,
    private val smallLimit: Int = 4 * 1024 * 1024
) {

    suspend fun backup(
        source: UploadSource,
        folderPath: List<String>,
        resumeSession: String?,
        beforeUpload: () -> Unit = {},
        onSession: suspend (String) -> Unit = {},
        onBytes: (Long) -> Unit = {}
    ): RemoteFile {
        val folder = folders.resolve(folderPath)
        val existing = folder.files[source.name]
        val uploaded: RemoteFile
        val localMd5: String

        if (source.size <= smallLimit) {
            val data = readSmall(source)
            localMd5 = MessageDigest.getInstance("MD5").digest(data).toHex()
            if (existing.hasMd5(localMd5)) return existing!!
            beforeUpload()
            uploaded = client.uploadSmall(source, data, localMd5, folder.id, existing?.id)
            onBytes(data.size.toLong())
        } else {
            // Só lê o arquivo inteiro antes de enviar quando há algo no Drive para comparar
            if (existing != null && existing.hasMd5(md5(source.open))) return existing
            beforeUpload()
            val result = client.uploadLarge(source, folder.id, existing?.id, resumeSession, onSession, onBytes)
            uploaded = result.file
            localMd5 = result.sentMd5 ?: md5(source.open)
        }

        folder.files[source.name] = uploaded
        if (uploaded.md5 != null && !uploaded.hasMd5(localMd5)) throw FileChangedException()
        return uploaded
    }

    private suspend fun readSmall(source: UploadSource): ByteArray = withContext(Dispatchers.IO) {
        source.open().use { input ->
            val buffer = ByteArray(source.size.toInt() + 1)
            val count = input.readFully(buffer, buffer.size)
            if (count.toLong() != source.size) throw FileChangedException()
            buffer.copyOf(count)
        }
    }

    private fun RemoteFile?.hasMd5(value: String) = this?.md5.equals(value, ignoreCase = true)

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
            digest.digest().toHex()
        }
    }
}
