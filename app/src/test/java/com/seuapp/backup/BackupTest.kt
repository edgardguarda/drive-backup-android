package com.seuapp.backup

import com.seuapp.backup.data.remote.DriveAuthException
import com.seuapp.backup.data.remote.DriveClient
import com.seuapp.backup.data.remote.DriveFolders
import com.seuapp.backup.data.remote.DriveQuotaException
import com.seuapp.backup.data.remote.FileChangedException
import com.seuapp.backup.data.remote.TokenProvider
import com.seuapp.backup.data.remote.TransientDriveException
import com.seuapp.backup.data.remote.UploadSource
import com.seuapp.backup.domain.BackupPaths
import com.seuapp.backup.data.local.BackupFileEntity
import com.seuapp.backup.domain.FileBackup
import com.seuapp.backup.domain.UploadQueues
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream
import kotlin.random.Random

class BackupTest {
    private val drive = FakeDrive()
    private var token = "token-1"
    private var renewed = "token-1"
    private val tokens = object : TokenProvider {
        override suspend fun token() = token
        override suspend fun invalidate(token: String) { this@BackupTest.token = renewed }
    }
    private val folder = listOf("Celular", "Armazenamento interno", "DCIM")

    @Before fun start() = drive.server.start()
    @After fun stop() = drive.server.shutdown()

    /** Uma instância nova equivale a uma nova execução do backup (ou ao app reinstalado). */
    private fun newRun(): FileBackup {
        val client = DriveClient(tokens, drive.server.url("/").toString().trimEnd('/'), retryDelayMs = 1)
        return FileBackup(client, DriveFolders(client), smallLimit = KB256)
    }

    /** Devolve no máximo 1000 bytes por leitura, como fazem alguns provedores de arquivos do Android. */
    private class Trickle(data: ByteArray) : ByteArrayInputStream(data) {
        override fun read(b: ByteArray, off: Int, len: Int) = super.read(b, off, minOf(len, 1000))
    }

    private fun source(data: ByteArray, name: String = "foto.jpg", open: () -> InputStream = { Trickle(data) }) =
        UploadSource(name, "image/jpeg", data.size.toLong(), 1_700_000_000_000, open)

    private fun send(data: ByteArray, run: FileBackup = newRun(), session: String? = null, path: List<String> = folder) =
        runBlocking { run.backup(source(data), path, session, onSession = { lastSession = it }) }

    private var lastSession: String? = null
    private val big = Random(1).nextBytes(KB256 * 3 + 12_345)
    private val stored get() = drive.files().getValue("GGdrive/Celular/Armazenamento interno/DCIM/foto.jpg").data

    @Test fun `mantem as subpastas e envia o grande em um fluxo so`() {
        send(big)
        assertArrayEquals(big, stored)
        assertEquals(1, drive.chunkRequests)
    }

    @Test fun `arquivo pequeno usa uma unica requisicao`() {
        val run = newRun()
        send(byteArrayOf(1, 2, 3), run)
        val before = drive.requests
        runBlocking { run.backup(source(byteArrayOf(9), "outra.jpg"), folder, null) }
        assertEquals(1, drive.requests - before)
    }

    @Test fun `resposta perdida nao duplica o arquivo pequeno`() {
        drive.loseNextAnswer = true
        send(byteArrayOf(1, 2, 3))
        assertEquals(1, drive.files().size)
        assertEquals(1, drive.uploads)
    }

    @Test fun `arquivo vazio e tamanho exato do bloco`() {
        send(ByteArray(0)); assertEquals(0, stored.size)
        val exact = Random(2).nextBytes(KB256 * 2)
        send(exact); assertArrayEquals(exact, stored)
    }

    @Test fun `arquivo igual nao sobe de novo nem depois de reinstalar`() {
        send(big); send(big)
        assertEquals(1, drive.uploads)
    }

    @Test fun `arquivo alterado atualiza o mesmo em vez de duplicar`() {
        val id = send(big).id
        val changed = big.copyOf().also { it[5]++ }
        assertEquals(id, send(changed).id)
        assertEquals(1, drive.files().size)
        assertArrayEquals(changed, stored)
    }

    @Test fun `mesmo nome em pastas diferentes nao se mistura`() {
        val run = newRun()
        send(big, run); send(byteArrayOf(1), run, path = listOf("Outro celular", "DCIM"))
        assertEquals(2, drive.files().size)
        assertArrayEquals(big, stored)
    }

    @Test fun `conexao cai no meio e o envio continua`() {
        drive.onChunk = { if (it <= 2) FakeDrive.dropped() else null }
        send(big)
        assertArrayEquals(big, stored)
        assertEquals(1, drive.uploads)
    }

    @Test fun `continua do ponto que o drive confirmou`() {
        drive.partialAccept = KB256 + 100L
        send(big)
        assertArrayEquals(big, stored)
        assertEquals(2, drive.chunkRequests)
    }

    @Test fun `retoma em outra execucao sem reenviar o que ja foi`() {
        drive.partialAccept = KB256 * 2L
        drive.onChunk = { if (it > 1) FakeDrive.error(503, "backendError") else null }
        assertThrows(TransientDriveException::class.java) { send(big) }
        drive.onChunk = { null }
        var bytes = 0L
        runBlocking { newRun().backup(source(big), folder, lastSession, onBytes = { bytes += it }) }
        assertEquals(big.size - KB256 * 2L, bytes)
        assertEquals(1, drive.uploads)
        assertArrayEquals(big, stored)
    }

