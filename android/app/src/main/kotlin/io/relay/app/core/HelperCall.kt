package io.relay.app.core

/**
 * Whether a helper should be called now (ADR-0017).
 *
 * Under a connected PC it moves the tunnel to the helper's port. The PC follows, but only
 * once it hears the beacon say so, and that is worth it only when it is cut off anyway: a
 * VPN that came up after it connected drops everything it sends.
 */
object HelperCall {

    /** The PC speaks at least every 25 seconds, so this long without a word is a PC cut off. */
    const val SILENT_MS = 35_000L

    /** The same when the phone knows that its VPN drops what the PC sends: long enough for a packet that was on its way. */
    const val CUT_OFF_MS = 8_000L

    fun due(
        /** Relay is inside a VPN, or lockdown is on. Without either there is nothing to get past. */
        captured: Boolean,
        pcConnected: Boolean,
        pcOnCable: Boolean,
        /** Known, not suspected: lockdown, or a VPN that isolates the apps inside it. */
        vpnBlocks: Boolean,
        pcSilentMs: Long,
    ): Boolean = captured &&
        (!pcConnected || (!pcOnCable && (vpnBlocks || pcSilentMs >= SILENT_MS)))
}
