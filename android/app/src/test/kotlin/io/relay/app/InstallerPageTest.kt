package io.relay.app

import io.relay.app.core.InstallerPage
import io.relay.app.net.ClientGate
import io.relay.app.net.PairingServer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.InetAddress
import java.net.Socket

/** Relay for Windows from the pairing port (ADR-0024), over a real socket. */
class InstallerPageTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val bytes = ByteArray(300_000) { (it * 31).toByte() }
    private val offer by lazy {
        InstallerPage.Offer(folder.newFile("other-name").apply { writeBytes(bytes) }, "2.15.0<script>", "ab".repeat(32))
    }

    @Volatile
    private var taken = false

    private fun serving(offered: Boolean = true, body: (port: Int) -> Unit) {
        val server = PairingServer(
            preferredPort = 0,
            gate = ClientGate(timeoutMs = 500),
            configuration = { null },
            installer = { offer.takeIf { offered && !taken } },
        )
        server.start()
        try {
            body(server.boundPort)
        } finally {
            server.stop()
        }
    }

    private fun ask(port: Int, request: String): ByteArray = Socket(InetAddress.getByName("127.0.0.1"), port).use {
        it.soTimeout = 5_000
        it.getOutputStream().write(request.toByteArray())
        it.getInputStream().readBytes()
    }

    private fun get(port: Int, path: String, method: String = "GET") =
        ask(port, "$method $path HTTP/1.1\r\nHost: 192.168.43.1\r\nAccept: */*\r\n\r\n")

    private fun ByteArray.head() = String(this, Charsets.ISO_8859_1).substringBefore("\r\n\r\n")
    private fun ByteArray.body() = copyOfRange(head().length + 4, size)

    @Test
    fun `a browser gets the page and the installer, whole`() = serving { port ->
        val page = get(port, "/")
        assertTrue(page.head().startsWith("HTTP/1.1 200 OK"))
        val html = String(page.body())
        assertTrue(html.contains("href=\"/Relay-Setup-x64.exe\"") && html.contains("ab".repeat(32)))
        assertFalse("the version is written into the page as it came", html.contains("<script"))
        assertTrue(page.head().contains("Content-Length: ${page.body().size}"))

        val installer = get(port, "/Relay-Setup-x64.exe")
        assertTrue(installer.head().contains("Content-Length: ${bytes.size}"))
        assertTrue(installer.head().contains("filename=\"Relay-Setup-x64.exe\""))
        assertArrayEquals(bytes, installer.body())
        assertEquals(0, get(port, "/Relay-Setup-x64.exe", "HEAD").body().size)
    }

    @Test
    fun `nothing else can be asked for`() = serving { port ->
        for (path in listOf("/other-name", "/../other-name", "/Relay-Setup-x64.exe/..", "//", "/%2e%2e/x")) {
            assertTrue(path, get(port, path).head().startsWith("HTTP/1.1 404"))
        }
        for (request in listOf("POST / HTTP/1.1\r\n\r\n", "GET http://x/ HTTP/1.1\r\n\r\n", "GET / HTTP/2\r\n\r\n", "GET /\r\n\r\n", "GET /a b HTTP/1.1\r\n\r\n")) {
            assertEquals(request, 0, ask(port, request).size)
        }
        // Headers without an end are given up on.
        assertEquals(0, ask(port, "GET / HTTP/1.1\r\n" + "a: b\r\n".repeat(200)).size)
    }

    @Test
    fun `a line without an end is not kept`() = serving { port ->
        for (start in listOf("", "GET / HTTP/1.1\r\na: ")) {
            assertEquals(0, runCatching { ask(port, start + "a".repeat(1_000_000)).size }.getOrDefault(0))
        }
    }

    @Test
    fun `an installer on its way stops when it is taken back`() = serving { port ->
        // More than the buffers of both sockets hold, so that the phone is still writing.
        offer.file.writeBytes(ByteArray(30_000_000))
        Socket(InetAddress.getByName("127.0.0.1"), port).use {
            it.soTimeout = 5_000
            it.getOutputStream().write("GET /Relay-Setup-x64.exe HTTP/1.1\r\n\r\n".toByteArray())
            assertEquals('H'.code, it.getInputStream().read())
            taken = true
            Thread.sleep(1_500)
            val rest = runCatching { it.getInputStream().readBytes().size }.getOrDefault(0)
            assertTrue("$rest bytes came all the same", rest < 30_000_000)
        }
    }

    @Test
    fun `without an offer the port says nothing to a browser`() = serving(offered = false) { port ->
        assertEquals(0, get(port, "/").size)
        assertEquals(0, get(port, "/Relay-Setup-x64.exe").size)
    }

    @Test
    fun `a pairing request is not taken for a browser`() {
        assertFalse(InstallerPage.isBrowser("""{"v":1,"pair":1}"""))
        assertTrue(InstallerPage.isBrowser("GET / HTTP/1.1"))
    }
}
