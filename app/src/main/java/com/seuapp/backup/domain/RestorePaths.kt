package com.seuapp.backup.domain

import java.io.File

/** Decide onde gravar o que volta do Drive, sem deixar um nome malicioso escapar da pasta de destino. */
object RestorePaths {
    /** Dentro de Download. O backup ignora esta pasta, para não reenviar o que acabou de voltar. */
    const val FOLDER = "GGdrive"

    fun safeName(name: String): String {
        val clean = name.map { if (it in "/\\:*?\"<>|" || it.code < 32) '_' else it }.joinToString("").trim()
        return if (clean.isEmpty() || clean.all { it == '.' }) "_" else clean.take(200)
    }

    fun target(base: File, path: List<String>): File {
        val file = path.fold(base) { folder, name -> File(folder, safeName(name)) }
        require(file.canonicalPath.startsWith(base.canonicalPath + File.separator)) { "Destino inválido" }
        return file
    }

    /** foto.jpg -> foto (1).jpg, para nunca gravar por cima de outro arquivo. */
    fun available(file: File): File {
        if (!file.exists()) return file
        val name = file.nameWithoutExtension
        val extension = if (file.extension.isEmpty()) "" else ".${file.extension}"
        return generateSequence(1) { it + 1 }.map { File(file.parentFile, "$name ($it)$extension") }.first { !it.exists() }
    }
}
