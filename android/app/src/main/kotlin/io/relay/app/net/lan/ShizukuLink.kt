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

    /** Whether it could start the helper right now. */
    fun ready(): Boolean {
        refresh()
        return state.value == State.READY
    }

    /** Shows Shizuku's own question. The answer arrives in [state]. */
    fun requestPermission() {
        refresh()
        if (state.value == State.NEEDS_PERMISSION) runCatching { Shizuku.requestPermission(PERMISSION_REQUEST) }
    }

    /** Starts the helper and tells it where Relay is, or null when that cannot be done. */
    suspend fun open(context: Context, endpointPort: Int, doorPort: Int, token: ByteArray, tunnelPort: Int): LanSession? {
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
        var session: LanSession? = null
        try {
            Shizuku.bindUserService(args, connection)
            val helper = withTimeoutOrNull(START_MS) { bound.await() } ?: return null
            helper.open(endpointPort, doorPort, token, tunnelPort)
            session = LanSession(helper, gone, own = false, tunnelPort, release)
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

    private const val TAG = "RelayShizuku"
    private const val PERMISSION_REQUEST = 47655
    private const val START_MS = 10_000L
    private const val LOOKS = 20
    private const val LOOK_MS = 100L
}
