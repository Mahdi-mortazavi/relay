package io.relay.app

import io.relay.app.core.PhoneCheck
import io.relay.app.core.PhoneCheck.Finding
import io.relay.app.core.PhoneCheck.Part
import io.relay.app.core.PhoneCheck.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PhoneCheckTest {

    private val online = PhoneCheck.Facts(
        sharing = true, link = true, vpnBlocks = false, vpnMayBlock = false, internet = true, pcs = 1, reconnecting = false,
    )
    private val waiting = online.copy(pcs = 0)

    @Test
    fun `each trouble has its own answer`() {
        val expected = mapOf(
            online to Finding.NOTHING,
            waiting to Finding.NO_PC,
            waiting.copy(sharing = false) to Finding.NOT_SHARING,
            waiting.copy(link = false) to Finding.NO_LINK,
            waiting.copy(vpnBlocks = true) to Finding.VPN_BLOCKS,
            // Before sharing is when it can still be put right in time.
            waiting.copy(sharing = false, vpnBlocks = true) to Finding.VPN_BLOCKS,
            waiting.copy(vpnMayBlock = true) to Finding.VPN_MAY_BLOCK,
            waiting.copy(internet = false) to Finding.NO_INTERNET,
            online.copy(internet = false) to Finding.INTERNET_UNSURE,
            online.copy(reconnecting = true) to Finding.PC_SILENT,
        )
        for ((facts, finding) in expected) assertEquals("$facts", finding, PhoneCheck.judge(facts).finding)
    }

    @Test
    fun `a PC that is in is proof that it can get in`() {
        val result = PhoneCheck.judge(online.copy(vpnMayBlock = true))
        assertEquals(Finding.NOTHING, result.finding)
        assertEquals(Part.entries.associateWith { Verdict.GOOD }, result.parts)
    }

    @Test
    fun `Android's doubt about the internet is not called a fault`() {
        assertEquals(Verdict.WARN, PhoneCheck.judge(online.copy(internet = false)).parts[Part.INTERNET])
    }

    @Test
    fun `the address and the country are read`() {
        assertEquals(PhoneCheck.Exit("203.0.113.7", "DE"), PhoneCheck.parseTrace("fl=1\nip=203.0.113.7\nloc=DE\n"))
        assertEquals(PhoneCheck.Exit("2001:db8::7", null), PhoneCheck.parseTrace("ip=2001:db8::7\r\nloc=XX\r\n"))
        assertNull(PhoneCheck.parseTrace("ip=203.0.113.7\nloc=T1")?.country)
        for (other in listOf("", "<html>", "ip=<script>", "loc=DE")) assertNull(PhoneCheck.parseTrace(other))
    }
}
