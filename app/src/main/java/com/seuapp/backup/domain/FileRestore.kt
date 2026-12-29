package com.seuapp.backup.domain

import com.seuapp.backup.data.remote.DriveClient
import com.seuapp.backup.data.remote.FileChangedException
import com.seuapp.backup.data.remote.RemoteFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** Baixa arquivos do Drive para [base], conferindo o conteúdo antes de dar por pronto. */
class FileRestore(private val client: DriveClient, private val base: File) {
    class Item(val file: RemoteFile, val path: List<String>)

    /** Lista tudo o que há dentro da pasta, mantendo as subpastas. */
    suspend fun plan(item: RemoteFile, parents: List<String>): List<Item> {
        if (!item.isFolder) return listOf(Item(item, parents + item.name))
        val result = mutableListOf<Item>()
        val queue = ArrayDeque(listOf(item to parents + item.name))
        while (queue.isNotEmpty()) {
            val (folder, path) = queue.removeFirst()
            for (child in client.listChildren(folder.id)) {
                if (child.isFolder) queue.addLast(child to path + child.name) else result += Item(child, path + child.name)
            }
        }
        return result
    }

    /** Baixa para um arquivo provisório e só troca o nome quando o MD5 confere. */
    suspend fun download(item: Item, onBytes: (Long) -> Unit): File = withContext(Dispatchers.IO) {
        val wanted = RestorePaths.target(base, item.path)
        if (wanted.isFile && wanted.length() == item.file.size && matches(wanted, item.file.md5)) {
            onBytes(item.file.size)
            return@withContext wanted
        }
        val folder = wanted.parentFile!!
        if (!folder.isDirectory && !folder.mkdirs()) throw IOException("Sem acesso à pasta Download")
        val partial = File(folder, ".pending-${item.file.id.hashCode().toUInt()}-${wanted.name}".take(240))
        client.download(item.file.id, partial, onBytes)
        if (!matches(partial, item.file.md5)) {
            partial.delete()
            throw FileChangedException()
        }
        val target = RestorePaths.available(wanted)
        if (!partial.renameTo(target)) throw IOException("Não foi possível gravar ${target.name}")
        if (item.file.modifiedAt > 0) target.setLastModified(item.file.modifiedAt)
        target
    }

    private suspend fun matches(file: File, md5: String?) =
        md5 == null || FileBackup.md5 { file.inputStream() }.equals(md5, ignoreCase = true)
}
