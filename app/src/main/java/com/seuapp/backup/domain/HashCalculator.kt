package com.seuapp.backup.domain

import android.content.ContentResolver
import android.net.Uri
import java.security.MessageDigest

object HashCalculator {
    private const val BUFFER_SIZE = 64 * 1024 // 64 KB

    fun calculateMd5(contentResolver: ContentResolver, uri: Uri): String {
        val digest = MessageDigest.getInstance("MD5")
        val buffer = ByteArray(BUFFER_SIZE)
        contentResolver.openInputStream(uri)?.use { input ->
            var read = input.read(buffer)
            while (read > 0) {
                digest.update(buffer, 0, read)
                read = input.read(buffer)
            }
        } ?: throw IllegalStateException("Não foi possível abrir o arquivo: $uri")

        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
