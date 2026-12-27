package io.relay.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest

/** The typeface may be given away only together with its licence, unchanged (SIL OFL 1.1). */
class PersianFontTest {

    @Test
    fun `the font travels with its licence, and both are as published`() {
        val fonts = sequenceOf("src/main/assets/fonts", "app/src/main/assets/fonts").map(::File).first { it.isDirectory }
        val files = fonts.listFiles()!!.associate { it.name to sha256(it) }
        assertEquals(
            mapOf(
                "Estedad[wght].ttf" to "1b3cce8b11425201912e7b3311d08ac2b10211c86335a1e205ac31319cac0e85",
                "OFL.txt" to "b0672e6521cd32ca77db2127e23c134719efb0e5d0cf11c2dfc2b23d05b365ce",
            ),
            files,
        )
        // No other copy, where nobody would look for the licence.
        val elsewhere = fonts.parentFile.parentFile.walk()
            .filter { it.extension in listOf("ttf", "otf", "woff", "woff2") && it.parentFile != fonts }.toList()
        assertTrue("Fonts without a licence beside them: $elsewhere", elsewhere.isEmpty())
    }

    private fun sha256(file: File): String =
        MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
}
