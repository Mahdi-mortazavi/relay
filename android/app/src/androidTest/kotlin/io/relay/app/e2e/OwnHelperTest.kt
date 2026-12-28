package io.relay.app.e2e

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.relay.app.net.lan.OwnHelper
import io.relay.app.service.Settings
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * Relay's own helper (ADR-0017) with no session around it. `own-helper-e2e.sh` runs
 * these when its starter is waiting on the phone.
 */
@HostHarness
@RunWith(AndroidJUnit4::class)
class OwnHelperTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val settings = Settings(context)

    /** The worst case: another app that has the helper's binder in its hands. */
    @Test
    fun anotherAppCannotUseTheHelper() {
        settings.ownHelper = OwnHelper.Consent.ALLOWED
        val helper = runBlocking { OwnHelper.call() }
        assertNotNull("the starter did not bring the helper", helper)
        try {
            assertEquals("refused refused refused", askTheOtherApp(helper!!.asBinder()))
            // It is alive after that, and still answers Relay.
            assertNull(helper.pcBehind(1))
            assertEquals(0, helper.listen(emptyArray()).size)
        } finally {
            OwnHelper.end(helper!!)
        }
    }

    @Test
    fun turningItOffTellsTheStarter() {
        settings.ownHelper = OwnHelper.Consent.DENIED
        assertNull("a helper stayed that the person turned off", runBlocking { OwnHelper.call() })
    }

    private fun askTheOtherApp(helper: android.os.IBinder): String? {
        val said = CompletableFuture<String?>()
        val intent = Intent("USE_HELPER")
            .setComponent(ComponentName("${context.packageName}.test", "io.relay.app.testvpn.TestVpnControl"))
            .putExtra("helper", Bundle().apply { putBinder("binder", helper) })
        context.sendOrderedBroadcast(
            intent, null,
            object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    said.complete(resultData)
                }
            },
            null, 0, null, null,
        )
        return said.get(20, TimeUnit.SECONDS)
    }
}
