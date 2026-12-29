package io.relay.app.net.lan

import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.RemoteException
import android.util.Log
import io.relay.app.net.PairingServer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Relay's side of its own helper, which a PC starts over the cable (ADR-0017) or the
 * person on the phone (ADR-0018): what a PC
 * is answered, what the person is asked, and the helper that has come.
 * Contract: /shared/pairing-beacon.md → "Relay's own helper, started over the cable".
 */
object OwnHelper {

    /** What the person said to a PC starting it. Kept, so they are asked once. */
    enum class Consent { UNASKED, ALLOWED, DENIED }

    /** The running service, as far as a PC's questions need it. */
    interface Sharing {
        /** Whether a helper would be used now: sharing on a network, with a VPN around Relay. */
        fun wantsHelper(): Boolean

        /** The address this phone shares on, and the tunnel port there; null when not sharing on a network. */
        fun place(): Pair<String, Int>?

        /** Whether a helper stands there. */
        fun helped(): Boolean
    }

    /** A PC's request that is waiting for the person. */
    class Question internal constructor(val pc: String?) {
        internal val answer = CompletableDeferred<Boolean>()
    }

    @Volatile
    var sharing: Sharing? = null

    private val _question = MutableStateFlow<Question?>(null)
    val question: StateFlow<Question?> = _question.asStateFlow()

    /** Counts the answers, for a screen that shows what was answered. */
    private val _consent = MutableStateFlow(0)
    val consent: StateFlow<Int> = _consent.asStateFlow()

    /** Set while a session waits for the helper it called. */
    private var expected: CompletableDeferred<ILanHelper>? = null

    /** Relay's life, for the helper to watch: it ends when the process that holds this does. */
    val life: IBinder by lazy { Binder() }

    // --- a PC on the cable, through HelperProvider -------------------------------------

    /** Answers "may I start it?". Suspends while the person decides. */
    suspend fun ask(
        pc: String?,
        host: String?,
        consent: () -> Consent,
        remember: (Consent) -> Unit,
        patienceMs: Long = ANSWER_MS,
    ): String {
        val here = sharing ?: return NO
        val place = here.place() ?: return NO
        // The PC looks for a phone at another address than this one.
        if (host != null && host != place.first) return NO
        if (here.helped()) return running(here)
        if (!here.wantsHelper()) return NO
        if (consent() == Consent.UNASKED) {
            val asked = synchronized(this) { _question.value ?: Question(clean(pc)).also { _question.value = it } }
            val allowed = withTimeoutOrNull(patienceMs) { asked.answer.await() }
            synchronized(this) { if (_question.value === asked) _question.value = null }
            if (allowed == null) return NO // Nobody looked. Asked again another time.
            remember(if (allowed) Consent.ALLOWED else Consent.DENIED)
            _consent.update { it + 1 }
        }
        return if (consent() == Consent.ALLOWED) START else DENIED
    }

    /** The person's answer to [asked], from the dialog or the notification. */
    fun answer(asked: Question?, allowed: Boolean) {
        asked?.answer?.complete(allowed)
    }

    /** The person started it on the phone itself (ADR-0018), which says yes to it. */
    fun allowed(remember: (Consent) -> Unit) {
        remember(Consent.ALLOWED)
        _consent.update { it + 1 }
    }

    /** Whether a starter that was just started is there. */
    suspend fun starterAnswers(): Boolean {
        // A session that wants the helper calls it by itself, and one touch more would be in its way.
        if (sharing?.wantsHelper() == true && await() != NO) return true
        repeat(STARTER_LOOKS) {
            if (touch()) return true
            delay(LOOK_MS)
        }
        return false
    }

    /** Answers "is it there yet?", when it is or after a while. */
    suspend fun await(patienceMs: Long = STAND_MS): String = withTimeoutOrNull(patienceMs) {
        var said = NO
        while (said == NO) {
            said = sharing?.takeIf { it.helped() }?.let(::running) ?: NO
            if (said == NO) delay(LOOK_MS)
        }
        said
    } ?: NO

    private fun running(here: Sharing): String = here.place()?.let { (host, port) -> "$RUNNING $host $port" } ?: NO

