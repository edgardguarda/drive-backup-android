package com.seuapp.backup

import okhttp3.MultipartReader
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/** Google Drive simulado, com as regras do upload resumível que importam para o app. */
class FakeDrive : Dispatcher() {
    class Node(val id: String, var name: String, val parent: String, val folder: Boolean, var data: ByteArray = ByteArray(0))
    private class Session(val fileId: String?, val name: String?, val parent: String?, val size: Long, val data: Buffer = Buffer())

    val server = MockWebServer().also { it.dispatcher = this }
    val nodes = LinkedHashMap<String, Node>()
    private val sessions = HashMap<String, Session>()
    private var counter = 0
    var validToken = "token-1"
    var uploads = 0
    var chunkRequests = 0
    /** Ação para o n-ésimo bloco recebido (a partir de 1). */
    var onChunk: (Int) -> MockResponse? = { null }
    var requests = 0
    /** Grava o arquivo pequeno mas derruba a conexão antes de responder. */
    var loseNextAnswer = false
    /** Se definido, o Drive guarda só esta quantidade de bytes do próximo envio. */
    var partialAccept: Long? = null
    var createError: MockResponse? = null
    /** Quantas criações o Drive ainda vai recusar por excesso de ritmo. */
    var rateLimits = 0
    var limit: Long? = null
    var latencyMs = 0L
    var email = "eu@exemplo.com"
    /** Corta o próximo download depois desta quantidade de bytes. */
    var cutDownload: Int? = null
    var ranges = mutableListOf<String?>()
    var sessionHost: String? = null

    fun path(node: Node): String = (nodes[node.parent]?.let { path(it) + "/" } ?: "") + node.name
    fun files() = nodes.values.filter { !it.folder }.associate { path(it) to it }
    fun expireSessions() = sessions.clear()

    @Synchronized
    override fun dispatch(request: RecordedRequest): MockResponse {
        val url = request.requestUrl!!
        requests++
        if (url.encodedPath == "/session") return chunk(request, url.queryParameter("id")!!)
        if (request.getHeader("Authorization") != "Bearer $validToken") return MockResponse().setResponseCode(401)
        if (request.method != "GET" && rateLimits > 0) { rateLimits--; return error(403, "userRateLimitExceeded") }
        return when {
            url.encodedPath == "/drive/v3/about" -> ok(JSONObject().put("user", JSONObject().put("emailAddress", email)).put("storageQuota", JSONObject().put("usage", "100").apply { limit?.let { put("limit", "$it") } }))
            url.queryParameter("alt") == "media" -> media(request, url.pathSegments.last())
            url.encodedPath == "/drive/v3/files" && request.method == "GET" -> list(url.queryParameter("q")!!, url.queryParameter("pageToken"))
            url.encodedPath == "/drive/v3/files" -> {
                val meta = JSONObject(request.body.readUtf8())
                ok(json(add(meta.getString("name"), meta.optJSONArray("parents")?.getString(0) ?: "root", true)))
            }
            else -> {
                createError?.let { return it }
                if (url.queryParameter("uploadType") == "multipart") return small(request, url.pathSegments.last().takeIf { it != "files" })
                val meta = JSONObject(request.body.readUtf8())
                val fileId = url.pathSegments.last().takeIf { it != "files" }
                val id = "s${++counter}"
                sessions[id] = Session(fileId, meta.optString("name"), meta.optJSONArray("parents")?.getString(0),
                    request.getHeader("X-Upload-Content-Length")!!.toLong())
                uploads++
                MockResponse().setHeader("Location", sessionHost ?: server.url("/session?id=$id"))
            }
        }
    }

    private fun media(request: RecordedRequest, id: String): MockResponse {
        val data = nodes[id]!!.data
        val range = request.getHeader("Range")
        ranges += range
        val from = range?.removePrefix("bytes=")?.removeSuffix("-")?.toInt() ?: 0
        if (from >= data.size && data.isNotEmpty()) return MockResponse().setResponseCode(416)
        val body = Buffer().write(data, from, data.size - from)
        val response = MockResponse().setResponseCode(if (range == null) 200 else 206).setBody(body)
        cutDownload?.let {
            cutDownload = null
            // Promete tudo e entrega só uma parte
            return MockResponse().setResponseCode(200).setBody(Buffer().write(data, 0, it))
                .setHeader("Content-Length", data.size).setSocketPolicy(SocketPolicy.DISCONNECT_AT_END)
        }
        return response
    }

