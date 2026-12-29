package com.seuapp.backup.domain

/** Tipos que a pessoa pode ligar ou desligar no backup. */
enum class FileKind(val label: String) {
    PHOTO("Fotos"), VIDEO("Vídeos"), AUDIO("Áudios"), DOCUMENT("Documentos"), OTHER("Outros");

    companion object {
        private val DOCUMENTS = setOf(
            "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "odt", "ods", "odp", "txt", "csv", "rtf", "epub",
            "zip", "rar", "7z", "vcf", "ics"
        )

        private val PHOTOS = setOf("jpg", "jpeg", "png", "gif", "webp", "heic", "heif", "bmp", "dng", "raw", "avif")
        private val VIDEOS = setOf("mp4", "3gp", "mkv", "webm", "mov", "avi", "m4v", "mts")
        private val AUDIOS = setOf("mp3", "m4a", "aac", "ogg", "opus", "wav", "flac", "amr", "mid")

        /** Usa o tipo informado pelo Android e, se ele não souber, a extensão. */
        fun of(name: String, mimeType: String): FileKind {
            val extension = name.substringAfterLast('.', "").lowercase()
            return when {
                mimeType.startsWith("image/") || extension in PHOTOS -> PHOTO
                mimeType.startsWith("video/") || extension in VIDEOS -> VIDEO
                mimeType.startsWith("audio/") || extension in AUDIOS -> AUDIO
                extension in DOCUMENTS -> DOCUMENT
                else -> OTHER
            }
        }
    }
}
