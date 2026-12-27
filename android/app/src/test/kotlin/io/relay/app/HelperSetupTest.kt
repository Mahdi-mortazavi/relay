package io.relay.app

import io.relay.app.net.lan.HelperSetup
import io.relay.app.net.lan.HelperSetup.Step
import io.relay.app.net.lan.LocalAdb.Result
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the person is told next when they start the helper on the phone itself (ADR-0018).
 * The adb half is tested in `/wg/internal/localadb`, and all of it together, on a real
 * Android, by `phone-start-e2e.sh`.
 */
class HelperSetupTest {

    private class Phone : HelperSetup.Phone {
        var developer = true
        var wifi = true
        var usb = true
        var key = false
        var code = "314159"
        var starts = Result.DONE
        var answers = true
        /** Whether an earlier start left a way open. */
        var kept = false
        /** Ports that nothing answers at, and ports that say they do not know Relay. */
        var dead = setOf<Int>()
        var refusing = setOf<Int>()
        val done = mutableListOf<String>()

        override fun developerOptions() = developer
        override fun wifi() = wifi
        override fun usbDebugging() = usb
        override fun paired() = key
        override fun pair(port: Int, code: String): Result {
            done += "pair $port $code"
            if (port in dead) return Result.FAILED
            return if (code == this.code) Result.DONE.also { key = true } else Result.WRONG_CODE
        }
        override fun start(port: Int): Result {
            done += "start $port"
            return if (port in dead) Result.FAILED else if (port in refusing) Result.NOT_PAIRED else starts
        }
        override fun restart(): Boolean = kept.also { if (it) done += "restart" }
        override suspend fun starterAnswers() = answers
    }

    private val phone = Phone()
    private val setup = HelperSetup(phone)

    private fun look(): Step = runBlocking {
        setup.look()
        setup.step.value
    }

    @Test
    fun `the first time leads from the switches to the code to a helper`() {
        phone.developer = false
        assertEquals(Step.DEVELOPER, look())
        phone.developer = true
        assertEquals(Step.SWITCHES, look())
        setup.connectPorts = setOf(40001)
        assertEquals(Step.PAIR, look())
        setup.pairingPorts = setOf(40002)
        assertEquals(Step.CODE, look())
        assertTrue("something was tried before there was a code", phone.done.isEmpty())
        setup.type("314159")
        assertEquals(Step.READY, look())
        assertEquals(listOf("pair 40002 314159", "start 40001"), phone.done)
    }

    @Test
    fun `a phone that is paired needs only the switch, and no tap when it is on`() {
        phone.key = true
        assertEquals(Step.SWITCHES, look())
        setup.connectPorts = setOf(40001)
        assertEquals(Step.READY, look())
        assertEquals(listOf("start 40001"), phone.done)
        look()
        assertEquals("it was started twice", 1, phone.done.size)
    }

    @Test
    fun `it says that Wi-Fi is needed, unless wireless debugging is already there`() {
        phone.wifi = false
        assertEquals(Step.WIFI, look())
        setup.connectPorts = setOf(40001)
        assertEquals(Step.PAIR, look())
    }

    /** Turning USB debugging on later restarts adbd, which would end what was just started. */
    @Test
    fun `nothing starts while USB debugging is off`() {
        phone.key = true
        phone.usb = false
        setup.connectPorts = setOf(40001)
        assertEquals(Step.SWITCHES, look())
        assertTrue(phone.done.isEmpty())
        phone.usb = true
        assertEquals(Step.READY, look())
    }

    @Test
    fun `a wrong code is asked for again and not tried twice`() {
        setup.connectPorts = setOf(40001)
        setup.pairingPorts = setOf(40002)
        setup.type("000000")
        assertEquals(Step.WRONG_CODE, look())
        assertEquals(Step.WRONG_CODE, look())
        assertEquals(listOf("pair 40002 000000"), phone.done)
        // Android closes its screen after that. The words still have to say why.
        setup.pairingPorts = emptySet()
        assertEquals(Step.WRONG_CODE, look())
        setup.pairingPorts = setOf(40003)
        assertEquals(Step.CODE, look())
        setup.type("314159")
        assertEquals(Step.READY, look())
    }

    @Test
    fun `a code that was right is not called wrong when the start is refused`() {
        phone.refusing = setOf(40001)
        setup.connectPorts = setOf(40001)
        setup.pairingPorts = setOf(40002)
        setup.type("000000")
        assertEquals(Step.WRONG_CODE, look())
        setup.type("314159")
        assertEquals(Step.FAILED, look())
        setup.pairingPorts = emptySet()
        assertEquals(Step.PAIR, look())
    }

