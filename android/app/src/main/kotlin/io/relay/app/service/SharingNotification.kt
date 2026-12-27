package io.relay.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import io.relay.app.MainActivity
import io.relay.app.R
import io.relay.app.core.ConnectionState
import io.relay.app.core.PcPath

/** The ongoing notification that sharing runs behind: what it says, and when that is worth redrawing. */
class SharingNotification(service: Context) {

    private val context = AppLanguage.words(service)

    private val manager: NotificationManager
        get() = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    fun createChannel() {
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.notification_channel),
                NotificationManager.IMPORTANCE_LOW,
            )
        )
    }

    fun post(state: ConnectionState, path: PcPath) = manager.notify(ID, build(state, path))

    /** Whether it says that the VPN blocks the PC, and leads to what helps. */
    private fun blocked(state: ConnectionState, path: PcPath): Boolean =
        state is ConnectionState.Advertising && !state.reconnecting && path == PcPath.NONE

    /**
     * Everything the notification and the widget can actually display, and
     * nothing else. Two states with the same signature look identical on
     * screen, so redrawing between them is work with no observer.
     *
     * Deliberately excludes bytesUp and bytesDown: they change every second and
     * neither surface shows them.
     */
    fun visibleSignature(state: ConnectionState, path: PcPath): String = when (state) {
        is ConnectionState.Idle -> "idle"
        is ConnectionState.Preparing -> "preparing"
        is ConnectionState.Advertising -> "advertising:${state.shortCode}:${state.reconnecting}:${blocked(state, path)}"
        is ConnectionState.Connected ->
            "connected:${state.shortCode}:${state.clientCount}:${state.reconnecting}"
        is ConnectionState.Error -> "error:${state.code}"
    }

    fun build(state: ConnectionState, path: PcPath): Notification {
        val blocked = blocked(state, path)
        val text = when (state) {
            is ConnectionState.Idle, ConnectionState.Preparing -> context.getString(R.string.notification_starting)
            is ConnectionState.Advertising ->
                if (state.reconnecting) context.getString(R.string.notification_reconnecting)
                else if (blocked) context.getString(R.string.notification_vpn_blocks)
                else context.getString(R.string.notification_waiting)
            is ConnectionState.Connected ->
                if (state.reconnecting) context.getString(R.string.notification_reconnecting)
                else context.resources.getQuantityString(
                    R.plurals.notification_connected, state.clientCount, state.clientCount,
                )
            is ConnectionState.Error -> context.getString(R.string.notification_error)
        }
        val openApp = PendingIntent.getActivity(
            context, if (blocked) 2 else 0,
            Intent(context, MainActivity::class.java).apply { if (blocked) action = MainActivity.ACTION_VPN_HELP },
            PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            context, 1,
            Intent(context, SharingService::class.java).setAction(SharingService.ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.app_name))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(openApp)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0, context.getString(R.string.action_stop), stop)
            .build()
    }

    companion object {
        const val CHANNEL_ID = "sharing"
        const val ID = 1
    }
}
