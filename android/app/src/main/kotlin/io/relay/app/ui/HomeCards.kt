package io.relay.app.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.relay.app.R
import io.relay.app.core.PcPath
import io.relay.app.core.WarningCode
import io.relay.app.net.VpnLockdown
import io.relay.app.net.VpnPreFlight
import io.relay.app.ui.theme.LocalGlass
import io.relay.app.ui.theme.glassPanel

/**
 * The next step, one at a time, in the order they are offered (docs/design/2.14.md, "The one
 * card"). [action] is null for the one that has nothing to press.
 */
enum class HomeCard(
    @StringRes val title: Int,
    @StringRes val body: Int,
    @StringRes val action: Int?,
    @StringRes val close: Int,
    val warns: Boolean = true,
) {
    LOCKDOWN(R.string.warning_lockdown_title, R.string.warning_lockdown_body, R.string.vpn_help_open, R.string.action_dismiss),
    VPN_BLOCKS(
        R.string.preflight_vpn_blocks_title, R.string.preflight_vpn_blocks_body, R.string.vpn_help_open, R.string.action_dismiss,
    ),
    NO_REPLY(R.string.warning_no_reply_title, R.string.warning_no_reply_body, R.string.vpn_help_open, R.string.action_dismiss),
    OUTSIDE_VPN(
        R.string.preflight_outside_vpn_title, R.string.preflight_outside_vpn_body, R.string.vpn_help_open, R.string.action_dismiss,
    ),
    USB(R.string.usb_offer_title, R.string.usb_offer_body, R.string.usb_offer_action, R.string.usb_offer_dismiss, warns = false),
    BATTERY(
        R.string.battery_banner_title, R.string.battery_banner_body, R.string.battery_banner_allow, R.string.usb_offer_dismiss,
        warns = false,
    ),
    UPDATE(R.string.update_available, R.string.update_manual_note, R.string.update_get, R.string.usb_offer_dismiss, warns = false),
    NO_VPN(R.string.warning_no_vpn_title, R.string.warning_no_vpn_body, null, R.string.action_dismiss, warns = false);

    /** Whether it leads to VPN help. */
    val aboutVpn: Boolean get() = action == R.string.vpn_help_open

    /** The first two are one problem, so closing either closes both. */
    val closes: Set<HomeCard> get() = if (this == LOCKDOWN || this == VPN_BLOCKS) setOf(LOCKDOWN, VPN_BLOCKS) else setOf(this)

    companion object {
        fun choose(
            sharing: Boolean,
            connected: Boolean,
            path: PcPath,
            vpn: VpnPreFlight.Report?,
            warnings: Set<WarningCode>,
            cableOffered: Boolean,
            batteryExempt: Boolean,
            update: Boolean,
            closed: Set<HomeCard>,
        ): HomeCard? {
            // A PC that is connected got past whatever this would name.
            val blocked = sharing && !connected && path == PcPath.NONE
            val lockdown = vpn?.lockdown == VpnLockdown.State.ON
            return entries.firstOrNull { card ->
                card !in closed && when (card) {
                    LOCKDOWN -> blocked && lockdown
                    VPN_BLOCKS -> blocked && !lockdown
                    NO_REPLY -> sharing && !connected && !blocked &&
                        (WarningCode.PC_GOT_NO_REPLY in warnings || WarningCode.VPN_LOCKDOWN_ON in warnings)
                    OUTSIDE_VPN -> vpn?.finding == VpnPreFlight.Finding.RELAY_OUTSIDE_VPN
                    USB -> sharing && cableOffered
                    BATTERY -> !batteryExempt
                    UPDATE -> update
                    NO_VPN -> sharing && WarningCode.NO_VPN_ACTIVE in warnings
                }
            }
        }
    }
}

@Composable
internal fun NextStep(
    card: HomeCard,
    /** The version an update has. */
    version: String,
    enabled: Boolean,
    onAction: () -> Unit,
    onClose: () -> Unit,
    actionModifier: Modifier = Modifier,
) {
    val glass = LocalGlass.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .glassPanel(radius = 16.dp)
            .padding(16.dp)
            .semantics { if (card.warns) liveRegion = LiveRegionMode.Polite },
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (card.warns) Box(Modifier.padding(top = 7.dp).size(8.dp).background(glass.warning, CircleShape))
            Text(
                if (card == HomeCard.UPDATE) stringResource(card.title, isolate(version)) else stringResource(card.title),
                style = MaterialTheme.typography.bodyMedium,
                color = glass.textPrimary,
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(stringResource(card.body), style = MaterialTheme.typography.bodySmall, color = glass.textSecondary)
        Spacer(Modifier.height(12.dp))
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            if (card.action != null) {
                SubtleButton(stringResource(card.action), actionModifier, enabled, onAction)
            }
            QuietAction(stringResource(card.close), onClick = onClose)
        }
    }
}
