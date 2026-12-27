package io.relay.app.testvpn;

import android.app.admin.DevicePolicyManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.net.VpnService;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;

import java.net.Socket;

/**
 * The switch for {@link TestVpn}:
 * {@code am broadcast -n io.relay.app.test/io.relay.app.testvpn.TestVpnControl -a UP}.
 *
 * UP ({@code --es shape full|halves|bypass|open-ipv6|without-lan|exclude-lan}) and DOWN run the tunnel, SEEN lists what entered it, CLEAR forgets that,
 * LOCKDOWN and UNLOCK set "Block connections without VPN" (device owner only).
 * DISOWN gives the device owner up, for a script whose emulator goes on to other tests. It is
 * apart from UNLOCK because API 34 has hung in it for more than a minute, and took us with it.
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
                    setResultData("unlocked");
                    break;
                case "DISOWN":
                    policy(context).clearDeviceOwnerApp(context.getPackageName());
                    setResultData("disowned");
                    break;
                case "ASK_HELPER":
                    setResultData(askRelay(context));
                    break;
                case "TOUCH_STARTER":
                    touchStarter();
                    break;
                case "USE_HELPER":
                    setResultData(use(intent.getBundleExtra("helper").getBinder("binder")));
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

    // --- another app on the phone, after Relay's own helper (ADR-0017) ------------

    /** Relay's provider, asked as a PC would ask it and offered a helper of our own. */
    private static String askRelay(Context context) {
        for (String method : new String[] {"ask", "await", "attach"}) {
            Bundle ours = new Bundle();
            ours.putBinder("helper", new Binder());
            try {
                context.getContentResolver().call(Uri.parse("content://io.relay.app.helper"), method, null, ours);
                return "let in: " + method;
            } catch (SecurityException e) {
                // As it should be.
            }
        }
        return "refused";
    }

    private void touchStarter() {
        PendingResult result = goAsync();
        new Thread(() -> {
            try (Socket socket = new Socket("127.0.0.1", 47656)) {
                result.setResultData("touched");
            } catch (Exception e) {
                result.setResultData("error: " + e);
            }
            result.finish();
        }).start();
    }

    /** open, listen and destroy, by number: this APK does not have the interface. */
    private static String use(IBinder helper) throws RemoteException {
        StringBuilder said = new StringBuilder();
        for (int call : new int[] {1, 2, 16777114}) {
            Parcel in = Parcel.obtain();
            Parcel out = Parcel.obtain();
            try {
                in.writeInterfaceToken("io.relay.app.net.lan.ILanHelper");
                if (call == 1) {
                    in.writeInt(9);
                    in.writeInt(9);
                    in.writeByteArray(new byte[32]);
                } else if (call == 2) {
                    in.writeStringArray(new String[] {"10.0.2.15"});
                }
                helper.transact(IBinder.FIRST_CALL_TRANSACTION + call, in, out, 0);
                out.readException();
                said.append("let-in ");
            } catch (SecurityException e) {
                said.append("refused ");
            } finally {
                in.recycle();
                out.recycle();
            }
        }
        return said.toString().trim();
    }

    private static DevicePolicyManager policy(Context context) {
        return (DevicePolicyManager) context.getSystemService(Context.DEVICE_POLICY_SERVICE);
    }

    private static void lockdown(Context context, boolean on) throws Exception {
        policy(context).setAlwaysOnVpnPackage(
                new ComponentName(context, TestVpnAdmin.class), on ? context.getPackageName() : null, on);
    }
}