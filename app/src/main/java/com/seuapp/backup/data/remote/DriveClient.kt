package com.seuapp.backup.data.remote

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

interface TokenProvider {
    suspend fun token(): String
    suspend fun invalidate(token: String)
}

data class RemoteFile(
    val id: String,
    val name: String,
    val md5: String?,
    val isFolder: Boolean = false,
    val parentId: String? = null,
    val size: Long = 0,
    val modifiedAt: Long = 0
)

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
    private val retryDelayMs: Long = 1_000,
    private val limiter: WriteLimiter = WriteLimiter()
) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .writeTimeout(90, TimeUnit.SECONDS)
        // Uma conexão por envio: no HTTP/2 todos dividiriam a mesma e ficariam mais lentos
        .protocols(listOf(Protocol.HTTP_1_1))
        .dispatcher(Dispatcher().apply { maxRequestsPerHost = MAX_CONNECTIONS })
        .connectionPool(ConnectionPool(MAX_CONNECTIONS, 2, TimeUnit.MINUTES))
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

    /** Todas as pastas criadas pelo app, em poucas consultas. */
    suspend fun listFolders(): List<RemoteFile> = list("mimeType = '$FOLDER_MIME' and trashed = false")

    /** Conta conectada e o espaço dela. */
    suspend fun account(): DriveAccount {
        val url = "$baseUrl/drive/v3/about".toHttpUrl().newBuilder()
            .addQueryParameter("fields", "user(emailAddress),storageQuota(limit,usage)").build()
        val about = authorized({ Request.Builder().url(url).get() }) { json(it) }
        val quota = about.optJSONObject("storageQuota")
        return DriveAccount(
            email = about.optJSONObject("user")?.optString("emailAddress").orEmpty(),
            used = quota?.optString("usage")?.toLongOrNull() ?: 0L,
            limit = quota?.optString("limit")?.toLongOrNull()
        )
    }

    /** Baixa para [target], continuando do ponto em que uma tentativa anterior parou. */
    suspend fun download(id: String, target: File, onBytes: (Long) -> Unit) {
        val url = "$baseUrl/drive/v3/files".toHttpUrl().newBuilder().addPathSegment(id)
            .addQueryParameter("alt", "media").build()
        val job = currentCoroutineContext()[Job]
        var counted = 0L
        authorized({
            val have = target.length()
            Request.Builder().url(url).get().apply { if (have > 0) header("Range", "bytes=$have-") }
        }, accept = setOf(416)) { response ->
            if (response.code == 416) return@authorized // já estava completo
            val resuming = response.code == 206
            val start = if (resuming) target.length() else 0L
            if (start > counted) { onBytes(start - counted); counted = start }
            response.body!!.byteStream().use { input ->
                FileOutputStream(target, resuming).use { output ->
                    val buffer = ByteArray(128 * 1024)
                    var position = start
                    while (true) {
                        job?.ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        position += read
                        // Numa nova tentativa, não conta duas vezes o mesmo trecho
                        if (position > counted) { onBytes(position - counted); counted = position }
                    }
                }
            }
        }
    }

    /** Retira no Google o acesso que a pessoa deu ao app. */
    suspend fun revokeAccess(revokeUrl: String = "https://oauth2.googleapis.com/revoke") {
        val body = FormBody.Builder().add("token", tokens.token()).build()
        execute(Request.Builder().url(revokeUrl).post(body).build()) { response ->
            // 400: o token já não valia
            if (!response.isSuccessful && response.code != 400) throw errorFor(response)
        }
    }

    suspend fun createFolder(name: String, parentId: String?): String {
        val meta = JSONObject().put("name", name).put("mimeType", FOLDER_MIME)
        if (parentId != null) meta.put("parents", JSONArray().put(parentId))
        val url = "$baseUrl/drive/v3/files".toHttpUrl().newBuilder().addQueryParameter("fields", "id").build()
        return writing { authorized({ Request.Builder().url(url).post(meta.toBody()) }, retry = false) { json(it).getString("id") } }
    }

    private suspend fun list(query: String): List<RemoteFile> {
        val result = mutableListOf<RemoteFile>()
        var pageToken: String? = null
        do {
            val url = "$baseUrl/drive/v3/files".toHttpUrl().newBuilder()
                .addQueryParameter("q", query)
                .addQueryParameter("fields", "nextPageToken,files(id,name,md5Checksum,mimeType,parents,size,modifiedTime)")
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

    // ---------- Upload ----------

    /** Arquivo pequeno: dados e nome em uma única requisição, sem abrir sessão. */
    suspend fun uploadSmall(source: UploadSource, data: ByteArray, md5: String, parentId: String, existingId: String?): RemoteFile {
        val body = MultipartBody.Builder().setType(RELATED)
            .addPart(metadata(source, parentId, existingId).toBody())
            .addPart(data.toRequestBody(mediaType(source.mimeType)))
            .build().sentOnce()
        // A resposta pode ter se perdido depois de o Drive gravar: confere antes de criar outro igual
        val alreadySaved: suspend () -> RemoteFile? = {
            if (existingId != null) null
            else listChildren(parentId).firstOrNull { it.name == source.name && it.md5 == md5 }
        }
        return writing(alreadySaved) {
            authorized({ uploadRequest("multipart", existingId, body) }, retry = false) { json(it).toRemoteFile() }
        }
    }

    /** Cria algo no Drive respeitando o ritmo que ele aceita. */
    private suspend fun <T : Any> writing(recover: suspend () -> T? = { null }, block: suspend () -> T): T {
        var failures = 0
        var refusals = 0
        while (true) {
            limiter.await()
            try {
                return block().also { limiter.success() }
            } catch (e: TransientDriveException) {
                if (e.rateLimited) {
                    // Recusado antes de gravar: basta esperar a vez
                    if (++refusals > MAX_REFUSALS) throw e
                    limiter.slowDown()
                    delay(backoff(minOf(refusals, 5)))
                } else {
                    if (++failures > MAX_RETRIES) throw e
                    delay(backoff(failures))
                    recover()?.let { return it }
                }
            }
        }
    }

    /** Impede o OkHttp de repetir o envio por conta própria, o que criaria arquivos duplicados. */
    private fun RequestBody.sentOnce(): RequestBody = let { body ->
        object : RequestBody() {
            override fun contentType() = body.contentType()
            override fun contentLength() = body.contentLength()
            override fun writeTo(sink: BufferedSink) = body.writeTo(sink)
            override fun isOneShot() = true
        }
    }

    class Uploaded(val file: RemoteFile, val sentMd5: String?)

    /**
     * Arquivo grande: envia direto do disco em um fluxo contínuo. Se a conexão cair, pergunta ao Drive
     * até onde chegou e continua dali. [resumeSession] retoma um envio de outra execução.
     */
    suspend fun uploadLarge(
        source: UploadSource,
        parentId: String,
        existingId: String?,
        resumeSession: String?,
        onSession: suspend (String) -> Unit,
        onBytes: (Long) -> Unit
    ): Uploaded {
        var offset = 0L
        var session = resumeSession
        if (session != null && !isDriveAddress(session)) session = null
        if (session != null) {
            when (val state = queryStatus(session, source.size)) {
                is UploadState.Done -> return Uploaded(state.file, null)
                is UploadState.Partial -> offset = state.offset
                UploadState.Expired -> session = null
            }
        }
        val active = session ?: createSession(source, parentId, existingId).also { onSession(it) }
        var failures = 0
        while (true) {
            if (offset >= source.size) throw TransientDriveException("O Drive não confirmou o fim do envio")
            val body = FileBody(source, offset, mediaType(source.mimeType), onBytes)
            val request = Request.Builder().url(active)
                .header("Content-Range", "bytes $offset-${source.size - 1}/${source.size}")
                .put(body).build()
            val state = try {
                uploadState(request)
            } catch (e: TransientDriveException) {
                if (failures >= MAX_RETRIES) throw e
                delay(backoff(failures + 1))
                queryStatus(active, source.size)
            }
            when (state) {
                is UploadState.Done -> return Uploaded(state.file, body.md5OrNull())
                UploadState.Expired -> throw TransientDriveException("A sessão de envio expirou")
                is UploadState.Partial -> {
                    if (state.offset > offset) failures = 0
                    else if (++failures > MAX_RETRIES) throw TransientDriveException("O envio não avançou")
                    offset = state.offset
                }
            }
        }
    }

    /** Lê o arquivo enquanto envia, sem carregá-lo na memória, e calcula o MD5 no caminho. */
    private class FileBody(
        private val source: UploadSource,
        private val offset: Long,
        private val type: MediaType,
        private val onBytes: (Long) -> Unit
    ) : RequestBody() {
        private val digest = if (offset == 0L) MessageDigest.getInstance("MD5") else null
        @Volatile private var complete = false
        /** Problema no arquivo do celular, para não ser confundido com falha de rede. */
        @Volatile var localError: Exception? = null

        override fun contentType() = type
        override fun contentLength() = source.size - offset
        override fun isOneShot() = true

        override fun writeTo(sink: BufferedSink) {
            val input = local { source.open().also { it.skipFully(offset) } }
            input.use {
                val buffer = ByteArray(128 * 1024)
                var left = contentLength()
                while (left > 0) {
                    val read = local {
                        val count = it.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
                        if (count < 0) throw FileChangedException()
                        count
                    }
                    digest?.update(buffer, 0, read)
                    sink.write(buffer, 0, read)
                    left -= read
                    onBytes(read.toLong())
                }
            }
            complete = true
        }

        fun md5OrNull() = if (complete) digest?.digest()?.toHex() else null

        private inline fun <T> local(block: () -> T): T = try {
            block()
        } catch (e: Exception) {
            localError = e
            throw IOException("Falha ao ler o arquivo", e)
        }
    }

    private fun metadata(source: UploadSource, parentId: String, existingId: String?) = JSONObject().apply {
        if (source.lastModified > 0) put("modifiedTime", Instant.ofEpochMilli(source.lastModified).toString())
        if (existingId == null) put("name", source.name).put("parents", JSONArray().put(parentId))
    }

    private fun uploadRequest(type: String, existingId: String?, body: RequestBody): Request.Builder {
        val path = if (existingId == null) "files" else "files/$existingId"
        val url = "$baseUrl/upload/drive/v3/$path".toHttpUrl().newBuilder()
            .addQueryParameter("uploadType", type)
            .addQueryParameter("fields", "id,name,md5Checksum,mimeType")
            .build()
        return Request.Builder().url(url).method(if (existingId == null) "POST" else "PATCH", body)
    }

    private suspend fun createSession(source: UploadSource, parentId: String, existingId: String?): String =
        writing {
            authorized({
                uploadRequest("resumable", existingId, metadata(source, parentId, existingId).toBody())
                    .header("X-Upload-Content-Type", mediaType(source.mimeType).toString())
                    .header("X-Upload-Content-Length", source.size.toString())
            }, retry = false) {
                it.header("Location")?.takeIf(::isDriveAddress)
                    ?: throw TransientDriveException("O Drive não abriu a sessão de envio")
            }
        }

    /** O endereço da sessão dá acesso ao envio: só aceita os do próprio Google, por conexão segura. */
    private fun isDriveAddress(address: String): Boolean {
        val url = address.toHttpUrlOrNull() ?: return false
        val base = baseUrl.toHttpUrl()
        return url.scheme == base.scheme && (url.host == base.host || url.host.endsWith(".googleapis.com"))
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

    private suspend fun <T> authorized(build: () -> Request.Builder, retry: Boolean = true, accept: Set<Int> = emptySet(), parse: (Response) -> T): T {
        var renewed = false
        while (true) {
            val token = tokens.token()
            val attempt = suspend {
                execute(build().header("Authorization", "Bearer $token").build()) { response ->
                    when {
                        response.isSuccessful || response.code in accept -> Result.success(parse(response))
                        response.code == 401 -> null
                        else -> throw errorFor(response)
                    }
                }
            }
            val result = if (retry) retrying(attempt) else attempt()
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
            (request.body as? FileBody)?.localError?.let { throw it }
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
            code == 429 || reason in RATE_LIMIT_REASONS ->
                TransientDriveException("Google Drive pediu para ir mais devagar", rateLimited = true)
            code == 408 || code >= 500 ->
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
        isFolder = optString("mimeType") == FOLDER_MIME,
        parentId = optJSONArray("parents")?.optString(0),
        size = optString("size").toLongOrNull() ?: 0L,
        modifiedAt = runCatching { Instant.parse(optString("modifiedTime")).toEpochMilli() }.getOrDefault(0L)
    )

    companion object {
        private const val MAX_CONNECTIONS = 20
        private const val MAX_REFUSALS = 12
        private const val MAX_RETRIES = 4
        private const val FOLDER_MIME = "application/vnd.google-apps.folder"
        private val JSON_TYPE = "application/json; charset=UTF-8".toMediaType()
        private val RELATED = "multipart/related".toMediaType()
        private val BINARY = "application/octet-stream".toMediaType()
        private fun mediaType(type: String) = type.toMediaTypeOrNull() ?: BINARY
        private val EMPTY_BODY = ByteArray(0).toRequestBody(null)
        private val RATE_LIMIT_REASONS = setOf("rateLimitExceeded", "userRateLimitExceeded")
    }
}

internal fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }

/** Uma leitura pode devolver menos do que o pedido. */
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