    @Test fun `sessao vencida recomeca do zero`() {
        drive.onChunk = { FakeDrive.error(503, "backendError") }
        assertThrows(TransientDriveException::class.java) { send(big) }
        drive.onChunk = { null }
        drive.expireSessions()
        send(big, session = lastSession)
        assertArrayEquals(big, stored)
    }

    @Test fun `token vencido e renovado`() {
        drive.validToken = "token-2"; renewed = "token-2"
        send(big)
        assertArrayEquals(big, stored)
    }

    @Test fun `token recusado pede para reconectar`() {
        drive.validToken = "outro"
        assertThrows(DriveAuthException::class.java) { send(big) }
    }

    @Test fun `drive cheio tem erro proprio`() {
        drive.createError = FakeDrive.error(403, "storageQuotaExceeded")
        assertThrows(DriveQuotaException::class.java) { send(big) }
    }

    @Test fun `arquivo que encolheu durante o envio`() {
        val src = UploadSource("foto.jpg", "image/jpeg", big.size.toLong(), 0) { Trickle(big.copyOf(KB256 + 10)) }
        assertThrows(FileChangedException::class.java) {
            runBlocking { newRun().backup(src, folder, null) }
        }
    }

    @Test fun `arquivo que sumiu do celular nao parece falha de rede`() {
        val src = UploadSource("foto.jpg", "image/jpeg", big.size.toLong(), 0) { throw java.io.FileNotFoundException() }
        assertThrows(java.io.FileNotFoundException::class.java) { runBlocking { newRun().backup(src, folder, null) } }
    }

    @Test fun `quem ja tinha a pasta DriveBackup continua nela`() {
        val old = drive.add("DriveBackup", "root", true)
        send(big)
        assertEquals(old.id, drive.nodes.values.first { it.name == "Celular" }.parent)
        assertTrue(drive.nodes.values.none { it.name == "GGdrive" })
    }

    @Test fun `nao envia o arquivo para um endereco que nao e do google`() {
        drive.sessionHost = "https://malicioso.example/session"
        assertThrows(TransientDriveException::class.java) { send(big) }
        assertEquals(0, drive.chunkRequests)
    }

    @Test fun `espera quando o drive pede para ir mais devagar`() {
        drive.rateLimits = 7
        send(byteArrayOf(1, 2, 3))
        assertEquals(1, drive.files().size)
    }

    @Test fun `espaco livre e conta ilimitada`() = runBlocking {
        val client = DriveClient(tokens, drive.server.url("/").toString().trimEnd('/'), retryDelayMs = 1)
        assertEquals(null, client.account().free)
        drive.limit = 1000
        assertEquals(900L, client.account().free)
    }

    @Test fun `fila leva o importante e recente antes e separa grandes de pequenos`() {
        fun f(path: String, type: String, size: Long, time: Long) = BackupFileEntity(path, path, path, type, size, time)
        val queues = UploadQueues(listOf(
            f("M/app/lixo.version", "application/octet-stream", 6, 99),
            f("M/DCIM/antiga.jpg", "image/jpeg", 10, 1), f("M/DCIM/nova.jpg", "image/jpeg", 10, 9),
            f("M/Download/nota.pdf", "application/pdf", 10, 5), f("M/DCIM/v.mp4", "video/mp4", 9_000_000, 3)
        ))
        assertEquals("M/DCIM/v.mp4", queues.next(true)!!.uriString)
        val rest = generateSequence { queues.next(true) }.map { it.uriString }.toList()
        assertEquals(listOf("M/DCIM/nova.jpg", "M/DCIM/antiga.jpg", "M/Download/nota.pdf", "M/app/lixo.version"), rest)
    }

    @Test fun `envios simultaneos criam cada pasta uma vez`() = runBlocking {
        val run = newRun()
        (1..30).map { i ->
            async { run.backup(source(byteArrayOf(i.toByte()), "f$i.jpg"), folder + "sub${i % 3}", null) }
        }.awaitAll()
        assertEquals(30, drive.files().size)
        assertEquals(7, drive.nodes.values.count { it.folder })
    }

    @Test fun `caminhos separam cartao SD e memoria interna`() {
        val ext = BackupPaths.EXTERNAL_STORAGE
        assertEquals(listOf("Armazenamento interno", "DCIM", "Camera"), BackupPaths.rootSegments(ext, "primary:DCIM/Camera", "Camera"))
        assertEquals(listOf("Cartão SD 1A2B-3C4D", "DCIM"), BackupPaths.rootSegments(ext, "1A2B-3C4D:DCIM", "DCIM"))
        assertEquals("DCIM/Camera", BackupPaths.label(ext, "primary:DCIM/Camera"))
        assertEquals("Galaxy S23 (9f3c)", BackupPaths.deviceFolder("Galaxy S23", "abcd9f3c"))
        assertEquals(listOf("Armazenamento interno", "Download"), BackupPaths.fileSegments("/storage/emulated/0/Download"))
        assertEquals(listOf("Cartão SD 1A2B-3C4D", "DCIM"), BackupPaths.fileSegments("/storage/1A2B-3C4D/DCIM"))
        assertTrue(BackupPaths.shouldSkipFolder(BackupPaths.fileSegments("/storage/emulated/0/Android/data")))
        assertTrue(!BackupPaths.shouldSkipFolder(BackupPaths.fileSegments("/storage/emulated/0/Android/media")))
        assertTrue(BackupPaths.shouldSkip(".trashed-123-foto.jpg"))
    }

    private companion object { const val KB256 = 256 * 1024 }
}
