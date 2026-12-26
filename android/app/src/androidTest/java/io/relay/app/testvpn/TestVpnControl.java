package io.relay.app.testvpn;

import android.app.admin.DevicePolicyManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.net.VpnService;
import android.os.IBinder;

/**
 * The switch for {@link TestVpn}:
 * {@code am broadcast -n io.relay.app.test/io.relay.app.testvpn.TestVpnControl -a UP}.
 *
 * UP ({@code --es shape full|halves|bypass|open-ipv6|without-lan|exclude-lan}) and DOWN run the tunnel, SEEN lists what entered it, CLEAR forgets that,
 * LOCKDOWN and UNLOCK set "Block connections without VPN" (device owner only).
 */
public final class TestVpnControl extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        try {
            String action = String.valueOf(intent.getAction());
            switch (action) {
                case "UP":
                    up(context.getApplicationContext(), intent.getStringExtra("shape"));
                    break;
                case "DOWN":
                    TestVpn.down();
                    setResultData("down");
                    break;
                case "SEEN":
                    setResultData((TestVpn.isUp() ? "up;" : "down;") + TestVpn.seen());
                    break;
                case "CLEAR":
                    TestVpn.clear();
                    setResultData("cleared");
                    break;
                case "LOCKDOWN":
                    lockdown(context, true);
                    setResultData("lockdown");
                    break;
                case "UNLOCK":
                    lockdown(context, false);
                    policy(context).clearDeviceOwnerApp(context.getPackageName());
                    setResultData("unlocked");
                    break;
                default:
                    setResultData("error: unknown action " + action);
            }
        } catch (Exception e) {
            setResultData("error: " + e);
        }
    }

    private void up(Context app, String shape) {
        if (VpnService.prepare(app) != null) {
            setResultData("error: no VPN consent; run appops set <pkg> ACTIVATE_VPN allow");
            return;
        }
        PendingResult result = goAsync();
        ServiceConnection connection = new ServiceConnection() {
            @Override
            public void onServiceConnected(ComponentName name, IBinder binder) {
                try {
                    result.setResultData(((TestVpn.Local) binder).service().up(shape) ? "up" : "error: not established");
                } catch (Exception e) {
                    result.setResultData("error: " + e);
                }
                result.finish();
            }

            @Override
            public void onServiceDisconnected(ComponentName name) {
                // Same process: this cannot outlive the tunnel.
            }
        };
        if (!app.bindService(new Intent(app, TestVpn.class), connection, Context.BIND_AUTO_CREATE)) {
            result.setResultData("error: could not bind");
            result.finish();
        }
    }

    private static DevicePolicyManager policy(Context context) {
        return (DevicePolicyManager) context.getSystemService(Context.DEVICE_POLICY_SERVICE);
    }

    private static void lockdown(Context context, boolean on) throws Exception {
        policy(context).setAlwaysOnVpnPackage(
                new ComponentName(context, TestVpnAdmin.class), on ? context.getPackageName() : null, on);
    }
}