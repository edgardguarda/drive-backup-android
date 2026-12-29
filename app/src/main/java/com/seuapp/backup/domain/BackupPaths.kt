package com.seuapp.backup.domain

/** Define onde cada pasta do celular fica no Drive, sem misturar aparelhos nem cartão SD. */
object BackupPaths {

    fun deviceFolder(model: String, androidId: String?): String {
        val suffix = androidId?.takeLast(4)?.takeIf { it.isNotBlank() }
        return clean(if (suffix == null) model else "$model ($suffix)")
    }

    /** Ex.: "primary:DCIM/Camera" vira [Armazenamento interno, DCIM, Camera]. */
    fun rootSegments(authority: String?, treeDocumentId: String, displayName: String?): List<String> {
        if (authority == EXTERNAL_STORAGE && ':' in treeDocumentId) {
            val volume = when (val id = treeDocumentId.substringBefore(':')) {
                "primary" -> "Armazenamento interno"
                "home" -> return listOf("Armazenamento interno", "Documents") + split(treeDocumentId)
                else -> "Cartão SD $id"
            }
            return listOf(volume) + split(treeDocumentId)
        }
        val tag = "%04x".format("$authority/$treeDocumentId".hashCode() and 0xffff)
        return listOf(clean("${displayName ?: "Pasta"} ($tag)"))
    }

    /** Mesma estrutura do seletor do Android, a partir do caminho: /storage/emulated/0/DCIM. */
    fun fileSegments(path: String): List<String> {
        val parts = path.split('/').filter { it.isNotBlank() }
        val (volume, rest) = when {
            parts.take(2) == listOf("storage", "emulated") -> "Armazenamento interno" to parts.drop(3)
            parts.firstOrNull() == "storage" && parts.size >= 2 -> "Cartão SD ${parts[1]}" to parts.drop(2)
            else -> "Outros" to parts
        }
        return listOf(volume) + rest
    }

    fun isInside(child: List<String>, parent: List<String>) =
        child.size >= parent.size && child.subList(0, parent.size) == parent

    /** Pastas que o Android bloqueia, ocultas (cache e lixeira) e o que o próprio app restaurou. */
    fun shouldSkipFolder(segments: List<String>): Boolean =
        segments.last().startsWith(".") || segments.drop(1) in SKIPPED

    fun label(authority: String?, treeDocumentId: String): String {
        val segments = rootSegments(authority, treeDocumentId, null)
        return if (authority == EXTERNAL_STORAGE) segments.drop(1).ifEmpty { segments }.joinToString("/")
        else treeDocumentId.substringAfterLast('/').substringAfterLast(':')
    }

    /** Miniaturas, lixeira da galeria e arquivos ainda sendo gravados não precisam de backup. */
    fun shouldSkip(name: String): Boolean =
        name == ".thumbnails" || name == ".nomedia" || name.startsWith(".trash") || name.startsWith(".pending-")

    private fun split(id: String) = id.substringAfter(':').split('/').filter { it.isNotBlank() }

    private fun clean(name: String) = name.replace('/', '-').trim()

    private val SKIPPED = setOf(
        listOf("Android", "data"), listOf("Android", "obb"), listOf("Download", RestorePaths.FOLDER)
    )

    const val EXTERNAL_STORAGE = "com.android.externalstorage.documents"
}
