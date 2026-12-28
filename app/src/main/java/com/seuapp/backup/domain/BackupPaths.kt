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

    const val EXTERNAL_STORAGE = "com.android.externalstorage.documents"
}
