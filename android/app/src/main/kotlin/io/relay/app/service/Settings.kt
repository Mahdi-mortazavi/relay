package io.relay.app.service

import android.content.Context
import io.relay.app.core.QrPayloadCodec
import io.relay.app.net.lan.OwnHelper
import java.net.URI

/**
 * What the person chose, kept on this phone. The screens are in ui/SettingsPages.kt.
 */
class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("relay", Context.MODE_PRIVATE)

    /** "system" | "dark" | "light" */
    var themeMode: String
        get() = prefs.getString(KEY_THEME, "system") ?: "system"
        set(value) = prefs.edit().putString(KEY_THEME, value).apply()

    /** "" for the phone's own, or a language tag. Before Android 13 only: see [AppLanguage]. */
    var language: String
        get() = prefs.getString(KEY_LANGUAGE, "") ?: ""
        set(value) = prefs.edit().putString(KEY_LANGUAGE, value).apply()

    var onboarded: Boolean
        get() = prefs.getBoolean(KEY_ONBOARDED, false)
        set(value) = prefs.edit().putBoolean(KEY_ONBOARDED, value).apply()

    var upstreamProxy: String
        get() = latinDigits(prefs.getString(KEY_UPSTREAM, "").orEmpty()).trim()
        set(value) = prefs.edit().putString(KEY_UPSTREAM, value.trim()).apply()

    var automaticRoute: Boolean
        get() = prefs.getBoolean(KEY_AUTOMATIC_ROUTE, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTOMATIC_ROUTE, value).apply()

    var trustedDevicesJson: String?
        get() = prefs.getString(KEY_TRUSTED, null)
        set(value) = prefs.edit().putString(KEY_TRUSTED, value).apply()

    /** Addresses of the last PCs that paired, newest first, for the beacon to tell them directly. */
    val recentPcs: List<String>
        get() = prefs.getString(KEY_RECENT_PCS, null)?.split(' ').orEmpty().filter { it.isNotEmpty() }

    fun rememberPc(address: String) {
        val pcs = (listOf(address) + recentPcs).distinct().take(MAX_RECENT_PCS)
        if (pcs != recentPcs) prefs.edit().putString(KEY_RECENT_PCS, pcs.joinToString(" ")).apply()
    }

    /** Custom upstream DNS server IP for tunnel DNS forwarding (default "1.1.1.1"). */
    var customDns: String
        get() = latinDigits(prefs.getString(KEY_CUSTOM_DNS, DNS).orEmpty()).trim().ifEmpty { DNS }
        set(value) = prefs.edit().putString(KEY_CUSTOM_DNS, value.trim()).apply()

    /**
     * What a session uses. The two fields are stored on every keystroke, so either
     * can hold half an address: handing that to the PC makes it refuse the pairing.
     * The screen says so under the field.
     */
    val usableDns: String get() = customDns.takeIf { isValidDns(it) } ?: DNS
    val usableDohUrl: String get() = dohUrl.takeIf { isValidDohUrl(it) }.orEmpty()

    /** Optional DNS-over-HTTPS resolver URL inside the tunnel (empty = disabled). */
    var dohUrl: String
        get() = prefs.getString(KEY_DOH_URL, "")?.trim() ?: ""
        set(value) = prefs.edit().putString(KEY_DOH_URL, value.trim()).apply()

    /** Opt-in unprivileged ICMP echo relay for traceroute/ping through the tunnel. */
    var icmpRelay: Boolean
        get() = prefs.getBoolean(KEY_ICMP_RELAY, false)
        set(value) = prefs.edit().putBoolean(KEY_ICMP_RELAY, value).apply()

    /** Upload throttle in KB/s (0 = unlimited). */
    var uploadLimitKbps: Int
        get() = prefs.getInt(KEY_UP_LIMIT_KBPS, 0).coerceAtLeast(0)
        set(value) = prefs.edit().putInt(KEY_UP_LIMIT_KBPS, value.coerceAtLeast(0)).apply()

    /** Download throttle in KB/s (0 = unlimited). */
    var downloadLimitKbps: Int
        get() = prefs.getInt(KEY_DOWN_LIMIT_KBPS, 0).coerceAtLeast(0)
        set(value) = prefs.edit().putInt(KEY_DOWN_LIMIT_KBPS, value.coerceAtLeast(0)).apply()

    /** Hard session quota in MB (0 = unlimited). */
    var quotaMb: Int
        get() = prefs.getInt(KEY_QUOTA_MB, 0).coerceAtLeast(0)
        set(value) = prefs.edit().putInt(KEY_QUOTA_MB, value.coerceAtLeast(0)).apply()

    /** Semicolon-separated inbound port forwards: `tcp:8080->10.13.37.2:8080;udp:...`. */
    var inboundForwardsSpec: String
        get() = prefs.getString(KEY_INBOUND_FORWARDS, "")?.trim() ?: ""
        set(value) = prefs.edit().putString(KEY_INBOUND_FORWARDS, value.trim()).apply()

    /** How sharing was last started, for the restart after the system killed it. */
    var lastStart: String?
        get() = prefs.getString(KEY_LAST_START, null)
        set(value) = prefs.edit().putString(KEY_LAST_START, value).apply()

    /** Let a PC in over a USB cable with debugging on. Loopback only, and only while a cable is in. */
    var adbBridgeEnabled: Boolean
        get() = prefs.getBoolean(KEY_ADB_BRIDGE, true)
        set(value) = prefs.edit().putBoolean(KEY_ADB_BRIDGE, value).apply()

    /** Opt-in: let a helper started through Shizuku stand on the LAN for Relay (ADR-0013). */
    var lanHelper: Boolean
        get() = prefs.getBoolean(KEY_LAN_HELPER, false)
        set(value) = prefs.edit().putBoolean(KEY_LAN_HELPER, value).apply()

    /** What the person said to a PC starting Relay's own helper over the cable (ADR-0017). */
    var ownHelper: OwnHelper.Consent
        get() = OwnHelper.Consent.entries.find { it.name == prefs.getString(KEY_OWN_HELPER, null) }
            ?: OwnHelper.Consent.UNASKED
        set(value) = prefs.edit().putString(KEY_OWN_HELPER, value.name).apply()

    /** Opt-in: leave Android's debugging port open, so that Relay can start its helper again by itself (ADR-0020). */
    var keepHelper: Boolean
        get() = prefs.getBoolean(KEY_KEEP_HELPER, false)
        set(value) = prefs.edit().putBoolean(KEY_KEEP_HELPER, value).apply()

    companion object {
        private const val KEY_KEEP_HELPER = "keep_helper"
        private const val KEY_LAN_HELPER = "lan_helper"
        private const val KEY_OWN_HELPER = "own_helper"
        private const val KEY_LAST_START = "last_start"
        private const val KEY_TRUSTED = "trusted_devices"
        private const val KEY_RECENT_PCS = "recent_pcs"
        private const val MAX_RECENT_PCS = 4
        private const val KEY_AUTOMATIC_ROUTE = "automatic_route"
        private const val KEY_THEME = "theme_mode"
        private const val KEY_LANGUAGE = "language"
        private const val KEY_ONBOARDED = "onboarded"
        private const val KEY_UPSTREAM = "upstream_proxy"
        private const val KEY_CUSTOM_DNS = "custom_dns"
        private const val KEY_DOH_URL = "doh_url"
        private const val KEY_ICMP_RELAY = "icmp_relay"
        private const val KEY_UP_LIMIT_KBPS = "up_limit_kbps"
        private const val KEY_DOWN_LIMIT_KBPS = "down_limit_kbps"
        private const val KEY_QUOTA_MB = "quota_mb"
        private const val KEY_INBOUND_FORWARDS = "inbound_forwards"
        private const val KEY_ADB_BRIDGE = "adb_bridge_enabled"

        /** The lookup server when none is chosen, and the ones a tap can choose. */
        const val DNS = "1.1.1.1"
        val KNOWN_DNS = listOf(DNS, "9.9.9.9", "8.8.8.8")

        const val DOH_CLOUDFLARE = "https://cloudflare-dns.com/dns-query"
        const val DOH_GOOGLE = "https://dns.google/dns-query"
        const val DOH_QUAD9 = "https://dns.quad9.net/dns-query"

        /** Whether [url] was typed, rather than picked from the providers above. */
        fun isOwnDoh(url: String): Boolean = url.isNotEmpty() && url !in listOf(DOH_CLOUDFLARE, DOH_GOOGLE, DOH_QUAD9)

        /** A Persian keyboard has digits of its own, and neither Go nor a PC reads them. */
        private fun latinDigits(text: String): String =
            text.map { char -> Character.digit(char, 10).let { if (it < 0) char else '0' + it } }.joinToString("")

        /** As strict as `newUpstream` in wg/upstream.go: what that refuses keeps sharing from starting. */
        fun isUsableProxy(value: String): Boolean {
            val text = latinDigits(value).trim()
            if (text.isEmpty()) return true
            val colon = text.lastIndexOf(':')
            if (colon < 0) return false
            val port = text.substring(colon + 1).toIntOrNull() ?: return false
            if (port !in 1..65535) return false
            val host = text.substring(0, colon)
            if (host.any { it.isWhitespace() || it == '/' }) return false
            return if (host.startsWith('[')) host.endsWith(']') else ':' !in host
        }

        fun isValidDohUrl(value: String): Boolean {
            val text = value.trim()
            if (text.isEmpty()) return true
            val uri = runCatching { URI(text) }.getOrNull() ?: return false
            return uri.scheme == "https" && !uri.host.isNullOrEmpty()
        }

        fun isValidDns(value: String): Boolean = QrPayloadCodec.ipv4Regex.matches(latinDigits(value).trim())

        data class InboundForwardRule(
            val proto: String,
            val listenPort: Int,
            val targetHost: String,
            val targetPort: Int,
        ) {
            fun encode(): String = "$proto:$listenPort->$targetHost:$targetPort"
        }

        fun parseInboundForwards(spec: String): List<InboundForwardRule> {
            if (spec.isBlank()) return emptyList()
            return spec.split(';')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .mapNotNull { parseInboundForwardRule(it) }
        }

        fun parseInboundForwardRule(token: String): InboundForwardRule? {
            val arrow = token.split("->")
            if (arrow.size != 2) return null
            val left = arrow[0].trim().split(":")
            val right = arrow[1].trim().split(":")
            if (left.size != 2 || right.size != 2) return null
            val proto = left[0].lowercase()
            if (proto != "tcp" && proto != "udp") return null
            // Android does not let an app open a port below 1024.
            val listenPort = left[1].toIntOrNull()?.takeIf { it in 1024..65535 } ?: return null
            val targetHost = right[0].trim().takeIf { QrPayloadCodec.ipv4Regex.matches(it) } ?: return null
            val targetPort = right[1].toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            return InboundForwardRule(proto, listenPort, targetHost, targetPort)
        }
    }
}
