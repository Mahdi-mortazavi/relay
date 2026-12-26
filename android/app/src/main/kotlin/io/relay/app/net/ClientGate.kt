package io.relay.app.net

import io.relay.app.core.TrustProof
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentHashMap

/**
 * Decides whether a computer may use this phone's proxy, by asking the person
 * holding the phone.
 *
 * This is what makes a two-digit pairing code defensible. The code picks a
 * phone out of the ones announcing themselves; it cannot also be the thing that
 * keeps strangers out, because ninety values is not a secret. The gate is: the
 * first connection from an address nobody has approved stops and waits for a
 * human. Contract: /shared/pairing-beacon.md, "Approval".
 *
 * Decisions about an *address* last for the sharing session and are never
 * persisted. A decision remembered across sessions is a decision made about a
 * network you may have since left, and an address is something anyone can hold
 * for a moment. What can be remembered is a *key*: see [TrustedDevices] and
 * ADR-0012, which is why [authorize] can carry one and [admit] exists.
 */
class ClientGate(
    private val timeoutMs: Long = TIMEOUT_MS,
    /**
     * Called when the person chose "Always allow" for a computer that proved its
     * key, with that key and the name it gave. Where the list lives is not this
     * class's business; it only knows the moment a person decided.
     */
    private val onRemember: (key: ByteArray, name: String?) -> Unit = { _, _ -> },
) {
    enum class Decision { ALLOWED, DENIED }

    /** A client waiting on a person. Null when nothing is pending. */
    /**
     * A client waiting on a person. [name] is what the PC called itself in its
     * request (/shared/pairing-beacon.md → "The pairing exchange"), already
     * sanitised, or null when it sent none. It is display data only: the
     * decision is still keyed by [address], because a name is whatever the
     * sender chose to type.
     */
    data class Pending(
        val address: String,
        val name: String? = null,
        /**
         * The computer's P-256 key, base64, **only if it proved it holds it**
         * (/shared/pairing-beacon.md → "Trusted computers"). Non-null is what
         * lets the prompt offer "Always allow"; an unproven key is never put
         * here, so a key cannot be enrolled by someone who does not own it.
         */
        val provenKey: String? = null,
        /** Which prompt this is: two askers can share an address, as everything on loopback does. */
        val id: Long = 0,
    )

    private val decisions = ConcurrentHashMap<String, Decision>()

    /**
     * The prompt on screen and the promise it answers, held together: found by
     * address, an answer could reach the next asker on loopback.
     *
     * Deliberately a CompletableDeferred rather than a raw continuation. A
     * continuation resumed by hand runs the rest of the coroutine *inline, on
     * whatever thread called resume* -- which here is the UI thread, the moment
     * someone taps Allow. The coroutine that continues is the one that goes on
     * to relay the connection, so tapping Allow would have run socket I/O on
     * the main thread: a frozen app, and on Android a
     * NetworkOnMainThreadException. Completing a deferred instead wakes the
     * waiter on its own dispatcher, where it belongs.
     */
    private class Asked(val prompt: Pending, val answer: CompletableDeferred<Decision>)

    @Volatile
    private var asked: Asked? = null
    private val queue = Mutex()

    /** Loopback prompts since a person last allowed one. See [MAX_LOOPBACK_PROMPTS]. */
    @Volatile
    private var loopbackPrompts = 0
    private var lastId = 0L

    private val _pending = MutableStateFlow<Pending?>(null)

    /** The address currently waiting for an answer, for the UI to prompt about. */
    val pending: StateFlow<Pending?> = _pending.asStateFlow()

    /**
     * Suspends until the person allows or denies [address], returning at once
     * if they have already decided about it this session.
     *
     * Silence is a denial. A phone in a pocket must fail closed, or "I did not
     * notice the prompt" becomes "anyone on this network may use my data".
     */
    suspend fun authorize(address: String, name: String? = null, provenKey: ByteArray? = null): Boolean {
        decisions[address]?.let { return it == Decision.ALLOWED }

        // One prompt at a time: two computers connecting together must not race
        // to replace each other's dialog, leaving one waiting on an answer the
        // person was never shown.
        return queue.withLock {
            decisions[address]?.let { return@withLock it == Decision.ALLOWED }
            if (isLoopback(address) && loopbackPrompts++ >= MAX_LOOPBACK_PROMPTS) return@withLock false
            val answer = CompletableDeferred<Decision>()
            val prompt = Pending(address, name, provenKey?.let(TrustProof::encode), ++lastId)
            asked = Asked(prompt, answer)
            _pending.value = prompt
            var answered = true
            val decision = try {
                withTimeout(timeoutMs) { answer.await() }
            } catch (_: TimeoutCancellationException) {
                answered = false
                Decision.DENIED
            } finally {
                _pending.compareAndSet(prompt, null)
            }
            // Only a person's answer is remembered.
            //
            // Refusing on silence is right and stays: a phone in a pocket must
            // fail closed. Recording that refusal was not. Nobody decided
            // anything, and yet every later attempt from that computer was
            // turned away in milliseconds without anyone being asked -- so the
            // one prompt that was missed was the only prompt there would ever
            // be, and the person was left pressing Connect against a phone that
            // had quietly stopped listening to them.
            //
            // Reproduced on hardware: one missed prompt, and the next request
            // came back ERR_PAIRING_DENIED in 0.03s with no dialog. The only
            // way out was restarting sharing, which is what toggling a VPN
            // happens to do -- which is why this was reported as a VPN bug.
            if (answered) keep(address, decision)
            if (isLoopback(address) && decision == Decision.ALLOWED) loopbackPrompts = 0
            decision == Decision.ALLOWED
        }
    }

    /**
     * Called by the UI when the person answers. Returns immediately: completing
     * the promise hands the waiting coroutine back to its own dispatcher rather
     * than running it here.
     *
     * [id] is the prompt that was on screen. An answer that lands after another
     * asker took its place is dropped, not given to that one.
     */
    fun resolve(address: String, allowed: Boolean, remember: Boolean = false, id: Long? = null) {
        val now = asked?.takeIf { it.prompt.address == address && (id == null || it.prompt.id == id) }
        if (id != null && now == null) return
        val decision = if (allowed) Decision.ALLOWED else Decision.DENIED
        // Read before the prompt is cleared below. Remembering needs a key that
        // was proven for *this* prompt: nothing else can make a computer trusted.
        val prompt = now?.prompt?.takeIf { it == _pending.value }
        if (allowed && remember) {
            prompt?.provenKey?.let(TrustProof::decode)?.let { onRemember(it, prompt.name) }
        }
        keep(address, decision)
        now?.answer?.complete(decision)
        now?.let { _pending.compareAndSet(it.prompt, null) }
    }

    /**
     * Lets [address] through for the rest of this sharing session without asking,
     * because the computer behind it proved a key the person already trusts.
     * The address decision is still per session and dies with it, exactly as if
     * the person had tapped Allow.
     */
    fun admit(address: String) {
        keep(address, Decision.ALLOWED)
    }

    /**
     * Remembers an answer for the session, unless the address is loopback: that is
     * the PC on an `adb forward` cable and also every app on this phone, and an
     * answer about one must not hand a key to the other.
     */
    private fun keep(address: String, decision: Decision) {
        if (!isLoopback(address)) decisions[address] = decision
    }

    /** True when [address] has already been decided, either way. */
    fun isKnown(address: String): Boolean = decisions.containsKey(address)

    /** Forgets every decision. Called when sharing stops. */
    fun reset() {
        decisions.clear()
        loopbackPrompts = 0
        asked?.answer?.complete(Decision.DENIED)
        _pending.value = null
    }

    companion object {
        const val TIMEOUT_MS = 60_000L

        /**
         * How many loopback requests in a row may go unallowed before they stop
         * reaching the person. Their answers are not remembered, so without a limit
         * any app on the phone could keep a prompt on screen.
         */
        const val MAX_LOOPBACK_PROMPTS = 3

        /** The PC on a USB cable, or any app on this phone: they cannot be told apart. */
        fun isLoopback(address: String): Boolean = address.startsWith("127.") || address == "::1"
    }
}
