package io.relay.app

import io.relay.app.core.CutOffPcs
import org.junit.Assert.assertEquals
import org.junit.Test

class CutOffPcsTest {

    private val pcs = CutOffPcs()
    private var blocked = true
    private fun look(at: Long, vararg sent: Pair<String, Long>) = pcs.look(sent.toMap(), at) { blocked }

    @Test
    fun `a silent PC is cut off only when the VPN is known to block`() {
        blocked = false
        look(0, "a" to 1)
        assertEquals(emptySet<String>(), look(60_000, "a" to 1))
        blocked = true
        assertEquals(setOf("a"), look(61_000, "a" to 1))
    }

    @Test
    fun `one that still speaks does not hide one that does not`() {
        look(0, "a" to 1, "b" to 1)
        look(7_000, "a" to 1, "b" to 2)
        assertEquals(setOf("a"), look(8_000, "a" to 1, "b" to 3))
    }

    @Test
    fun `it is back when it is heard, and not when the VPN goes`() {
        look(0, "a" to 1)
        assertEquals(setOf("a"), look(8_000, "a" to 1))
        blocked = false
        assertEquals(setOf("a"), look(9_000, "a" to 1))
        assertEquals(emptySet<String>(), look(10_000, "a" to 2))
    }

    @Test
    fun `a PC whose session is over is forgotten`() {
        look(0, "a" to 1)
        look(8_000, "a" to 1)
        assertEquals(emptySet<String>(), look(9_000))
        assertEquals(emptySet<String>(), look(10_000, "a" to 1))
    }
}
