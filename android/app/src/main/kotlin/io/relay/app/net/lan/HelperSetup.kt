package io.relay.app.net.lan

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Starting the helper on the phone itself (ADR-0018): what the person has to do next, and
 * what Relay does once they have. [look] is called again and again by one caller; what
 * changes in between are the two ports, the code and the phone's settings.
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

        /** Whether the starter is really there, whatever the port it was started through said. */
        suspend fun starterAnswers(): Boolean
        fun forget()
    }

    private val _step = MutableStateFlow(Step.WORKING)
    val step: StateFlow<Step> = _step.asStateFlow()

    /** Where wireless debugging listens, and where its pairing screen does, while they are announced. */
    @Volatile var connectPort: Int? = null
    @Volatile var pairingPort: Int? = null

    @Volatile private var typed: String? = null
    private var wrongAt: Int? = null
    @Volatile private var failedAt: Int? = null

    fun type(text: String) {
        // A Persian keyboard has digits of its own.
        typed = text.mapNotNull { Character.digit(it, 10).takeIf { digit -> digit >= 0 } }.joinToString("")
    }

    /** The person asked once more, at a port that has failed. */
    fun again() {
        failedAt = null
    }

    suspend fun look() {
        if (_step.value == Step.READY) return
        val connect = connectPort
        val pairing = pairingPort
        val code = typed
        // Kept only while the other port, announced a moment later, is still to come.
        if (connect != null || pairing == null) typed = null
        if (pairing != null && pairing != wrongAt) wrongAt = null
        _step.value = when {
            !phone.developerOptions() -> Step.DEVELOPER
            connect == null && !phone.wifi() -> Step.WIFI
            connect == null || !phone.usbDebugging() -> Step.SWITCHES
            phone.paired() -> start(connect)
            code != null && pairing != null -> pair(pairing, code, connect)
            wrongAt != null -> Step.WRONG_CODE
            pairing != null -> Step.CODE
            else -> Step.PAIR
        }
    }

    private suspend fun pair(port: Int, code: String, connect: Int): Step {
        if (code.length == CODE_DIGITS) {
            _step.value = Step.WORKING
            when (phone.pair(port, code)) {
                LocalAdb.Result.DONE -> return start(connect)
                LocalAdb.Result.WRONG_CODE -> Unit
                // Its screen was closed, most likely. The code went with it.
                else -> {
                    pairingPort = null
                    return Step.PAIR
                }
            }
        }
        wrongAt = port
        return Step.WRONG_CODE
    }

    private suspend fun start(port: Int): Step {
        if (port == failedAt) return Step.FAILED
        _step.value = Step.WORKING
        when (phone.start(port)) {
            LocalAdb.Result.DONE -> if (phone.starterAnswers()) return Step.READY
            LocalAdb.Result.NOT_PAIRED -> {
                phone.forget()
                return Step.PAIR
            }
            else -> Unit
        }
        failedAt = port
        return Step.FAILED
    }

    private companion object {
        const val CODE_DIGITS = 6
    }
}
