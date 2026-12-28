package io.relay.app.service

import io.relay.app.core.ConnectionRules
import io.relay.app.core.ConnectionState
import io.relay.app.core.WarningCode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Single observable source of the connection state, written by
 * [SharingService], read by the UI. Every write goes through the shared
 * transition table — an illegal event is dropped, never applied.
 */
object ConnectionRepository {
    /**
     * The computers the phone no longer asks about. Declared above the gate
     * because the gate's callback reads it. Empty until [TrustedDevices.attach]
     * gives it storage, which the service and the view model each do on start.
     */
    val trustedDevices = TrustedDevices()

    /**
     * Who is allowed to use the proxy. Lives here rather than in the service
     * because the answer comes from the UI and the question comes from the
     * network, and this is the one object both of them already hold.
     */
    val clientGate = io.relay.app.net.ClientGate(
        // "Always allow" lands here: the gate knows the moment a person decided,
        // this object holds the list (ADR-0012).
        onRemember = { key, name -> trustedDevices.add(key, name) },
    )

    private val _state = MutableStateFlow<ConnectionState>(ConnectionState.Idle)
    val state: StateFlow<ConnectionState> = _state.asStateFlow()

    /** Non-blocking advisories shown as dismissible banners (docs/errors.md → Warning). */
    private val _warnings = MutableStateFlow<Set<WarningCode>>(emptySet())
    val warnings: StateFlow<Set<WarningCode>> = _warnings.asStateFlow()

    fun setWarning(code: WarningCode, active: Boolean) {
        _warnings.update { if (active) it + code else it - code }
    }

    /**
     * The route the PC's traffic is taking right now, or null when not sharing
     * (ADR-0011). Shown in Settings, because the one setting that changes where
     * packets go must say what it is doing.
     */
    private val _route = MutableStateFlow<io.relay.app.core.RouteChoice.Route?>(null)
    val route: StateFlow<io.relay.app.core.RouteChoice.Route?> = _route.asStateFlow()

    fun setRoute(route: io.relay.app.core.RouteChoice.Route?) {
        _route.value = route
    }

    data class LiveTelemetry(
        val peers: List<PeerSummary> = emptyList(),
        val flows: List<FlowSummary> = emptyList(),
        val quotaUsedBytes: Long = 0L,
        val quotaLimitBytes: Long = 0L,
        val quotaExceeded: Boolean = false,
        /** How a PC can get in right now (ADR-0014). */
        val path: io.relay.app.core.PcPath = io.relay.app.core.PcPath.NETWORK,
        /** Whether a connected PC is on the USB cable. */
        val pcOnCable: Boolean = false,
        /** Whether a helper stands on the LAN for this phone (ADR-0013). */
        val lanHelper: Boolean = false,
        /** Whether it is Relay's own, started over the cable (ADR-0017). */
        val ownHelper: Boolean = false,
        val wifiDirect: io.relay.app.net.WifiDirectLink.State = io.relay.app.net.WifiDirectLink.State.Inactive,
    )

    data class PeerSummary(
        val publicKey: String,
        val endpoint: String,
        val lastHandshake: Long,
        val rxBytes: Long,
        val txBytes: Long,
        /** The PC said that it disconnected (ADR-0019). */
        val left: Boolean = false,
    )

    data class FlowSummary(
        val id: Long,
        val proto: String,
        val client: String,
        val target: String,
        val txBytes: Long,
        val rxBytes: Long,
    )

    private val _telemetry = MutableStateFlow(LiveTelemetry())
    val telemetry: StateFlow<LiveTelemetry> = _telemetry.asStateFlow()

    fun setTelemetry(telemetry: LiveTelemetry) {
        _telemetry.value = telemetry
    }

    private val _preFlight = MutableStateFlow<io.relay.app.net.VpnPreFlight.Report?>(null)
    val preFlight: StateFlow<io.relay.app.net.VpnPreFlight.Report?> = _preFlight.asStateFlow()

    fun setPreFlight(report: io.relay.app.net.VpnPreFlight.Report?) {
        _preFlight.value = report
    }

    fun clearWarnings() {
        _warnings.value = emptySet()
    }

    /**
     * Sets the "Reconnecting…" annotation in place. This is a presentation flag,
     * not a state transition (ADR-0007): the state name is unchanged, so it does
     * not go through the transition table.
     */
    @Synchronized
    fun annotateReconnecting(active: Boolean) {
        _state.update { current ->
            when (current) {
                is ConnectionState.Connected -> current.copy(reconnecting = active)
                is ConnectionState.Advertising -> current.copy(reconnecting = active)
                else -> current
            }
        }
    }

    /**
     * After a reconnect that rebinds on a new hotspot IP, the old QR/code and any
     * client count are stale: return to Advertising with the fresh payload.
     * Only valid while sharing (Advertising/Connected); ignored otherwise.
     *
     * [shortCode] has to be carried through. It is the same code for the life of
     * the session — the whole point of drawing it once is that the number on
     * screen never changes under someone who is reading it — and dropping it
     * here made the phone fall back to displaying the eight-character code the
     * moment the hotspot changed address, while the PC was still being told to
     * ask for two digits.
     */
    @Synchronized
    fun reissue(payload: io.relay.app.core.QrPayload, typedCode: String?, shortCode: String?) {
        _state.update { current ->
            if (current is ConnectionState.Advertising || current is ConnectionState.Connected) {
                ConnectionState.Advertising(payload, typedCode, shortCode)
            } else {
                current
            }
        }
    }

    /**
     * Applies [event]; [build] produces the new state, whose name must equal
     * the table's target. Returns false when the event is illegal here.
     */
    @Synchronized
    fun dispatch(event: String, build: (ConnectionState) -> ConnectionState): Boolean {
        val current = _state.value
        val target = ConnectionRules.target(current.stateName, event) ?: return false
        val next = build(current)
        check(next.stateName == target) {
            "Event '$event' from '${current.stateName}' must produce '$target', got '${next.stateName}'"
        }
        _state.value = next
        return true
    }
}
