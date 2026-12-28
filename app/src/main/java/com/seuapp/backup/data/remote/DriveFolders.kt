package com.seuapp.backup.data.remote

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

class DriveFolder(val id: String, children: List<RemoteFile>) {
    internal val folders = HashMap<String, String>()
    val files = ConcurrentHashMap<String, RemoteFile>()

    init {
        for (child in children) {
            if (child.isFolder) folders.putIfAbsent(child.name, child.id) else files.putIfAbsent(child.name, child)
        }
    }
}

/**
 * Espelha no Drive a estrutura de pastas do celular. Cada pasta é listada uma vez por execução, então o
 * app sabe o que já está lá mesmo depois de reinstalado, ou se algo foi apagado no Drive.
 */
class DriveFolders(private val client: DriveClient, private val rootName: String = "DriveBackup") {
    private val mutex = Mutex()
    private val cache = HashMap<List<String>, DriveFolder>()

    suspend fun resolve(path: List<String>): DriveFolder = mutex.withLock {
        var current = cache[emptyList()] ?: run {
            val id = client.findRootFolder(rootName)
            load(emptyList(), id ?: client.createFolder(rootName, null), isNew = id == null)
        }
        for (depth in 1..path.size) {
            val key = path.subList(0, depth).toList()
            val name = key.last()
            val parent = current
            current = cache[key] ?: run {
                val id = parent.folders[name]
                val folderId = id ?: client.createFolder(name, parent.id).also { parent.folders[name] = it }
                load(key, folderId, isNew = id == null)
            }
        }
        current
    }

    private suspend fun load(key: List<String>, id: String, isNew: Boolean): DriveFolder =
        DriveFolder(id, if (isNew) emptyList() else client.listChildren(id)).also { cache[key] = it }
}
