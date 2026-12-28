package com.seuapp.backup.data.remote

import android.content.ContentResolver
import android.net.Uri
import com.seuapp.backup.data.local.BackupDao
import com.seuapp.backup.data.local.BackupFileEntity
import com.seuapp.backup.data.local.BackupStatus
import com.seuapp.backup.domain.HashCalculator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class DriveUploadResult(
    val driveFileId: String,
    val md5Checksum: String?
)

class TransientUploadException(message: String, cause: Throwable? = null) : IOException(message, cause)

class DriveUploader(
    private val contentResolver: ContentResolver,
    private val dao: BackupDao
) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    companion object {
        private const val CHUNK_SIZE = 4 * 1024 * 1024 // 4 MB
        private const val DRIVE_UPLOAD_BASE = "https://www.googleapis.com/upload/drive/v3/files"
        private const val DRIVE_API_BASE = "https://www.googleapis.com/drive/v3/files"
        const val DEFAULT_BACKUP_FOLDER_NAME = "DriveBackup"
    }

    suspend fun getOrCreateBackupFolder(
        accessToken: String,
        folderName: String = DEFAULT_BACKUP_FOLDER_NAME
    ): String = withContext(Dispatchers.IO) {
        val query = "name = '$folderName' and mimeType = 'application/vnd.google-apps.folder' and trashed = false"
        val encoded = URLEncoder.encode(query, "UTF-8")
        val searchReq = Request.Builder()
            .url("$DRIVE_API_BASE?q=$encoded&fields=files(id,name)&pageSize=1")
            .header("Authorization", "Bearer $accessToken")
            .get()
            .build()

        client.newCall(searchReq).execute().use { response ->
            handleHttpErrors(response.code, response.message)
            val json = JSONObject(response.body?.string().orEmpty())
            val files = json.optJSONArray("files")
            if (files != null && files.length() > 0) {
                return@withContext files.getJSONObject(0).getString("id")
            }
        }

        val metadata = JSONObject().apply {
            put("name", folderName)
            put("mimeType", "application/vnd.google-apps.folder")
        }
        val createReq = Request.Builder()
            .url("$DRIVE_API_BASE?fields=id")
            .header("Authorization", "Bearer $accessToken")
            .post(metadata.toString().toRequestBody("application/json; charset=UTF-8".toMediaType()))
            .build()

        client.newCall(createReq).execute().use { response ->
            handleHttpErrors(response.code, response.message)
            val json = JSONObject(response.body?.string().orEmpty())
            return@withContext json.getString("id")
        }
    }

    suspend fun uploadFile(
        entity: BackupFileEntity,
        accessToken: String,
        targetFolderId: String?
    ): DriveUploadResult = withContext(Dispatchers.IO) {
        val uri = Uri.parse(entity.uriString)
        val localMd5 = entity.localMd5 ?: HashCalculator.calculateMd5(contentResolver, uri)

        var sessionUri = entity.uploadSessionUri
        var offset = entity.bytesUploaded

        if (sessionUri.isNullOrBlank()) {
            sessionUri = createResumableSession(entity, accessToken, targetFolderId)
            offset = 0L
            dao.updateProgress(entity.uriString, BackupStatus.UPLOADING, 0L, sessionUri)
        } else {
            offset = try {
                queryUploadedOffset(sessionUri, entity.sizeBytes)
            } catch (e: TransientUploadException) {
                // Sessão expirada: recria do zero
                sessionUri = createResumableSession(entity, accessToken, targetFolderId)
                dao.updateProgress(entity.uriString, BackupStatus.UPLOADING, 0L, sessionUri)
                0L
            }
        }

        val result = sendChunks(entity, uri, sessionUri, offset)

        if (result.md5Checksum != null && !result.md5Checksum.equals(localMd5, ignoreCase = true)) {
            dao.updateProgress(entity.uriString, BackupStatus.PENDING, 0L, null, "MD5 divergente")
            throw TransientUploadException("MD5 divergente: local=$localMd5 drive=${result.md5Checksum}")
        }

        dao.markUploaded(entity.uriString, result.driveFileId, localMd5)
        result
    }

    private fun createResumableSession(
        entity: BackupFileEntity,
        accessToken: String,
        targetFolderId: String?
    ): String {
        val metadata = JSONObject().apply {
            put("name", entity.displayName)
            if (targetFolderId != null) {
                put("parents", JSONArray().put(targetFolderId))
            }
        }
        val body = metadata.toString().toRequestBody("application/json; charset=UTF-8".toMediaType())

        val request = Request.Builder()
            .url("$DRIVE_UPLOAD_BASE?uploadType=resumable&fields=id,md5Checksum")
            .header("Authorization", "Bearer $accessToken")
            .header("X-Upload-Content-Type", entity.mimeType)
            .header("X-Upload-Content-Length", entity.sizeBytes.toString())
            .post(body)
            .build()

        client.newCall(request).execute().use { response ->
            handleHttpErrors(response.code, response.message)
            return response.header("Location")
                ?: throw IOException("Drive não retornou Location para sessão resumível")
        }
    }

    private fun queryUploadedOffset(sessionUri: String, totalSize: Long): Long {
        val request = Request.Builder()
            .url(sessionUri)
            .header("Content-Range", "bytes */$totalSize")
            .put(ByteArray(0).toRequestBody(null))
            .build()

        client.newCall(request).execute().use { response ->
            if (response.code == 308) {
                val range = response.header("Range") ?: return 0L
                val endByte = range.substringAfter("-").toLongOrNull() ?: return 0L
                return endByte + 1L
            }
            if (response.code == 404 || response.code == 410) {
                throw TransientUploadException("Sessão resumível expirada (${response.code})")
            }
            return 0L
        }
    }

    private suspend fun sendChunks(
        entity: BackupFileEntity,
        uri: Uri,
        sessionUri: String,
        startOffset: Long
    ): DriveUploadResult {
        val total = entity.sizeBytes
        var offset = startOffset
        val buffer = ByteArray(CHUNK_SIZE)

        contentResolver.openInputStream(uri)?.use { input ->
            var skipped = 0L
            while (skipped < offset) {
                val s = input.skip(offset - skipped)
                if (s <= 0) break
                skipped += s
            }

            while (offset < total || (total == 0L && offset == 0L)) {
                val read = if (total == 0L) 0 else input.read(buffer)
                if (read < 0) break

                val end = if (total == 0L) 0 else offset + read - 1
                val rangeHeader = if (total == 0L) "bytes */0" else "bytes $offset-$end/$total"
                val chunkBody = buffer.copyOf(read).toRequestBody(entity.mimeType.toMediaType())

                val request = Request.Builder()
                    .url(sessionUri)
                    .header("Content-Range", rangeHeader)
                    .put(chunkBody)
                    .build()

                client.newCall(request).execute().use { response ->
                    when (response.code) {
                        200, 201 -> {
                            val json = JSONObject(response.body?.string().orEmpty())
                            return DriveUploadResult(
                                driveFileId = json.getString("id"),
                                md5Checksum = json.optString("md5Checksum", null)
                            )
                        }
                        308 -> {
                            offset += read
                            dao.updateProgress(entity.uriString, BackupStatus.UPLOADING, offset, sessionUri)
                        }
                        else -> handleHttpErrors(response.code, response.message)
                    }
                }
                if (total == 0L) break
            }
        } ?: throw IOException("Não foi possível abrir stream de leitura para ${entity.uriString}")

        throw TransientUploadException("Upload terminou sem resposta final 200/201")
    }

    private fun handleHttpErrors(code: Int, message: String) {
        if (code in 200..299 || code == 308) return
        if (code == 429 || code in 500..599) {
            throw TransientUploadException("Erro temporário Drive HTTP $code: $message")
        }
        throw IOException("Erro permanente Drive HTTP $code: $message")
    }
}
