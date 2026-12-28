package com.seuapp.backup.data.remote

/** Falha que tende a passar sozinha (rede, limite de requisições, erro 5xx). */
class TransientDriveException(message: String, cause: Throwable? = null, val rateLimited: Boolean = false) :
    Exception(message, cause)

/** O Drive recusou a operação e repetir não resolve. */
class DriveApiException(val code: Int, message: String) : Exception(message)

/** Não há mais espaço na conta Google. */
class DriveQuotaException : Exception("Sem espaço no Google Drive")

/** Este arquivo não cabe no espaço livre; outros menores ainda podem caber. */
class NoRoomException : Exception("Não cabe no espaço livre do Google Drive")

/** O usuário precisa abrir o app e autorizar o Drive de novo. */
class DriveAuthException(message: String = "Reconecte o Google Drive no app") : Exception(message)

/** O arquivo local mudou enquanto era enviado. */
class FileChangedException : Exception("O arquivo mudou durante o envio")
