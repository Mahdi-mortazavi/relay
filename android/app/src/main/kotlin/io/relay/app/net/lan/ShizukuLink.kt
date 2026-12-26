package io.relay.app.net.lan

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.Process
import android.os.RemoteException
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Relay's side of the LAN helper: whether Shizuku can start it, and the running
 * one (ADR-0013). Shevery speaks the same API to an app written for Shizuku, so
 * nothing here asks which of the two it is.
 */
object ShizukuLink {

    enum class State {
        NOT_RUNNING,

        /** Started as root. The helper needs only the shell's UID, so it is not run with more. */
        ROOT,
        NEEDS_PERMISSION,
        READY,
    }

    private val _state = MutableStateFlow(State.NOT_RUNNING)
    val state: StateFlow<State> = _state.asStateFlow()

    init {
        Shizuku.addBinderReceivedListenerSticky(::refresh)
        Shizuku.addBinderDeadListener(::refresh)
        Shizuku.addRequestPermissionResultListener { _, _ -> refresh() }
    }

    fun refresh() {
        _state.value = try {
            when {
                !Shizuku.pingBinder() || Shizuku.isPreV11() -> State.NOT_RUNNING
                Shizuku.getUid() != Process.SHELL_UID -> State.ROOT
                Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED -> State.NEEDS_PERMISSION
                else -> State.READY
            }
        } catch (_: RuntimeException) {
            State.NOT_RUNNING // It died between two of these questions.
        }
    }

    /** Shows Shizuku's own question. The answer arrives in [state]. */
    fun requestPermission() {
        refresh()
        if (state.value == State.NEEDS_PERMISSION) runCatching { Shizuku.requestPermission(PERMISSION_REQUEST) }
    }

    /** Starts the helper and tells it where Relay is, or null when that cannot be done. */
    suspend fun open(context: Context, endpointPort: Int, doorPort: Int, token: ByteArray): Session? {
        if (!awaitReady()) return null
        val gone = AtomicBoolean(false)
        val bound = CompletableDeferred<ILanHelper>()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                if (binder?.pingBinder() == true) bound.complete(ILanHelper.Stub.asInterface(binder))
            }

            override fun onServiceDisconnected(name: ComponentName?) = gone.set(true)
        }
        val version = context.packageManager.getPackageInfo(context.packageName, 0).longVersionCodeCompat()
        val args = Shizuku.UserServiceArgs(ComponentName(context.packageName, LanHelper::class.java.name))
            .daemon(false)
            // Its own for each session: a restart must not be handed the helper that is still ending.
            .tag("lan-${SystemClock.elapsedRealtimeNanos()}")
            .processNameSuffix("lan")
            .version(version)
        val release = { Shizuku.unbindUserService(args, connection, true) }
        var session: Session? = null
        try {
            Shizuku.bindUserService(args, connection)
            val helper = withTimeoutOrNull(START_MS) { bound.await() } ?: return null
            helper.open(endpointPort, doorPort, token)
            session = Session(helper, gone, release)
        } catch (e: CancellationException) {
            throw e
        } catch (e: RemoteException) {
            Log.w(TAG, "the helper did not start", e)
        } catch (e: RuntimeException) {
            Log.w(TAG, "the helper did not start", e)
        } finally {
            // Too late, refused, or Stop was pressed while it was starting.
            if (session == null) runCatching(release)
        }
        return session
    }

    /** Shizuku introduces itself shortly after an app starts, and sharing can start from a tile. */
    private suspend fun awaitReady(): Boolean {
        repeat(LOOKS) {
            refresh()
            if (state.value != State.NOT_RUNNING) return state.value == State.READY
            delay(LOOK_MS)
        }
        return false
    }

    @Suppress("DEPRECATION") // longVersionCode needs API 28; Relay's own codes fit an int.
    private fun android.content.pm.PackageInfo.longVersionCodeCompat(): Int = versionCode

    /** A helper that has started. */
    class Session internal constructor(
        private val helper: ILanHelper,
        private val gone: AtomicBoolean,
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
    }

    private const val TAG = "RelayShizuku"
    private const val PERMISSION_REQUEST = 47655
    private const val START_MS = 10_000L
    private const val LOOKS = 20
    private const val LOOK_MS = 100L
    private const val MAX_MISSES = 5
    private const val CLOSE_MS = 2_000L
}
