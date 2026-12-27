package io.relay.app.service

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.provider.Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS
import android.provider.Settings.ACTION_DEVICE_INFO_SETTINGS
import android.provider.Settings.Global
import androidx.annotation.StringRes
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import androidx.core.app.ServiceCompat
import io.relay.app.MainActivity
import io.relay.app.R
import io.relay.app.net.lan.HelperSetup
import io.relay.app.net.lan.HelperSetup.Step
import io.relay.app.net.lan.LocalAdb
import io.relay.app.net.lan.OwnHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.net.NetworkInterface
import kotlin.coroutines.resume

/**
 * Leads the person through starting Relay's helper on the phone itself (ADR-0018).
 *
 * In the foreground, because they are in Android's Settings while it works. Its
 * notification says the next step, and is where Android's code is typed: the screen that
 * shows the code forgets it when it is left.
 */
class HelperSetupService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val adb by lazy { LocalAdb(this) }
    private var setup: HelperSetup? = null
    private var stopLooking = {}

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> begin()
            ACTION_CODE -> {
                val text = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(KEY_CODE)
                // Without a setup, the notification outlived a process that was killed.
                val current = setup ?: return START_NOT_STICKY.also { stopSelf() }
                current.type(text?.toString().orEmpty())
                // Android shows its spinner until the notification is posted again.
                show(Step.WORKING)
            }
            else -> finish(null)
        }
        return START_NOT_STICKY
    }

    private fun begin() {
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notice(Step.WORKING), type)
        setup?.let { running ->
            shown = Step.WORKING
            until = SystemClock.elapsedRealtime() + PATIENCE_MS
            return running.again()
        }
        // Pressing the button is the consent that a PC on the cable has to ask for (ADR-0017).
        OwnHelper.allowed { Settings(this).ownHelper = it }
        until = SystemClock.elapsedRealtime() + PATIENCE_MS
        val current = HelperSetup(phone).also { setup = it }
        val found = Channel<Found>(Channel.UNLIMITED)
        val connect = watch(CONNECT, found)
        val pairing = watch(PAIRING, found)
        stopLooking = { connect(); pairing() }
        scope.launch { for (one in found) follow(one, found, current) }
        scope.launch {
            val telling = launch { current.step.collect { _step.value = it } }
            while (SystemClock.elapsedRealtime() < until) {
                current.look()
                val step = current.step.value
                if (step == Step.READY) break
                // Only a change: a redraw takes the keyboard from someone typing.
                if (step != shown) {
                    LocalLog.info(LocalLog.Area.LINK, "Starting the helper on this phone", "step" to step.name)
                    show(step)
                }
                delay(LOOK_MS)
            }
            telling.cancel()
            finish(Step.READY.takeIf { current.step.value == it })
        }
    }

    @Volatile private var until = 0L

    /** What the notification says now. */
    @Volatile private var shown: Step? = null

    private fun show(step: Step) {
        shown = step
        @Suppress("MissingPermission") // Without it nothing shows, and the screen says so.
        NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, notice(step))
    }

    /** Ends, and leaves only the word that it worked. */
    private fun finish(last: Step?) {
        LocalLog.info(LocalLog.Area.LINK, "Starting the helper on this phone", "ended" to (last?.name ?: "without it"))
        _step.value = last
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        if (last != null) {
            @Suppress("MissingPermission")
            NotificationManagerCompat.from(this).notify(DONE_ID, notice(last))
        }
        stopSelf()
    }

    override fun onDestroy() {
        stopLooking()
        scope.cancel()
        if (_step.value != Step.READY) _step.value = null
        super.onDestroy()
    }

    private val phone = object : HelperSetup.Phone {
        override fun developerOptions() = on(Global.DEVELOPMENT_SETTINGS_ENABLED)
        override fun usbDebugging() = on(Global.ADB_ENABLED)
        override fun wifi(): Boolean {
            val networks = getSystemService(ConnectivityManager::class.java)
            @Suppress("DEPRECATION") // With a VPN on, the default network is the VPN.
            return networks.allNetworks.any {
                networks.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
            }
        }
        override fun paired() = adb.paired()
        override fun pair(port: Int, code: String) = adb.pair(port, code)
        override fun start(port: Int) = adb.start(port, Settings(this@HelperSetupService).keepHelper)
        override fun restart() = Settings(this@HelperSetupService).keepHelper && adb.restart() == LocalAdb.Result.DONE
        override suspend fun starterAnswers() = OwnHelper.starterAnswers()
    }

    private fun on(setting: String) = Global.getInt(contentResolver, setting, 0) != 0

    // --- where wireless debugging listens ------------------------------------------------

    /** Something was announced, or with a null [service] is no longer. */
    private class Found(val type: String, val name: String, val service: NsdServiceInfo?, val again: Boolean = false)

    /** Watches one kind of announcement, and returns how to stop. */
    private fun watch(type: String, found: Channel<Found>): () -> Unit {
        val manager = getSystemService(NsdManager::class.java)
        val listener = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(service: NsdServiceInfo) {
                found.trySend(Found(type, service.serviceName, service))
            }
            override fun onServiceLost(service: NsdServiceInfo) {
                found.trySend(Found(type, service.serviceName, null))
            }
            override fun onDiscoveryStarted(type: String) = Unit
            override fun onDiscoveryStopped(type: String) = Unit
            override fun onStartDiscoveryFailed(type: String, error: Int) {
                LocalLog.warn(LocalLog.Area.LINK, "Cannot look for wireless debugging", "error" to error.toString())
            }
            override fun onStopDiscoveryFailed(type: String, error: Int) = Unit
        }
        // Android 17 may throw when the local network was refused. The words for the switches
        // are then what the person sees, and the cable is still there.
        runCatching { manager.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener) }
            .onFailure { LocalLog.warn(LocalLog.Area.LINK, "Cannot look for wireless debugging", "error" to it.toString()) }
        return { runCatching { manager.stopServiceDiscovery(listener) } }
    }

    /** What is announced now, by kind and name, and the port of each once it is known. Only [follow] touches it. */
    private val announced = mutableMapOf<Pair<String, String>, Int?>()

    /** One at a time: Android 11 refuses a second resolve while one runs. */
    private suspend fun follow(found: Found, queue: Channel<Found>, setup: HelperSetup) {
        val key = found.type to found.name
        when {
            found.service == null -> announced.remove(key)
            // Put back by a failed resolve, and withdrawn since.
            found.again && key !in announced -> return
            else -> {
                announced[key] = null
                val there = resolve(found.service)
                if (there == null) {
                    // After the others: a phone that has left the Wi-Fi must not be in their way.
                    delay(LOOK_MS)
                    queue.trySend(Found(found.type, found.name, found.service, again = true))
                    return
                }
                // Another phone on this Wi-Fi may have its own wireless debugging on. What
                // lies about its address only adds a port that is tried and does nothing.
                val here = runCatching { NetworkInterface.getByInetAddress(there.host) }.getOrNull() != null
                if (here) announced[key] = there.port
            }
        }
        val ports = announced.filterKeys { it.first == found.type }.values.filterNotNull().toSet()
        if (found.type == CONNECT) setup.connectPorts = ports else setup.pairingPorts = ports
    }

    /** Android 11 goes on with a resolve nobody waits for, and refuses this client another until it ends. */
    private var resolver: NsdManager? = null

    @Suppress("DEPRECATION") // Its successor needs Android 14.
    private suspend fun resolve(service: NsdServiceInfo): NsdServiceInfo? {
        val manager = resolver ?: createPackageContext(packageName, 0).getSystemService(NsdManager::class.java).also { resolver = it }
        var answered = false
        val there = withTimeoutOrNull(RESOLVE_MS) {
            suspendCancellableCoroutine<NsdServiceInfo?> { waiting ->
                manager.resolveService(
                    service,
                    object : NsdManager.ResolveListener {
                        override fun onServiceResolved(info: NsdServiceInfo) {
                            answered = true
                            if (waiting.isActive) waiting.resume(info)
                        }
                        override fun onResolveFailed(info: NsdServiceInfo, error: Int) {
                            answered = true
                            if (waiting.isActive) waiting.resume(null)
                        }
                    },
                )
            }
        }
        if (!answered) resolver = null // The next one is asked by a client of its own.
        return there?.takeIf { it.host != null }
    }

    // --- what the person sees -------------------------------------------------------------

    private fun notice(step: Step): Notification {
        ApprovalNotice.createChannel(this)
        val words = AppLanguage.words(this)
        val text = words.getString(textOf(step))
        val builder = NotificationCompat.Builder(this, ApprovalNotice.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_shortcut_start)
            .setContentTitle(words.getString(R.string.settings_vpn))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
        if (step != Step.CODE && step != Step.WRONG_CODE) {
            // Not on those two: leaving Android's screen closes it, and the code with it.
            builder.setContentIntent(
                PendingIntent.getActivity(this, 0, screenFor(step), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE),
            )
        }
        if (step == Step.READY) return builder.setAutoCancel(true).build()
        if (step == Step.CODE || step == Step.WRONG_CODE) {
            // Android writes what was typed into the intent, so this one is mutable. It names
            // this class, so nobody else can be sent it.
            val mutable = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            val code = PendingIntent.getService(this, 1, intent(this, ACTION_CODE), PendingIntent.FLAG_UPDATE_CURRENT or mutable)
            builder.addAction(
                NotificationCompat.Action.Builder(0, words.getString(R.string.phone_start_type_code), code)
                    .addRemoteInput(RemoteInput.Builder(KEY_CODE).setLabel(words.getString(R.string.phone_start_code_label)).build())
                    .build(),
            )
        }
        val stop = PendingIntent.getService(this, 2, intent(this, ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        return builder.setOngoing(true).addAction(0, words.getString(R.string.phone_start_cancel), stop).build()
    }

    /**
     * [settingsFor], naming the one screen that opens. A notification hands its intent to
     * the system to send later, and one without a name could be answered by any app that
     * claims the action. Relay itself where the phone has no such screen.
     */
    private fun screenFor(step: Step): Intent {
        val settings = settingsFor(step)
        val screen = packageManager.resolveActivity(settings, PackageManager.MATCH_SYSTEM_ONLY)?.activityInfo
            ?: return Intent(this, MainActivity::class.java)
        settings.setClassName(screen.packageName, screen.name)
        return settings
    }

    companion object {
        private val _step = MutableStateFlow<Step?>(null)

        /** The step it is at, [Step.READY] once it has worked, or null when nothing is going on. */
        val step: StateFlow<Step?> = _step.asStateFlow()

        fun start(context: Context) {
            context.startForegroundService(intent(context, ACTION_START))
        }

        /** The person turned the helper off, so nothing may go on to start one, or say that it is ready. */
        fun cancel(context: Context) {
            _step.value = null
            context.stopService(Intent(context, HelperSetupService::class.java))
        }

        /** Android's code can only be typed in a notification. */
        fun mayNotify(context: Context): Boolean {
            val manager = NotificationManagerCompat.from(context)
            return manager.areNotificationsEnabled() &&
                manager.getNotificationChannel(ApprovalNotice.CHANNEL_ID)?.importance != NotificationManagerCompat.IMPORTANCE_NONE
        }

        private fun intent(context: Context, action: String) =
            Intent(context, HelperSetupService::class.java).setAction(action)

        @StringRes
        fun textOf(step: Step): Int = when (step) {
            Step.DEVELOPER -> R.string.phone_start_developer
            Step.WIFI -> R.string.phone_start_wifi
            Step.SWITCHES -> R.string.phone_start_switches
            Step.PAIR -> R.string.phone_start_pair
            Step.CODE -> R.string.phone_start_code
            Step.WRONG_CODE -> R.string.phone_start_wrong_code
            Step.WORKING -> R.string.phone_start_working
            Step.READY -> R.string.phone_start_ready
            Step.FAILED -> R.string.phone_start_failed
        }

        /** The screen on which that step is done. */
        fun settingsFor(step: Step): Intent = Intent(
            when (step) {
                Step.DEVELOPER -> ACTION_DEVICE_INFO_SETTINGS
                Step.WIFI -> android.provider.Settings.ACTION_WIFI_SETTINGS
                else -> ACTION_APPLICATION_DEVELOPMENT_SETTINGS
            },
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            // Where the list opens, on the Androids that look at it. Others open it at the top.
            .putExtra(":settings:fragment_args_key", "toggle_adb_wireless")

        private const val ACTION_START = "io.relay.app.action.HELPER_SETUP_START"
        private const val ACTION_CODE = "io.relay.app.action.HELPER_SETUP_CODE"
        private const val ACTION_STOP = "io.relay.app.action.HELPER_SETUP_STOP"
        private const val KEY_CODE = "code"
        private const val NOTIFICATION_ID = 5
        private const val DONE_ID = 6

        private const val CONNECT = "_adb-tls-connect._tcp"
        private const val PAIRING = "_adb-tls-pairing._tcp"

        private const val PATIENCE_MS = 10 * 60_000L
        private const val LOOK_MS = 1_000L
        private const val RESOLVE_MS = 5_000L
    }
}
