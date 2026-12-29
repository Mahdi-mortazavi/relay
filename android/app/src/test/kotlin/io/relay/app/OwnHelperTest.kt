package io.relay.app

import io.relay.app.net.lan.HelperMain
import io.relay.app.net.lan.HelperProvider
import io.relay.app.net.lan.OwnHelper
import io.relay.app.net.lan.OwnHelper.Consent
import io.relay.app.net.lan.ILanHelper
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket

/**
 * What a PC on the cable is told when it wants to start Relay's helper (ADR-0017).
 * Who is let in to ask, and the helper itself, need a device: `shizuku-e2e.sh`.
 */
class OwnHelperTest {

    private class Phone(
        var wants: Boolean = true,
        var stands: Boolean = false,
        var at: Pair<String, Int>? = "192.168.1.14" to 51822,
    ) : OwnHelper.Sharing {
        override fun wantsHelper() = wants
        override fun helped() = stands
        override fun place() = at
    }

    private var consent = Consent.UNASKED

    private suspend fun ask(host: String? = null, pc: String? = "LAPTOP-7", patienceMs: Long = 5_000) =
        OwnHelper.ask(pc, host, { consent }, { consent = it }, patienceMs)

    @After
    fun tearDown() {
        OwnHelper.sharing = null
    }

    @Test
    fun `the person is asked once, and nothing starts before they allow it`() = runBlocking {
        OwnHelper.sharing = Phone()
        for ((allowed, said, kept) in listOf(Triple(true, "start", Consent.ALLOWED), Triple(false, "denied", Consent.DENIED))) {
            consent = Consent.UNASKED
            val answer = async { ask() }
            val question = OwnHelper.question.first { it != null }
            assertEquals("LAPTOP-7", question!!.pc)
            assertTrue("answered before the person did", answer.isActive)
            OwnHelper.answer(question, allowed)
            assertEquals(said, answer.await())
            assertEquals(kept, consent)
            assertNull("the question stayed on the screen", OwnHelper.question.value)
            // The second time nobody is asked: this would wait five seconds and say "no".
            assertEquals(said, ask())
        }
    }

    @Test
    fun `silence is not an answer, and is not kept`() = runBlocking {
        OwnHelper.sharing = Phone()
        assertEquals("no", ask(patienceMs = 50))
        assertEquals(Consent.UNASKED, consent)
        assertNull(OwnHelper.question.value)
    }

    @Test
    fun `nobody is asked when a helper would be of no use`() = runBlocking {
        OwnHelper.sharing = null
        assertEquals("not sharing", "no", ask())
        OwnHelper.sharing = Phone(at = null)
        assertEquals("sharing over the cable only", "no", ask())
        OwnHelper.sharing = Phone(wants = false)
        assertEquals("no VPN around Relay", "no", ask())
        OwnHelper.sharing = Phone()
        assertEquals("the PC looks for another phone", "no", ask(host = "192.168.1.15"))
        consent = Consent.ALLOWED
        assertEquals("start", ask(host = "192.168.1.14"))
    }

    @Test
    fun `a helper that is there is said to be, with its place`() = runBlocking {
        OwnHelper.sharing = Phone(stands = true)
        assertEquals("running 192.168.1.14 51822", ask())
        assertEquals("running 192.168.1.14 51822", OwnHelper.await(1_000))
        OwnHelper.sharing = Phone()
        assertEquals("no", OwnHelper.await(50))
    }

    @Test
    fun `a name cannot reorder the question`() = runBlocking {
        OwnHelper.sharing = Phone()
        val answer = async { ask(pc = "\u202ePC\u0007" + "x".repeat(60)) }
        val question = OwnHelper.question.first { it != null }
        assertEquals("PC" + "x".repeat(30), question!!.pc)
        OwnHelper.answer(question, false)
        answer.await()
        Unit
    }

    @Test
    fun `a helper is taken only while Relay calls for one`() = runBlocking {
        val helper = object : ILanHelper.Default() {
            var ended = false
            override fun destroy() {
                ended = true
            }
        }
        assertFalse("nobody called", OwnHelper.arrived(helper))
        assertNull("no starter", OwnHelper.call())

        ServerSocket(OwnHelper.STARTER_PORT, 5, InetAddress.getByName("127.0.0.1")).use {
            assertNull("something else has the port", OwnHelper.call(patienceMs = 50))
            assertFalse("too late", OwnHelper.arrived(helper))

            val called = async(Dispatchers.IO) { OwnHelper.call() }
            withTimeout(5_000) { while (!OwnHelper.arrived(helper)) delay(5) }
            assertSame(helper, called.await())
            assertFalse("only one", OwnHelper.arrived(helper))
            assertFalse(helper.ended)

            // Sharing stops at the moment it comes: whoever called is gone, and it must not stay.
            val stopped = async(start = CoroutineStart.UNDISPATCHED) { OwnHelper.call() }
            stopped.cancel()
            assertTrue(OwnHelper.arrived(helper))
            stopped.join()
            assertTrue("a helper stayed that nobody has", helper.ended)
        }
    }

    @Test
    fun `the PC's commands reach what is here`() {
        val contract = SharedContracts.json("test-vectors.json").jsonObject.getValue("ownHelper").jsonObject
        val commands = contract.getValue("commands").jsonObject.mapValues { it.value.jsonPrimitive.content }
        assertEquals(contract.getValue("starterPort").jsonPrimitive.int, OwnHelper.STARTER_PORT)
        val call = "content call --uri content://${OwnHelper.AUTHORITY} --method"
        assertEquals("$call ${HelperProvider.ASK} --arg LAPTOP-7 --extra ${HelperProvider.HOST}:s:192.168.1.14", commands["ask"])
        assertEquals("$call ${HelperProvider.AWAIT}", commands["await"])
        assertTrue(commands.getValue("start").endsWith(" ${HelperMain::class.java.name} start"))
        assertEquals("answer", HelperProvider.ANSWER)
        assertEquals("tcpip:${OwnHelper.KEPT_PORT}", commands["keep"])
        val kept = contract.getValue("answers").jsonArray.map { it.jsonObject }.first { "keep" in it }
        assertTrue("${HelperProvider.KEEP}=${HelperProvider.YES}" in kept.getValue("line").jsonPrimitive.content)
    }
}
