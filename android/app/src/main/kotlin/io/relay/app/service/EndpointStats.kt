package io.relay.app.service

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/** Reads what the endpoint says about its peers and flows. Anything unreadable is an empty list. */
object EndpointStats {

    const val PEER_ALIVE_SECONDS = 180L

    /**
     * The PCs that are there. [heardBeforeMove] is what each had sent when this
     * phone last changed address: one that has sent nothing since was left behind.
     */
    fun alive(
        peers: List<ConnectionRepository.PeerSummary>,
        nowSec: Long,
        heardBeforeMove: Map<String, Long> = emptyMap(),
    ): List<ConnectionRepository.PeerSummary> = peers.filter {
        !it.left && it.lastHandshake > 0 && (nowSec - it.lastHandshake) in 0..PEER_ALIVE_SECONDS &&
            it.rxBytes > (heardBeforeMove[it.publicKey] ?: -1)
    }

    fun peers(raw: String): List<ConnectionRepository.PeerSummary> = runCatching {
        Json.parseToJsonElement(raw).jsonArray.map { el ->
            val obj = el.jsonObject
            ConnectionRepository.PeerSummary(
                publicKey = obj["publicKey"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                endpoint = obj["endpoint"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                lastHandshake = obj["lastHandshake"]?.jsonPrimitive?.longOrNull ?: 0L,
                rxBytes = obj["rxBytes"]?.jsonPrimitive?.longOrNull ?: 0L,
                txBytes = obj["txBytes"]?.jsonPrimitive?.longOrNull ?: 0L,
                left = obj["left"]?.jsonPrimitive?.booleanOrNull ?: false,
            )
        }
    }.getOrDefault(emptyList())

    fun flows(raw: String): List<ConnectionRepository.FlowSummary> = runCatching {
        Json.parseToJsonElement(raw).jsonArray.map { el ->
            val obj = el.jsonObject
            ConnectionRepository.FlowSummary(
                id = obj["id"]?.jsonPrimitive?.longOrNull ?: 0L,
                proto = obj["proto"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                client = obj["client"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                target = (obj["destination"] ?: obj["target"])?.jsonPrimitive?.contentOrNull.orEmpty(),
                txBytes = (obj["bytesUp"] ?: obj["txBytes"])?.jsonPrimitive?.longOrNull ?: 0L,
                rxBytes = (obj["bytesDown"] ?: obj["rxBytes"])?.jsonPrimitive?.longOrNull ?: 0L,
            )
        }
    }.getOrDefault(emptyList())
}
