package io.relay.app.testvpn;

import android.app.admin.DeviceAdminReceiver;

/** Exists so the test APK can be made device owner; see {@link TestVpnControl}. */
public final class TestVpnAdmin extends DeviceAdminReceiver {
}