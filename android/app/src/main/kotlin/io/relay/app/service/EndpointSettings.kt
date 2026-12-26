package io.relay.app.service

import io.relay.app.net.wg.WgForwarder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/** Puts the settings in Advanced onto a running endpoint, and tries again the ones it refused. */
class EndpointSettings(private val settings: Settings) {

    private var applied: String = ""
    private var failed: String = ""

    fun apply(forwarder: WgForwarder, host: String, force: Boolean = false) {
        val sig = listOf(
            host, // the forwards listen on it, and it can change mid-session
            settings.usableDns,
            settings.usableDohUrl,
            settings.uploadLimitKbps.toString(),
            settings.downloadLimitKbps.toString(),
            settings.quotaMb.toString(),
            settings.tetherTtl65.toString(),
            settings.icmpRelay.toString(),
            settings.inboundForwardsSpec,
        ).joinToString("|")
        if (!force && sig == applied) return

        val refused = mutableListOf<String>()
        if (!forwarder.setTunnelDns(settings.usableDns, settings.usableDohUrl)) refused += "dns"
        forwarder.setTrafficLimits(
            upBytesPerSec = settings.uploadLimitKbps * 1024L,
            downBytesPerSec = settings.downloadLimitKbps * 1024L,
            quotaBytes = settings.quotaMb * 1024L * 1024L,
        )
        forwarder.setTetherTtl(if (settings.tetherTtl65) 65 else 0)
        forwarder.enableIcmpRelay(settings.icmpRelay)

        // Sync inbound port forwards cleanly with Settings.
        val desired = Settings.parseInboundForwards(settings.inboundForwardsSpec)
        val desiredByKey = desired.associateBy { "${it.proto}:${it.listenPort}" }
        val unchangedKeys = mutableSetOf<String>()
        runCatching {
            val active = Json.parseToJsonElement(forwarder.inboundForwardsJson()).jsonArray
            for (el in active) {
                val obj = el.jsonObject
                val proto = obj["proto"]?.jsonPrimitive?.contentOrNull ?: continue
                val port = obj["listenPort"]?.jsonPrimitive?.longOrNull?.toInt() ?: continue
                val listenIp = obj["listenIp"]?.jsonPrimitive?.contentOrNull
                val targetIp = obj["targetIp"]?.jsonPrimitive?.contentOrNull
                val targetPort = obj["targetPort"]?.jsonPrimitive?.longOrNull?.toInt()
                val key = "$proto:$port"
                val wanted = desiredByKey[key]
                if (wanted == null) {
                    forwarder.removeInboundForward(proto, port)
                } else if (listenIp == host && wanted.targetHost == targetIp && wanted.targetPort == targetPort) {
                    unchangedKeys += key
                }
            }
        }
        for (rule in desired) {
            if ("${rule.proto}:${rule.listenPort}" !in unchangedKeys) {
                if (!forwarder.addInboundForward(host, rule.proto, rule.listenPort, rule.targetHost, rule.targetPort)) {
                    refused += rule.encode()
                }
            }
        }

        // Only what took effect counts as applied, so a port another app holds is
        // tried again on the next look. Logged once per set of settings.
        if (refused.isEmpty()) {
            applied = sig
        } else {
            applied = ""
            if (sig != failed) {
                LocalLog.warn(
                    LocalLog.Area.TUNNEL, "Some advanced settings did not take effect; trying again",
                    "refused" to refused.joinToString(", "),
                )
            }
            failed = sig
        }
    }

    /** The endpoint stopped, so nothing is applied any more. */
    fun forget() {
        applied = ""
    }
}