    @Test
    fun `a code typed on a Persian keyboard is the same code`() {
        setup.connectPorts = setOf(40001)
        setup.pairingPorts = setOf(40002)
        setup.type(" ۳۱۴ ۱۵۹ ")
        assertEquals(Step.READY, look())
    }

    @Test
    fun `a code typed before the other port was found is not lost`() {
        setup.pairingPorts = setOf(40002)
        setup.type("314159")
        assertEquals(Step.SWITCHES, look())
        setup.connectPorts = setOf(40001)
        assertEquals(Step.READY, look())
    }

    @Test
    fun `what cannot be a code never reaches the phone`() {
        setup.connectPorts = setOf(40001)
        setup.pairingPorts = setOf(40002)
        for (text in listOf("", "31415", "3141592", "abcdef")) {
            setup.type(text)
            assertEquals(Step.WRONG_CODE, look())
        }
        assertTrue(phone.done.isEmpty())
    }

    /** It was removed from Android's list of paired devices, or Android let it lapse. */
    @Test
    fun `a pairing the phone no longer knows is made again, and kept until then`() {
        phone.key = true
        phone.refusing = setOf(40001)
        setup.connectPorts = setOf(40001)
        assertEquals(Step.PAIR, look())
        assertEquals(Step.PAIR, look())
        assertEquals("it was tried again without a reason", listOf("start 40001"), phone.done)
        // Any app can hold a port and refuse, so a refusal alone must cost nothing.
        assertTrue(phone.key)
        setup.pairingPorts = setOf(40002)
        assertEquals(Step.CODE, look())
        phone.refusing = emptySet()
        setup.type("314159")
        assertEquals(Step.READY, look())
    }

    /** Anything on the phone or its Wi-Fi can announce a port as wireless debugging's. */
    @Test
    fun `a false port beside the real one is no obstacle`() {
        phone.key = true
        phone.dead = setOf(50001)
        phone.refusing = setOf(50002)
        setup.connectPorts = setOf(50001, 50002, 40001)
        assertEquals(Step.READY, look())
    }

    @Test
    fun `a false pairing port beside the real one is no obstacle`() {
        phone.dead = setOf(50001)
        setup.connectPorts = setOf(40001)
        setup.pairingPorts = setOf(50001, 40002)
        setup.type("314159")
        assertEquals(Step.READY, look())
    }

    @Test
    fun `the real port going away and coming back is found again`() {
        phone.key = true
        phone.dead = setOf(50001)
        setup.connectPorts = setOf(50001)
        assertEquals(Step.FAILED, look())
        setup.connectPorts = setOf(50001, 40001)
        assertEquals(Step.READY, look())
    }

    @Test
    fun `another failure keeps the pairing and is not tried again at the same port`() {
        phone.key = true
        phone.starts = Result.FAILED
        setup.connectPorts = setOf(40001)
        assertEquals(Step.FAILED, look())
        assertEquals(Step.FAILED, look())
        assertEquals(listOf("start 40001"), phone.done)
        assertTrue(phone.key)
        setup.again()
        assertEquals(Step.FAILED, look())
        assertEquals("asking again did nothing", 2, phone.done.size)
        // Wireless debugging off and on again gives another port.
        phone.starts = Result.DONE
        setup.connectPorts = setOf(40009)
        assertEquals(Step.READY, look())
    }

    @Test
    fun `where the way was left open it takes no Wi-Fi and no switch`() {
        phone.key = true
        phone.kept = true
        phone.wifi = false
        assertEquals(Step.READY, look())
        assertEquals(listOf("restart"), phone.done)
    }

    @Test
    fun `when that does not work it goes the ordinary way`() {
        phone.key = true
        phone.kept = true
        phone.answers = false
        assertEquals(Step.SWITCHES, look())
        phone.answers = true
        setup.connectPorts = setOf(40001)
        assertEquals(Step.READY, look())
        assertEquals("it is tried once", listOf("restart", "start 40001"), phone.done)
    }

    /** Any app can hold a port and say yes (ADR-0018). */
    @Test
    fun `a start that nobody answers for is not reported as done`() {
        phone.key = true
        phone.answers = false
        setup.connectPorts = setOf(40001)
        assertEquals(Step.FAILED, look())
    }

    @Test
    fun `a pairing port that went away asks for the pairing screen again`() {
        setup.connectPorts = setOf(40001)
        setup.pairingPorts = setOf(40002)
        assertEquals(Step.CODE, look())
        setup.pairingPorts = emptySet()
        assertEquals(Step.PAIR, look())
        setup.type("314159") // Late: there is nothing to try it on.
        assertEquals(Step.PAIR, look())
        assertTrue(phone.done.isEmpty())
    }
}
