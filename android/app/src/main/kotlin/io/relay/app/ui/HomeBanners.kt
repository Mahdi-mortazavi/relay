package io.relay.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.relay.app.R
import io.relay.app.core.WarningCode
import io.relay.app.net.UsbLink
import io.relay.app.ui.theme.LocalGlass
import io.relay.app.ui.theme.glassPanel

@Composable
internal fun WarningBanners(
    warnings: Set<WarningCode>,
    onDismiss: (WarningCode) -> Unit,
    onOpenVpnSettings: () -> Unit = {},
) {
    val glass = LocalGlass.current
    warnings.forEach { code ->
        val (title, body) = when (code) {
            WarningCode.NO_VPN_ACTIVE ->
                R.string.warning_no_vpn_title to R.string.warning_no_vpn_body
            WarningCode.BATTERY_UNRESTRICTED_DENIED ->
                R.string.battery_banner_title to R.string.battery_banner_body
            WarningCode.PC_GOT_NO_REPLY ->
                R.string.warning_no_reply_title to R.string.warning_no_reply_body
            WarningCode.VPN_LOCKDOWN_ON ->
                R.string.warning_lockdown_title to R.string.warning_lockdown_body
        }
        // Informational, not a fault: sharing without a VPN is the ordinary
        // case for most people, and the amber dot real faults use made it look
        // like one (docs/ux-audit.md P-13).
        val informational = code == WarningCode.NO_VPN_ACTIVE
        // Actions sit under the words, as the USB card's already do. Beside
        // them, a dismiss and a button left a long body about three words a
        // line at large font sizes (P-29).
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 12.dp)
                .glassPanel(radius = 16.dp)
                .padding(16.dp)
                .semantics(mergeDescendants = false) {
                    if (!informational) liveRegion = LiveRegionMode.Polite
                },
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    Modifier.size(8.dp).background(
                        if (informational) glass.textTertiary else glass.warning, CircleShape,
                    ),
                )
                Text(
                    stringResource(title),
                    style = MaterialTheme.typography.bodyMedium,
                    color = glass.textPrimary,
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                stringResource(body),
                style = MaterialTheme.typography.bodySmall,
                color = glass.textSecondary,
            )
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                QuietAction(stringResource(R.string.action_dismiss)) { onDismiss(code) }
                Spacer(Modifier.weight(1f))
                // Only this one gets a button, because it is the only warning that
                // knows a screen worth opening. Android exports no deep link to the
                // page the switch is actually on, so this lands on the VPN list and
                // the body text names the last tap -- the ⚙ beside the app's name.
                if (code == WarningCode.VPN_LOCKDOWN_ON) {
                    SubtleButton(
                        text = stringResource(R.string.warning_lockdown_action),
                        onClick = onOpenVpnSettings,
                    )
                }
            }
        }
    }
}

@Composable
internal fun PreFlightBanner(vpnBlocksPc: Boolean, onOpenVpnSettings: () -> Unit) {
    val glass = LocalGlass.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 12.dp)
            .glassPanel(radius = 16.dp)
            .padding(16.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(Modifier.size(8.dp).background(glass.warning, CircleShape))
            Text(
                stringResource(
                    if (vpnBlocksPc) R.string.preflight_vpn_blocks_title else R.string.preflight_outside_vpn_title,
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = glass.textPrimary,
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            stringResource(
                if (vpnBlocksPc) R.string.preflight_vpn_blocks_body else R.string.preflight_outside_vpn_body,
            ),
            style = MaterialTheme.typography.bodySmall,
            color = glass.textSecondary,
        )
        Spacer(Modifier.height(10.dp))
        SubtleButton(text = stringResource(R.string.warning_lockdown_action), onClick = onOpenVpnSettings)
    }
}

/**
 * Offers the cable that is already plugged in.
 *
 * Not a warning, and it does not borrow the warning banner's orange dot:
 * nothing is wrong, there is simply a better link available. It asks rather
 * than asserts because the signal behind it cannot tell a computer from a
 * charger — see [UsbLink.cableToComputer] — so the cost of being wrong is one
 * card a person can wave away.
 *
 * The button leaves the app, which is the honest shape of this feature: USB
 * tethering is a system switch, and no permission Relay can hold will flip it.
 */
@Composable
internal fun UsbOffer(onTurnOn: () -> Unit, onDismiss: () -> Unit) {
    val glass = LocalGlass.current
    // The actions sit under the words rather than beside them, which the other
    // banners get away with because they have one action each. A dot, two lines
    // of copy, a button *and* a dismiss on one row leaves the copy about 96dp on
    // a 360dp phone — three words a line, and the sentence that explains the
    // whole feature turns into a column of fragments.
    Column(
        modifier = Modifier.fillMaxWidth().glassPanel(radius = 16.dp).padding(16.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(Modifier.size(8.dp).background(glass.accent, CircleShape))
            Text(
                stringResource(R.string.usb_offer_title),
                style = MaterialTheme.typography.bodyMedium,
                color = glass.textPrimary,
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            stringResource(R.string.usb_offer_body),
            style = MaterialTheme.typography.bodySmall,
            color = glass.textSecondary,
        )
        Spacer(Modifier.height(14.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            // "Not now", not "Dismiss": nothing is wrong, and the offer is
            // meant to come back the next time the cable turns up.
            Text(
                text = stringResource(R.string.usb_offer_dismiss),
                style = MaterialTheme.typography.labelSmall,
                color = glass.textTertiary,
                modifier = Modifier
                    .clickable(role = Role.Button) { onDismiss() }
                    .minimumInteractiveComponentSize()
                    .padding(horizontal = 4.dp),
            )
            Spacer(Modifier.weight(1f))
            SubtleButton(text = stringResource(R.string.usb_offer_action), onClick = onTurnOn)
        }
    }
}

@Composable
internal fun BatteryBanner(onAllow: () -> Unit) {
    val glass = LocalGlass.current
    Row(
        modifier = Modifier.fillMaxWidth().glassPanel(radius = 16.dp).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(stringResource(R.string.battery_banner_title), style = MaterialTheme.typography.bodyMedium, color = glass.textPrimary)
            Text(stringResource(R.string.battery_banner_body), style = MaterialTheme.typography.bodySmall, color = glass.textSecondary)
        }
        SubtleButton(text = stringResource(R.string.battery_banner_allow), onClick = onAllow)
    }
}

/**
 * Says a newer release exists and offers to fetch it.
 *
 * The note about Android asking first is not filler. This app cannot install
 * an update by itself -- the platform reserves that for system apps and store
 * installs -- and a banner that implied otherwise would leave someone thinking
 * the update failed when the installer prompt is exactly what is supposed to
 * happen.
 */
@Composable
internal fun UpdateBanner(version: String, onGet: () -> Unit) {
    val glass = LocalGlass.current
    Row(
        modifier = Modifier.fillMaxWidth().glassPanel(radius = 16.dp).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                stringResource(R.string.update_available, version),
                style = MaterialTheme.typography.bodyMedium,
                color = glass.textPrimary,
            )
            Text(
                stringResource(R.string.update_manual_note),
                style = MaterialTheme.typography.labelSmall,
                color = glass.textSecondary,
            )
        }
        SubtleButton(text = stringResource(R.string.update_get), onClick = onGet)
    }
}
