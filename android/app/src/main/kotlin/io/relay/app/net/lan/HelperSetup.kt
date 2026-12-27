package io.relay.app.net.lan

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap

/**
 * Starting the helper on the phone itself (ADR-0018): what the person has to do next, and
 * what Relay does once they have. [look] is called again and again by one caller; what
 * changes in between are the ports, the code and the phone's settings.
 */
class HelperSetup(private val phone: Phone) {

    enum class Step {
        /** Android's developer options are hidden until the build number is tapped. */
        DEVELOPER,
        WIFI,

        /** USB debugging and wireless debugging. */
        SWITCHES,

        /** Open Android's pairing screen. */
        PAIR,
        CODE,
        WRONG_CODE,
        WORKING,
        READY,
        FAILED,
    }

    interface Phone {
        fun developerOptions(): Boolean
        fun wifi(): Boolean
        fun usbDebugging(): Boolean
        fun paired(): Boolean

        /** With [LocalAdb.Result.DONE], [paired] is true from then on. */
        fun pair(port: Int, code: String): LocalAdb.Result
        fun start(port: Int): LocalAdb.Result

        /** Starts it where an earlier start left a way open, which takes no Wi-Fi (ADR-0020). */
        fun restart(): Boolean = false

        /** Whether the starter is really there, whatever the port it was started through said. */
        suspend fun starterAnswers(): Boolean
    }

    private val _step = MutableStateFlow(Step.WORKING)
    val step: StateFlow<Step> = _step.asStateFlow()

    /**
     * Every port announced as wireless debugging's, and as its pairing screen's. More than
     * one, because anything on the phone or its Wi-Fi can announce one too.
     */
    @Volatile var connectPorts: Set<Int> = emptySet()
    @Volatile var pairingPorts: Set<Int> = emptySet()

    @Volatile private var typed: String? = null

    /** What starting said at each port, so that none is tried again without a reason. */
    private val tried = ConcurrentHashMap<Int, LocalAdb.Result>()

    /** Pairing ports that had the wrong code, and ones where nobody answered as a phone does. */
    private var wrong: Set<Int> = emptySet()
    private var silent: Set<Int> = emptySet()

    fun type(text: String) {
        // A Persian keyboard has digits of its own.
        typed = text.mapNotNull { Character.digit(it, 10).takeIf { digit -> digit >= 0 } }.joinToString("")
    }

    /** The person asked once more, at ports that have failed. */
    fun again() {
        tried.clear()
        triedToRestart = false
    }

    @Volatile private var triedToRestart = false

    suspend fun look() {
        if (_step.value == Step.READY) return
        if (!triedToRestart) {
            triedToRestart = true
            if (phone.paired() && phone.restart() && phone.starterAnswers()) {
                _step.value = Step.READY
                return
            }
        }
        val connect = connectPorts
        val pairing = pairingPorts - silent
        val code = typed
        // Kept only while the other port, announced a moment later, is still to come.
        if (connect.isNotEmpty() || pairing.isEmpty()) typed = null
        // A new screen has a new code, and nothing wrong has been said to it.
        if ((pairing - wrong).isNotEmpty()) wrong = emptySet()
        _step.value = when {
            !phone.developerOptions() -> Step.DEVELOPER
            connect.isEmpty() && !phone.wifi() -> Step.WIFI
            connect.isEmpty() || !phone.usbDebugging() -> Step.SWITCHES
            phone.paired() && start(connect) -> Step.READY
            phone.paired() && connect.none { tried[it] == LocalAdb.Result.NOT_PAIRED } -> Step.FAILED
            code != null && pairing.isNotEmpty() -> pair(pairing, code, connect)
            wrong.isNotEmpty() -> Step.WRONG_CODE
            pairing.isNotEmpty() -> Step.CODE
            else -> Step.PAIR
        }
    }

    private suspend fun pair(ports: Set<Int>, code: String, connect: Set<Int>): Step {
        if (code.length == CODE_DIGITS) {
            _step.value = Step.WORKING
            for (port in ports) {
                when (phone.pair(port, code)) {
                    LocalAdb.Result.DONE -> {
                        tried.clear()
                        wrong = emptySet()
                        return if (start(connect)) Step.READY else Step.FAILED
                    }
                    LocalAdb.Result.WRONG_CODE -> wrong = wrong + port
                    // Its screen was closed, most likely, and the code went with it.
                    else -> silent = silent + port
                }
            }
            return if (wrong.isEmpty()) Step.PAIR else Step.WRONG_CODE
        }
        wrong = ports
        return Step.WRONG_CODE
    }

    /** Whether one of [ports] started it. Each is tried once. */
    private suspend fun start(ports: Set<Int>): Boolean {
        for (port in ports.filterNot(tried::containsKey)) {
            _step.value = Step.WORKING
            val said = phone.start(port)
            if (said == LocalAdb.Result.DONE && phone.starterAnswers()) return true
            tried[port] = if (said == LocalAdb.Result.NOT_PAIRED) said else LocalAdb.Result.FAILED
        }
        return false
    }

    private companion object {
        const val CODE_DIGITS = 6
    }
}
