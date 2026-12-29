package io.relay.app.core

import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.OutputStream

/**
 * What a browser on the PC gets from this phone: a page with one button, and Relay's Windows
 * installer behind it (docs/adr/0024-windows-installer-from-the-phone.md).
 *
 * As small as a web server can be. The request picks one of two answers and nothing else: there
 * is no path in it that reaches the disk.
 */
object InstallerPage {

    class Offer(val file: File, val version: String, val sha256: String)

    const val FILE_NAME = "Relay-Setup-x64.exe"

    /** Whether the first line on the pairing port is a browser and not a PC with Relay. */
    fun isBrowser(line: String): Boolean = REQUEST.matches(line)

    /** Reads the rest of the request and answers it, telling [moved] of each piece. The caller closes the connection. */
    @Throws(IOException::class)
    fun answer(line: String, rest: BufferedReader, to: OutputStream, offer: Offer, moved: () -> Unit = {}) {
        // To the end, or closing would throw away what is still on its way to the PC.
        var lines = 0
        while (!(rest.shortLine() ?: return).isEmpty()) if (++lines > MAX_HEADERS) return
        val (method, path) = REQUEST.matchEntire(line)?.destructured ?: return
        when (path.substringBefore('?')) {
            "/" -> {
                val page = page(offer).toByteArray()
                head(to, "200 OK", "text/html; charset=utf-8", page.size.toLong())
                if (method == "GET") to.write(page)
            }
            "/$FILE_NAME" -> {
                // Opened before anything is promised: it may have been taken back just now.
                offer.file.inputStream().use { installer ->
                    head(
                        to, "200 OK", "application/octet-stream", offer.file.length(),
                        "Content-Disposition: attachment; filename=\"$FILE_NAME\"",
                    )
                    val buffer = ByteArray(64 * 1024)
                    while (method == "GET") {
                        val count = installer.read(buffer)
                        if (count < 0) break
                        to.write(buffer, 0, count)
                        moved()
                    }
                }
            }
            else -> head(to, "404 Not Found", "text/plain", 0)
        }
        to.flush()
    }

    private fun head(to: OutputStream, status: String, type: String, length: Long, vararg more: String) {
        val lines = listOf(
            "HTTP/1.1 $status",
            "Content-Type: $type",
            "Content-Length: $length",
            "Connection: close",
            "Cache-Control: no-store",
            "X-Content-Type-Options: nosniff",
            "Referrer-Policy: no-referrer",
            "Content-Security-Policy: default-src 'none'; style-src 'unsafe-inline'",
        ) + more
        to.write((lines.joinToString("\r\n") + "\r\n\r\n").toByteArray())
    }

    /** In both languages, because nobody has chosen one on this PC yet. */
    private fun page(offer: Offer): String {
        val version = offer.version.filter { it.isLetterOrDigit() || it in ".-" }.take(24)
        val megabytes = (offer.file.length() + 500_000) / 1_000_000
        return """
            <!doctype html>
            <html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width">
            <title>Relay for Windows</title><style>
            :root{color-scheme:light dark}
            body{font:16px/1.6 "Segoe UI",system-ui,sans-serif;max-width:34rem;margin:12vh auto;padding:0 1.5rem}
            h1{font-size:1.75rem;margin:0 0 .5rem}h2{font-size:1.1rem;margin:0}
            a{display:block;margin:1.5rem 0;padding:.9rem;border-radius:12px;text-align:center;text-decoration:none;font-weight:600;background:#0b6e4f;color:#fff}
            a:focus-visible{outline:3px solid currentColor;outline-offset:3px}
            section{border-top:1px solid #8886;padding:1.5rem 0}ol{margin:.5rem 0;padding-inline-start:1.4rem}
            code{font-size:.75rem;overflow-wrap:anywhere}
            </style></head><body>
            <h1>Relay for Windows</h1><div>$version, $megabytes MB, from your phone</div>
            <a href="/$FILE_NAME">Download · دریافت</a>
            <section><h2>Then</h2><ol><li>Open the file. If the browser asks, choose Keep.</li>
            <li>If Windows warns, choose More info, then Run anyway. Relay is not signed yet.</li>
            <li>Open Relay and pick your phone.</li></ol></section>
            <section lang="fa" dir="rtl"><h2>بعد از دریافت</h2><ol><li>فایل را باز کنید. اگر مرورگر پرسید، <bdi>Keep</bdi> را بزنید.</li>
            <li>اگر ویندوز هشدار داد، <bdi>More info</bdi> و بعد <bdi>Run anyway</bdi> را بزنید. رله هنوز امضای دیجیتال ندارد.</li>
            <li>رله را باز کنید و گوشی خود را انتخاب کنید.</li></ol></section>
            <section><h2>SHA-256</h2><code>${offer.sha256}</code></section>
            </body></html>
        """.trimIndent()
    }

    private val REQUEST = Regex("""(GET|HEAD) (/[!-~]{0,200}) HTTP/1\.[01]""")
    private const val MAX_HEADERS = 100
}