    /** The PC's name comes over adb, but it is shown to a person: the same rule as in the pairing exchange. */
    private fun clean(pc: String?): String? =
        pc?.filter { !it.isISOControl() && Character.getType(it) != Character.FORMAT.toInt() }
            ?.trim()?.take(PairingServer.MAX_NAME)?.takeIf { it.isNotEmpty() }

    // --- the helper --------------------------------------------------------------------

    /** A helper has introduced itself. False when nobody called it, and then it ends. */
    fun arrived(helper: ILanHelper): Boolean = synchronized(this) {
        val slot = expected
        expected = null
        slot?.complete(helper) == true
    }

    /**
     * Calls the helper, by touching the port its starter waits on, and waits for it to
     * introduce itself. Null when no starter is there, which costs one refused connection
     * on loopback, and when something else holds the port and nobody comes. [coming] hears
     * that a starter was there, which is some seconds before the helper is on a slow phone.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun call(patienceMs: Long = START_MS, coming: () -> Unit = {}): ILanHelper? {
        val slot = CompletableDeferred<ILanHelper>()
        synchronized(this) { expected = slot }
        var came: ILanHelper? = null
        try {
            if (touch()) {
                coming()
                came = withTimeoutOrNull(patienceMs) { slot.await() }
            }
            return came
        } finally {
            // One that comes later is turned away.
            synchronized(this) { if (expected === slot) expected = null }
            // One that came as this gave up was told to stay, and nobody else has it.
            if (came == null && slot.isCompleted) end(slot.getCompleted())
        }
    }

    /** Tells the [helper] that came where Relay is. Null, and the helper ended, when that fails. */
    fun open(helper: ILanHelper, endpointPort: Int, doorPort: Int, token: ByteArray, tunnelPort: Int): LanSession? = try {
        val gone = AtomicBoolean(false)
        helper.asBinder().linkToDeath({ gone.set(true) }, 0)
        helper.open(endpointPort, doorPort, token, tunnelPort)
        LanSession(helper, gone, own = true, tunnelPort) { helper.destroy() }
    } catch (e: RemoteException) {
        Log.w(TAG, "the helper did not start", e)
        null
    } catch (e: RuntimeException) {
        Log.w(TAG, "the helper refused", e)
        end(helper)
        null
    }

    /** The call ends the process that should answer it, so it always fails. */
    fun end(helper: ILanHelper) {
        runCatching { helper.destroy() }
    }

    /**
     * Has a waiting starter find out that it was turned off. The helper it is running
     * may still be ending, so this tries for a while.
     */
    fun dismiss() {
        thread(isDaemon = true, name = "relay-helper-dismiss") {
            repeat(DISMISS_TRIES) {
                if (touch()) return@thread
                Thread.sleep(DISMISS_PAUSE_MS)
            }
        }
    }

    /** Whether the way back that ADR-0020 keeps is open. The switch alone does not say: a restart closes it. */
    fun canComeBack(): Boolean = touch(KEPT_PORT)

    private fun touch(port: Int = STARTER_PORT): Boolean = runCatching {
        Socket().use { it.connect(InetSocketAddress(PairingServer.LOOPBACK, port), TOUCH_MS) }
    }.isSuccess

    /** Before Android 10 the phone has no `nc` for the starter to wait in. */
    val supported: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

    const val STARTER_PORT = 47656

    /** adb's own, as `KeptPort` in /wg/internal/localadb. */
    const val KEPT_PORT = 5555
    const val AUTHORITY = "io.relay.app.helper"

    const val START = "start"
    const val RUNNING = "running"
    const val DENIED = "denied"
    const val NO = "no"

    private const val TAG = "RelayOwnHelper"
    private const val ANSWER_MS = 60_000L
    private const val STAND_MS = 15_000L
    private const val START_MS = 10_000L
    private const val LOOK_MS = 200L
    private const val TOUCH_MS = 300
    private const val STARTER_LOOKS = 40
    private const val DISMISS_TRIES = 30
    private const val DISMISS_PAUSE_MS = 500L
}
