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
        val done = mutableListOf<String>()

        override fun developerOptions() = developer
        override fun wifi() = wifi
        override fun usbDebugging() = usb
        override fun paired() = key
        override fun pair(port: Int, code: String): Result {
            done += "pair $port $code"
            return if (code == this.code) Result.DONE.also { key = true } else Result.WRONG_CODE
        }
        override fun start(port: Int): Result = starts.also { done += "start $port" }
        override suspend fun starterAnswers() = answers
        override fun forget() {
            done += "forget"
            key = false
        }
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
        setup.connectPort = 40001
        assertEquals(Step.PAIR, look())
        setup.pairingPort = 40002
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
        setup.connectPort = 40001
        assertEquals(Step.READY, look())
        assertEquals(listOf("start 40001"), phone.done)
        look()
        assertEquals("it was started twice", 1, phone.done.size)
    }

    @Test
    fun `it says that Wi-Fi is needed, unless wireless debugging is already there`() {
        phone.wifi = false
        assertEquals(Step.WIFI, look())
        setup.connectPort = 40001
        assertEquals(Step.PAIR, look())
    }

    /** Turning USB debugging on later restarts adbd, which would end what was just started. */
    @Test
    fun `nothing starts while USB debugging is off`() {
        phone.key = true
        phone.usb = false
        setup.connectPort = 40001
        assertEquals(Step.SWITCHES, look())
        assertTrue(phone.done.isEmpty())
        phone.usb = true
        assertEquals(Step.READY, look())
    }

    @Test
    fun `a wrong code is asked for again and not tried twice`() {
        setup.connectPort = 40001
        setup.pairingPort = 40002
        setup.type("000000")
        assertEquals(Step.WRONG_CODE, look())
        assertEquals(Step.WRONG_CODE, look())
        assertEquals(listOf("pair 40002 000000"), phone.done)
        // Android closes its screen after that. The words still have to say why.
        setup.pairingPort = null
        assertEquals(Step.WRONG_CODE, look())
        setup.pairingPort = 40003
        assertEquals(Step.CODE, look())
        setup.type("314159")
        assertEquals(Step.READY, look())
    }

    @Test
    fun `a code typed on a Persian keyboard is the same code`() {
        setup.connectPort = 40001
        setup.pairingPort = 40002
        setup.type(" ۳۱۴ ۱۵۹ ")
        assertEquals(Step.READY, look())
    }

    @Test
    fun `a code typed before the other port was found is not lost`() {
        setup.pairingPort = 40002
        setup.type("314159")
        assertEquals(Step.SWITCHES, look())
        setup.connectPort = 40001
        assertEquals(Step.READY, look())
    }

    @Test
    fun `what cannot be a code never reaches the phone`() {
        setup.connectPort = 40001
        setup.pairingPort = 40002
        for (text in listOf("", "31415", "3141592", "abcdef")) {
            setup.type(text)
            assertEquals(Step.WRONG_CODE, look())
        }
        assertTrue(phone.done.isEmpty())
    }

    /** It was removed from Android's list of paired devices, or Android let it lapse. */
    @Test
    fun `a pairing the phone no longer knows is dropped and made again`() {
        phone.key = true
        phone.starts = Result.NOT_PAIRED
        setup.connectPort = 40001
        assertEquals(Step.PAIR, look())
        assertEquals(listOf("start 40001", "forget"), phone.done)
        assertFalse(phone.key)
    }

    @Test
    fun `another failure keeps the pairing and is not tried again at the same port`() {
        phone.key = true
        phone.starts = Result.FAILED
        setup.connectPort = 40001
        assertEquals(Step.FAILED, look())
        assertEquals(Step.FAILED, look())
        assertEquals(listOf("start 40001"), phone.done)
        assertTrue(phone.key)
        setup.again()
        assertEquals(Step.FAILED, look())
        assertEquals("asking again did nothing", 2, phone.done.size)
        // Wireless debugging off and on again gives another port.
        phone.starts = Result.DONE
        setup.connectPort = 40009
        assertEquals(Step.READY, look())
    }

    /** Any app can hold a port and say yes (ADR-0018). */
    @Test
    fun `a start that nobody answers for is not reported as done`() {
        phone.key = true
        phone.answers = false
        setup.connectPort = 40001
        assertEquals(Step.FAILED, look())
    }

    @Test
    fun `a pairing port that went away asks for the pairing screen again`() {
        setup.connectPort = 40001
        setup.pairingPort = 40002
        assertEquals(Step.CODE, look())
        setup.pairingPort = null
        assertEquals(Step.PAIR, look())
        setup.type("314159") // Late: there is nothing to try it on.
        assertEquals(Step.PAIR, look())
        assertTrue(phone.done.isEmpty())
    }
}