    private fun small(request: RecordedRequest, fileId: String?): MockResponse {
        val type = request.getHeader("Content-Type")!!
        check(type.startsWith("multipart/related"))
        val reader = MultipartReader(request.body, type.substringAfter("boundary="))
        val meta = JSONObject(reader.nextPart()!!.body.readUtf8())
        val data = reader.nextPart()!!.body.readByteArray()
        val node = fileId?.let { nodes[it]!! } ?: add(meta.getString("name"), meta.getJSONArray("parents").getString(0), false)
        node.data = data
        uploads++
        if (loseNextAnswer) { loseNextAnswer = false; return dropped() }
        return ok(json(node))
    }

    private fun chunk(request: RecordedRequest, id: String): MockResponse {
        val session = sessions[id] ?: return MockResponse().setResponseCode(404)
        val range = request.getHeader("Content-Range")
        if (range == null || range.startsWith("bytes */")) return state(id, session, finish = range == null)
        onChunk(++chunkRequests)?.let { return it }
        val (start, end) = range.removePrefix("bytes ").substringBefore('/').split('-').map { it.toLong() }
        val length = end - start + 1
        check(request.body.size == length) { "corpo não bate com Content-Range" }
        if (start != session.data.size) return MockResponse().setResponseCode(400)
        if (end + 1 != session.size && length % (256 * 1024) != 0L) return MockResponse().setResponseCode(400)
        session.data.write(request.body, partialAccept?.also { partialAccept = null } ?: length)
        return state(id, session, finish = false)
    }

    private fun state(id: String, session: Session, finish: Boolean): MockResponse {
        if (session.data.size < session.size || (session.size == 0L && !finish)) {
            return MockResponse().setResponseCode(308).apply {
                if (session.data.size > 0) setHeader("Range", "bytes=0-${session.data.size - 1}")
            }
        }
        val node = session.fileId?.let { nodes[it] } ?: add(session.name!!, session.parent!!, false)
        node.data = session.data.clone().readByteArray()
        return ok(json(node))
    }

    fun add(name: String, parent: String, folder: Boolean, data: ByteArray = ByteArray(0)): Node {
        val node = Node("n${++counter}", name, parent, folder, data)
        nodes[node.id] = node
        return node
    }

    /** Duas entradas por página, para exercitar a paginação. */
    private fun list(q: String, page: String?): MockResponse {
        val parent = Regex("'([^']+)' in parents").find(q)?.groupValues?.get(1)
        val onlyFolders = "mimeType =" in q
        val name = Regex("name = '([^']+)'").find(q)?.groupValues?.get(1)
        val all = nodes.values.filter { (parent == null || it.parent == parent) && (!onlyFolders || it.folder) && (name == null || it.name == name) }
        val from = page?.toInt() ?: 0
        val body = JSONObject().put("files", JSONArray(all.drop(from).take(2).map { json(it) }))
        if (from + 2 < all.size) body.put("nextPageToken", "${from + 2}")
        return ok(body)
    }

    private fun json(n: Node) = JSONObject().put("id", n.id).put("name", n.name).put("parents", JSONArray().put(n.parent))
        .put("mimeType", if (n.folder) "application/vnd.google-apps.folder" else "application/octet-stream")
        .apply { if (!n.folder) put("md5Checksum", md5(n.data)).put("size", "${n.data.size}").put("modifiedTime", "2023-11-14T22:13:20Z") }

    private fun ok(body: JSONObject) = MockResponse().setBody(body.toString()).setHeadersDelay(latencyMs, java.util.concurrent.TimeUnit.MILLISECONDS)

    companion object {
        fun md5(data: ByteArray) = MessageDigest.getInstance("MD5").digest(data).joinToString("") { "%02x".format(it) }
        fun error(code: Int, reason: String) = MockResponse().setResponseCode(code)
            .setBody("""{"error":{"errors":[{"reason":"$reason"}]}}""")
        fun dropped() = MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST)
    }
}
