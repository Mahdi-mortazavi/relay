package io.relay.app.net.lan

import android.os.RemoteException
import android.util.Log
import kotlinx.coroutines.delay
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** A helper that has started, by Shizuku ([ShizukuLink]) or without it ([OwnHelper]). */
class LanSession internal constructor(
    private val helper: ILanHelper,
    private val gone: AtomicBoolean,
    /** Whether it is Relay's own, started without Shizuku (ADR-0017, ADR-0018). */
    val own: Boolean,
    /** Where a PC finds the tunnel while this helper stands on the LAN. */
    val tunnelPort: Int,
    private val release: () -> Unit,
) {
    /** False once the helper has died or lost the phone's best address, or [close] was called. */
    val alive: Boolean get() = !gone.get()

    /** One at a time and in order, so a goodbye is out before the sockets close. */
    private val calls = Executors.newSingleThreadExecutor { work ->
        Thread(work, "relay-lan-calls").apply { isDaemon = true }
    }

    /** How many announcements in a row found the best address not held. Only [calls] touches it. */
    private var misses = 0

    /** Whether the helper holds [address]. Tries for a moment: a session just ended may still hold the ports. */
    suspend fun standsOn(address: String): Boolean {
        repeat(LOOKS) {
            if (!alive) return false
            if (ask { helper.listen(arrayOf(address)) }?.contains(address) == true) return true
            delay(LOOK_MS)
        }
        return false
    }

    /** Has the helper stand on these addresses, best first, and announce there. False when it is gone. */
    fun carry(beacons: Map<String, String>, leaving: Boolean): Boolean {
        if (!alive) return false
        val addresses = beacons.keys.toTypedArray()
        val texts = beacons.values.toTypedArray()
        try {
            calls.execute {
                ask {
                    val held = helper.listen(addresses)
                    helper.announce(addresses, texts, leaving)
                    misses = if (addresses.isEmpty() || addresses[0] in held) 0 else misses + 1
                    if (misses >= MAX_MISSES) {
                        Log.w(TAG, "the helper cannot hold ${addresses[0]}")
                        gone.set(true)
                    }
                }
            }
        } catch (_: RejectedExecutionException) {
            // Closed a moment ago; there is nothing left to announce.
        }
        return true
    }

    fun pcBehind(flowPort: Int): String? = if (alive) ask { helper.pcBehind(flowPort) } else null

    /** Lets go of the ports and ends the helper. With [wait], they are free on return. */
    fun close(wait: Boolean = false) {
        runCatching {
            calls.execute {
                ask { helper.listen(emptyArray()) }
                gone.set(true)
                runCatching { release() }
            }
        }
        calls.shutdown()
        if (wait) calls.awaitTermination(CLOSE_MS, TimeUnit.MILLISECONDS)
    }

    private fun <T> ask(question: () -> T): T? = try {
        question()
    } catch (e: RemoteException) {
        gone.set(true)
        Log.w(TAG, "the helper stopped answering", e)
        null
    } catch (e: RuntimeException) {
        gone.set(true)
        Log.w(TAG, "the helper refused", e)
        null
    }

    private companion object {
        const val TAG = "RelayLanSession"
        const val LOOKS = 20
        const val LOOK_MS = 100L
        const val MAX_MISSES = 5
        const val CLOSE_MS = 2_000L
    }
}
