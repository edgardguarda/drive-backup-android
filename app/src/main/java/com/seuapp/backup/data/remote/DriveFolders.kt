package com.seuapp.backup.data.remote

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/** O app já se chamou DriveBackup: quem tem essa pasta continua nela, sem reenviar nada. */
val ROOT_NAMES = listOf("GGdrive", "DriveBackup")

suspend fun DriveClient.findBackupRoot(names: List<String> = ROOT_NAMES): String? =
    names.firstNotNullOfOrNull { findRootFolder(it) }

class DriveFolder(val id: String, children: List<RemoteFile>) {
    val files = ConcurrentHashMap<String, RemoteFile>()

    init {
        for (child in children) if (!child.isFolder) files.putIfAbsent(child.name, child)
    }
}

/**
 * Espelha no Drive a estrutura de pastas do celular. As pastas são conhecidas de uma vez só e os arquivos
 * de cada uma são listados quando preciso, então o app sabe o que já está lá mesmo depois de reinstalado.
 * Pastas diferentes são preparadas ao mesmo tempo: só espera quem precisa da mesma.
 */
class DriveFolders(private val client: DriveClient, private val rootNames: List<String> = ROOT_NAMES) {
    private class Slot<T : Any> {
        private val mutex = Mutex()
        @Volatile private var value: T? = null

        suspend fun get(load: suspend () -> T): T = value ?: mutex.withLock { value ?: load().also { value = it } }
    }

    private class FolderId(val id: String, val isNew: Boolean)

    private val index = Slot<Map<String, Map<String, String>>>()
    private val ids = ConcurrentHashMap<List<String>, Slot<FolderId>>()
    private val folders = ConcurrentHashMap<List<String>, Slot<DriveFolder>>()

    suspend fun resolve(path: List<String>): DriveFolder {
        val key = path.toList()
        return folders.getOrPut(key) { Slot() }.get {
            val folder = folderId(key)
            DriveFolder(folder.id, if (folder.isNew) emptyList() else client.listChildren(folder.id))
        }
    }

    private suspend fun folderId(path: List<String>): FolderId = ids.getOrPut(path) { Slot() }.get {
        val name = path.lastOrNull() ?: rootNames.first()
        val parent = if (path.isEmpty()) null else folderId(path.dropLast(1))
        val existing = when {
            parent == null -> client.findBackupRoot(rootNames)
            parent.isNew -> null
            else -> existingFolders()[parent.id]?.get(name)
        }
        if (existing != null) FolderId(existing, false) else FolderId(client.createFolder(name, parent?.id), true)
    }

    /** Pasta mãe -> nome -> id, de todas as pastas criadas pelo app. */
    private suspend fun existingFolders() = index.get {
        client.listFolders().groupBy { it.parentId.orEmpty() }
            .mapValues { (_, list) -> list.asReversed().associate { it.name to it.id } }
    }
}
