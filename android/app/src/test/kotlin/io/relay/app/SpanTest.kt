package io.relay.app

import io.relay.app.core.ConnectionState
import io.relay.app.core.ErrorCode
import io.relay.app.core.PcPath
import io.relay.app.core.QrPayload
import io.relay.app.service.ConnectionRepository.LiveTelemetry
import io.relay.app.ui.SpanState
import io.relay.app.ui.amountOf
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

/** What the arc on the home screen says, and the figures under it (DESIGN.md, "The Span"). */
class SpanTest {

    private val payload = QrPayload(v = 1, mode = QrPayload.MODE_WIREGUARD, host = "192.168.43.1", port = 51820, name = "Pixel")
    private val waiting = ConnectionState.Advertising(payload, null, "42")
    private val connected = ConnectionState.Connected(payload, null, "42")

    private fun span(state: ConnectionState, telemetry: LiveTelemetry = LiveTelemetry()) = SpanState.of(state, telemetry)

    @Test
    fun `it is whole only while a PC is online`() {
        assertEquals(SpanState.LIVE, span(connected))
        assertEquals(SpanState.FAILED, span(connected, LiveTelemetry(quotaExceeded = true)))
        assertEquals(SpanState.RECONNECTING, span(connected.copy(reconnecting = true), LiveTelemetry(quotaExceeded = true)))
        // A VPN cannot be in the way of a PC that has come past it.
        assertEquals(SpanState.LIVE, span(connected, LiveTelemetry(path = PcPath.NONE)))
        assertEquals(SpanState.OFF, span(ConnectionState.Idle))
        assertEquals(SpanState.WORKING, span(ConnectionState.Preparing))
    }

    @Test
    fun `it is blocked only where Relay knows that`() {
        val blocked = PcPath.entries.filter { span(waiting, LiveTelemetry(path = it)) == SpanState.BLOCKED }
        assertEquals("not where a VPN only may be the reason", listOf(PcPath.NONE), blocked)
        assertEquals(SpanState.READY, span(waiting, LiveTelemetry(path = PcPath.VPN_MAY_BLOCK)))
        assertEquals(SpanState.RECONNECTING, span(waiting.copy(reconnecting = true), LiveTelemetry(path = PcPath.NONE)))
    }

    @Test
    fun `an error with no network is a broken arc, and any other has something in the way`() {
        val broken = ErrorCode.entries.filter { span(ConnectionState.Error(it)) == SpanState.BROKEN }
        assertEquals(
            listOf(ErrorCode.HOTSPOT_OFF, ErrorCode.LINK_NEGOTIATING, ErrorCode.ONLY_MOBILE_DATA, ErrorCode.ONLY_VPN, ErrorCode.HOTSPOT_LOST),
            broken,
        )
        (ErrorCode.entries - broken.toSet()).forEach { assertEquals(SpanState.FAILED, span(ConnectionState.Error(it))) }
    }

    /** DESIGN.md: shape carries the state and colour repeats it. Only Blocked and Failed share a shape. */
    @Test
    fun `the states can be told apart without colour`() {
        val shapes = SpanState.entries.filter { it != SpanState.WORKING }
            .groupBy { listOf(it.from, it.to, it.again, it.gap, it.wall) }.values.filter { it.size > 1 }
        assertEquals(listOf(listOf(SpanState.BLOCKED, SpanState.FAILED)), shapes)
    }

    @Test
    fun `an amount is in the reader's digits`() {
        val persian = Locale.forLanguageTag("fa")
        assertEquals("4.2" to R.string.traffic_mb, amountOf(4_200_000, Locale.ENGLISH))
        assertEquals("۴٫۲" to R.string.traffic_mb, amountOf(4_200_000, persian))
        assertEquals("۱٫۳" to R.string.traffic_gb, amountOf(1_260_000_000, persian))
        assertEquals("۳۱۲" to R.string.traffic_kb, amountOf(312_400, persian))
        assertEquals("۰" to R.string.traffic_b, amountOf(0, persian))
    }
}
