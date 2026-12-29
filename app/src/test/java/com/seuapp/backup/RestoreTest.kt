package com.seuapp.backup

import com.seuapp.backup.data.remote.DriveClient
import com.seuapp.backup.data.remote.RemoteFile
import com.seuapp.backup.data.remote.TokenProvider
import com.seuapp.backup.domain.FileKind
import com.seuapp.backup.domain.FileRestore
import com.seuapp.backup.domain.RestorePaths
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.random.Random

class RestoreTest {
    @get:Rule val temp = TemporaryFolder()
    private val drive = FakeDrive()
    private val data = Random(7).nextBytes(700_000)
    private val base get() = File(temp.root, "GGdrive")

    @Before fun start() = drive.server.start()
    @After fun stop() = drive.server.shutdown()

    private fun restore() = FileRestore(
        DriveClient(object : TokenProvider {
            override suspend fun token() = "token-1"
            override suspend fun invalidate(token: String) = Unit
        }, drive.server.url("/").toString().trimEnd('/'), retryDelayMs = 1), base
    )

    private fun run(folder: FakeDrive.Node): List<File> = runBlocking {
        val restore = restore()
        restore.plan(RemoteFile(folder.id, folder.name, null, isFolder = true), listOf("Celular"))
            .map { restore.download(it) {} }
    }

    @Test fun `traz a pasta com subpastas conteudo e data`() {
        val dcim = drive.add("DCIM", "root", true)
        drive.add("a.jpg", dcim.id, false, data)
        drive.add("b.jpg", drive.add("Viagem", dcim.id, true).id, false, byteArrayOf(1, 2))
        drive.add("vazio.txt", dcim.id, false)
        assertEquals(3, run(dcim).size)
        val saved = File(base, "Celular/DCIM/a.jpg")
        assertArrayEquals(data, saved.readBytes())
        assertEquals(1_700_000_000_000, saved.lastModified())
        assertTrue(File(base, "Celular/DCIM/Viagem/b.jpg").exists())
    }

    @Test fun `continua do ponto em que a conexao caiu`() {
        val folder = drive.add("DCIM", "root", true)
        drive.add("a.jpg", folder.id, false, data)
        drive.cutDownload = 300_000
        assertArrayEquals(data, run(folder).single().readBytes())
        assertEquals(null, drive.ranges[0])
        assertTrue(drive.ranges[1]!!.startsWith("bytes="))
    }

    @Test fun `nao baixa de novo o que ja voltou nem substitui arquivo diferente`() {
        val folder = drive.add("DCIM", "root", true)
        val node = drive.add("a.jpg", folder.id, false, data)
        val first = run(folder).single()
        run(folder)
        assertEquals(1, drive.ranges.size)
        node.data = byteArrayOf(9)
        assertEquals("a (1).jpg", run(folder).single().name)
        assertArrayEquals(data, first.readBytes())
    }

    @Test fun `nome malicioso nao escapa da pasta`() {
        val folder = drive.add("..", "root", true)
        drive.add("../../fora.sh", folder.id, false, byteArrayOf(1))
        val saved = run(folder).single()
        assertTrue(saved.canonicalPath.startsWith(base.canonicalPath))
        assertEquals("_", RestorePaths.safeName(".."))
        assertEquals("a_b", RestorePaths.safeName("a/b"))
    }

    @Test fun `reconhece os tipos de arquivo`() {
        assertEquals(FileKind.PHOTO, FileKind.of("a.jpg", "image/jpeg"))
        assertEquals(FileKind.AUDIO, FileKind.of("PTT-1.opus", "application/octet-stream"))
        assertEquals(FileKind.DOCUMENT, FileKind.of("nota.PDF", "application/pdf"))
        assertEquals(FileKind.PHOTO, FileKind.of("a.HEIC", "application/octet-stream"))
        assertEquals(FileKind.OTHER, FileKind.of("x.version", "application/octet-stream"))
    }
}
