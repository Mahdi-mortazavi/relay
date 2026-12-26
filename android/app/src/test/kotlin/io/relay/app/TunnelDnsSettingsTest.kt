package io.relay.app

import io.relay.app.service.Settings
import org.junit.Assert.assertEquals
import org.junit.Test

/** Both fields are stored while they are being typed; only a finished one may be used. */
class TunnelDnsSettingsTest {

    @Test
    fun `a DNS server is an IPv4 address and nothing else`() {
        for ((value, ok) in mapOf(
            "1.1.1.1" to true, " 9.9.9.9 " to true,
            "" to false, "1.1.1." to false, "1.1.1.256" to false,
            "1.1.1.1:53" to false, "dns.google" to false, "1.1.1.1,8.8.8.8" to false,
        )) assertEquals(value, ok, Settings.isValidDns(value))
    }

    @Test
    fun `an encrypted resolver is a whole https address, or off`() {
        for ((value, ok) in mapOf(
            "" to true, Settings.DOH_CLOUDFLARE to true, "https://1.1.1.1/dns-query" to true,
            "https://" to false, "https:///dns-query" to false, "http://dns.google/dns-query" to false,
            "dns.google" to false, "https://dns google/" to false,
        )) assertEquals(value, ok, Settings.isValidDohUrl(value))
    }
}
