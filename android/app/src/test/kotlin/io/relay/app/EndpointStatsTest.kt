package io.relay.app

import io.relay.app.service.ConnectionRepository.FlowSummary
import io.relay.app.service.ConnectionRepository.PeerSummary
import io.relay.app.service.EndpointStats
import org.junit.Assert.assertEquals
import org.junit.Test

/** The field names are the Go endpoint's: `PeerStats` in wg/relaywg.go and `FlowSnapshot` in wg/flows.go. */
class EndpointStatsTest {

    @Test
    fun `a peer is read by the names the endpoint writes`() {
        val raw = """[{"publicKey":"k","endpoint":"192.168.1.5:4000","lastHandshake":1700000000,"rxBytes":10,"txBytes":20}]"""
        assertEquals(listOf(PeerSummary("k", "192.168.1.5:4000", 1_700_000_000, 10, 20)), EndpointStats.peers(raw))
    }

    @Test
    fun `a flow is read by the names the endpoint writes`() {
        val raw = """[{"id":7,"proto":"tcp","client":"10.13.37.2:5","destination":"1.1.1.1:443","bytesUp":3,"bytesDown":4}]"""
        assertEquals(listOf(FlowSummary(7, "tcp", "10.13.37.2:5", "1.1.1.1:443", txBytes = 3, rxBytes = 4)), EndpointStats.flows(raw))
    }

    @Test
    fun `what cannot be read is no peers and no flows`() {
        for (raw in listOf("", "null", "{}", "[1]")) {
            assertEquals(raw, emptyList<PeerSummary>(), EndpointStats.peers(raw))
            assertEquals(raw, emptyList<FlowSummary>(), EndpointStats.flows(raw))
        }
    }
}
