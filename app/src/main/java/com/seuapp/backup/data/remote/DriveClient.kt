package com.seuapp.backup.data.remote

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

interface TokenProvider {
    suspend fun token(): String
    suspend fun invalidate(token: String)
}

data class RemoteFile(val id: String, val name: String, val md5: String?, val isFolder: Boolean = false)

class UploadSource(
    val name: String,
    val mimeType: String,
    val size: Long,
    val lastModified: Long,
    val open: () -> InputStream
)

/** Chamadas à API do Google Drive v3. Não depende do Android, para poder ser testada na JVM. */
class DriveClient(
    private val tokens: TokenProvider,
    private val baseUrl: String = "https://www.googleapis.com",
    private val chunkSize: Int = 8 * 1024 * 1024,
    private val retryDelayMs: Long = 1_000
) {
    init {
        require(chunkSize % CHUNK_MULTIPLE == 0) { "O Drive exige blocos múltiplos de 256 KB" }
    }

    private val http = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(90, TimeUnit.SECONDS)
        .followRedirects(false) // 308 é resposta normal do upload resumível
        .build()

    // ---------- Pastas ----------

    suspend fun findRootFolder(name: String): String? {
        val safeName = name.replace("\\", "\\\\").replace("'", "\\'")
        return list("name = '$safeName' and mimeType = '$FOLDER_MIME' and 'root' in parents and trashed = false")
            .firstOrNull()?.id
    }

    suspend fun listChildren(folderId: String): List<RemoteFile> =
        list("'$folderId' in parents and trashed = false")

    suspend fun createFolder(name: String, parentId: String?): String {
        val meta = JSONObject().put("name", name).put("mimeType", FOLDER_MIME)
        if (parentId != null) meta.put("parents", JSONArray().put(parentId))
        val url = "$baseUrl/drive/v3/files".toHttpUrl().newBuilder().addQueryParameter("fields", "id").build()
        return authorized({ Request.Builder().url(url).post(meta.toBody()) }) { json(it).getString("id") }
    }

    private suspend fun list(query: String): List<RemoteFile> {
        val result = mutableListOf<RemoteFile>()
        var pageToken: String? = null
        do {
            val url = "$baseUrl/drive/v3/files".toHttpUrl().newBuilder()
                .addQueryParameter("q", query)
                .addQueryParameter("fields", "nextPageToken,files(id,name,md5Checksum,mimeType)")
                .addQueryParameter("orderBy", "createdTime")
                .addQueryParameter("pageSize", "1000")
                .apply { pageToken?.let { addQueryParameter("pageToken", it) } }
                .build()
            val page = authorized({ Request.Builder().url(url).get() }) { json(it) }
            val files = page.optJSONArray("files") ?: JSONArray()
            for (i in 0 until files.length()) result += files.getJSONObject(i).toRemoteFile()
            pageToken = page.optString("nextPageToken").ifEmpty { null }
        } while (pageToken != null)
        return result
    }

    // ---------- Upload resumível ----------

    /**
     * Envia o arquivo em blocos e devolve o que ficou no Drive.
     * [existingId] atualiza um arquivo que já está lá (o Drive guarda a versão anterior no histórico).
     * [resumeSession] continua um envio interrompido. [onProgress] recebe a sessão e os bytes confirmados.
     */
    suspend fun upload(
        source: UploadSource,
        parentId: String,
        existingId: String?,
        resumeSession: String?,
        onProgress: suspend (session: String, sent: Long) -> Unit
    ): RemoteFile = withContext(Dispatchers.IO) {
        var session = resumeSession
        var offset = 0L

        if (session != null) {
            when (val state = queryStatus(session, source.size)) {
                is UploadState.Done -> return@withContext state.file
                is UploadState.Partial -> offset = state.offset
                UploadState.Expired -> session = null
            }
        }
        val active = session ?: createSession(source, parentId, existingId)
        onProgress(active, offset)

        if (source.size == 0L) {
            val request = Request.Builder().url(active).put(EMPTY_BODY).build()
            return@withContext when (val state = retrying { uploadState(request) }) {
                is UploadState.Done -> state.file
                else -> throw TransientDriveException("O Drive não confirmou o arquivo vazio")
            }
        }

        val buffer = ByteArray(minOf(chunkSize.toLong(), source.size).toInt())
        var failures = 0
        while (true) {
            // Cada volta abre o arquivo a partir do ponto que o Drive confirmou
            val input = source.open()
            try {
                input.skipFully(offset)
                var inSync = true
                while (inSync) {
                    val wanted = minOf(buffer.size.toLong(), source.size - offset).toInt()
                    if (wanted <= 0) throw TransientDriveException("O Drive não confirmou o fim do envio")
                    if (input.readFully(buffer, wanted) < wanted) throw FileChangedException()

                    val request = Request.Builder().url(active)
                        .header("Content-Range", "bytes $offset-${offset + wanted - 1}/${source.size}")
                        .put(buffer.toRequestBody(source.mimeType.toMediaTypeOrNull(), 0, wanted))
                        .build()

                    var failed = false
                    val state = try {
                        uploadState(request)
                    } catch (e: TransientDriveException) {
                        if (++failures > MAX_RETRIES) throw e
                        delay(backoff(failures))
                        failed = true
                        queryStatus(active, source.size)
                    }
                    when (state) {
                        is UploadState.Done -> return@withContext state.file
                        UploadState.Expired -> throw TransientDriveException("A sessão de envio expirou")
                        is UploadState.Partial -> {
                            if (state.offset != offset + wanted) inSync = false
                            if (state.offset > offset) {
                                failures = 0
                            } else if (!failed && ++failures > MAX_RETRIES) {
                                throw TransientDriveException("O envio não avançou")
                            }
                            offset = state.offset
                            onProgress(active, offset)
                        }
                    }
                }
            } finally {
                input.close()
            }
        }
        @Suppress("UNREACHABLE_CODE")
        error("inalcançável")
    }

    private suspend fun createSession(source: UploadSource, parentId: String, existingId: String?): String {
        val meta = JSONObject()
        if (source.lastModified > 0) {
            meta.put("modifiedTime", Instant.ofEpochMilli(source.lastModified).toString())
        }
        if (existingId == null) {
            meta.put("name", source.name).put("parents", JSONArray().put(parentId))
        }
        val path = if (existingId == null) "files" else "files/$existingId"
        val url = "$baseUrl/upload/drive/v3/$path".toHttpUrl().newBuilder()
            .addQueryParameter("uploadType", "resumable")
            .addQueryParameter("fields", "id,name,md5Checksum,mimeType")
            .build()
        return authorized({
            Request.Builder().url(url)
                .header("X-Upload-Content-Type", source.mimeType)
                .header("X-Upload-Content-Length", source.size.toString())
                .method(if (existingId == null) "POST" else "PATCH", meta.toBody())
        }) { it.header("Location") ?: throw TransientDriveException("O Drive não abriu a sessão de envio") }
    }

    private suspend fun queryStatus(session: String, size: Long): UploadState = retrying {
        uploadState(
            Request.Builder().url(session).header("Content-Range", "bytes */$size").put(EMPTY_BODY).build()
        )
    }

    private suspend fun uploadState(request: Request): UploadState = execute(request) { response ->
        when (response.code) {
            200, 201 -> UploadState.Done(json(response).toRemoteFile())
            308 -> UploadState.Partial(
                response.header("Range")?.substringAfterLast('-')?.toLongOrNull()?.plus(1) ?: 0L
            )
            401, 404, 410 -> UploadState.Expired
            else -> throw errorFor(response)
        }
    }

    private sealed interface UploadState {
        data class Done(val file: RemoteFile) : UploadState
        data class Partial(val offset: Long) : UploadState
        data object Expired : UploadState
    }

    // ---------- HTTP ----------

    private suspend fun <T> authorized(build: () -> Request.Builder, parse: (Response) -> T): T {
        var renewed = false
        while (true) {
            val token = tokens.token()
            val result = retrying {
                execute(build().header("Authorization", "Bearer $token").build()) { response ->
                    when {
                        response.isSuccessful -> Result.success(parse(response))
                        response.code == 401 -> null
                        else -> throw errorFor(response)
                    }
                }
            }
            if (result != null) return result.getOrThrow()
            tokens.invalidate(token)
            if (renewed) throw DriveAuthException()
            renewed = true
        }
    }

    private suspend fun <T> retrying(block: suspend () -> T): T {
        var failures = 0
        while (true) {
            try {
                return block()
            } catch (e: TransientDriveException) {
                if (++failures > MAX_RETRIES) throw e
                delay(backoff(failures))
            }
        }
    }

    private fun backoff(failures: Int) = retryDelayMs shl (failures - 1)

    /** Executa a chamada sem bloquear e aborta a conexão se o backup for cancelado. */
    private suspend fun <T> execute(request: Request, parse: (Response) -> T): T = withContext(Dispatchers.IO) {
        try {
            val response = suspendCancellableCoroutine<Response> { cont ->
                val call = http.newCall(request)
                cont.invokeOnCancellation { call.cancel() }
                call.enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) = cont.resumeWithException(e)
                    override fun onResponse(call: Call, response: Response) =
                        cont.resume(response) { _, value, _ -> value.close() }
                })
            }
            response.use(parse)
        } catch (e: IOException) {
            throw TransientDriveException("Sem conexão com o Google Drive", e)
        } catch (e: JSONException) {
            throw TransientDriveException("Resposta inesperada do Google Drive", e)
        }
    }

    private fun errorFor(response: Response): Exception {
        val error = runCatching { JSONObject(response.body?.string().orEmpty()).getJSONObject("error") }.getOrNull()
        val reason = error?.optJSONArray("errors")?.optJSONObject(0)?.optString("reason").orEmpty()
        val code = response.code
        return when {
            code == 408 || code == 429 || code >= 500 || reason in RATE_LIMIT_REASONS ->
                TransientDriveException("Google Drive ocupado (HTTP $code)")
            reason == "storageQuotaExceeded" -> DriveQuotaException()
            reason == "accessNotConfigured" ->
                DriveApiException(code, "Ative a Google Drive API no Google Cloud Console")
            reason == "insufficientPermissions" || code == 401 -> DriveAuthException()
            else -> DriveApiException(code, "O Drive recusou (HTTP $code${if (reason.isEmpty()) "" else ", $reason"})")
        }
    }

    private fun json(response: Response) = JSONObject(response.body?.string().orEmpty())

    private fun JSONObject.toBody(): RequestBody = toString().toRequestBody(JSON_TYPE)

    private fun JSONObject.toRemoteFile() = RemoteFile(
        id = getString("id"),
        name = optString("name"),
        md5 = optString("md5Checksum").ifEmpty { null },
        isFolder = optString("mimeType") == FOLDER_MIME
    )

    companion object {
        const val CHUNK_MULTIPLE = 256 * 1024
        private const val MAX_RETRIES = 4
        private const val FOLDER_MIME = "application/vnd.google-apps.folder"
        private val JSON_TYPE = "application/json; charset=UTF-8".toMediaType()
        private val EMPTY_BODY = ByteArray(0).toRequestBody(null)
        private val RATE_LIMIT_REASONS = setOf("rateLimitExceeded", "userRateLimitExceeded")
    }
}

/** Uma leitura pode devolver menos do que o pedido; o Drive precisa do bloco completo. */
internal fun InputStream.readFully(buffer: ByteArray, count: Int): Int {
    var total = 0
    while (total < count) {
        val read = read(buffer, total, count - total)
        if (read < 0) break
        total += read
    }
    return total
}

internal fun InputStream.skipFully(count: Long) {
    var left = count
    while (left > 0) {
        val skipped = skip(left)
        if (skipped > 0) {
            left -= skipped
        } else {
            if (read() < 0) throw FileChangedException()
            left--
        }
    }
}
