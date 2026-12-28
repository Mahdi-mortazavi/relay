package io.relay.app.e2e

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.relay.app.net.lan.LocalAdb
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.KeyStore
import kotlin.random.Random

/** The key that opens this phone's adb (ADR-0018), kept by the real Android Keystore. */
@RunWith(AndroidJUnit4::class)
class LocalAdbKeyTest {

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val adb = LocalAdb(context)
    private val file = File(context.noBackupFilesDir, "local-adb.key")
    private val key = Random(7).nextBytes(1_200)

    @After
    fun tearDown() = adb.forget()

    @Test
    fun theKeyIsKeptEncryptedAndOutOfEveryBackup() {
        adb.keep(adb.seal(key))
        assertTrue(adb.paired())
        assertArrayEquals(key, LocalAdb(context).key())
        val kept = file.readBytes()
        for (start in 0..key.size - 16 step 16) {
            val part = key.copyOfRange(start, start + 16).toList()
            assertFalse("the key is in the file as it is", kept.toList().windowed(16).any { it == part })
        }
        // And no file of its own is left where a backup looks.
        val elsewhere = context.dataDir.walkTopDown()
            .filter { it.isFile && it.name.startsWith("local-adb") && it != file }.toList()
        assertEquals(emptyList<File>(), elsewhere)
    }

    @Test
    fun forgettingLeavesNothingThatOpensTheKey() {
        adb.keep(adb.seal(key))
        val copy = file.readBytes()
        adb.forget()
        assertFalse(adb.paired())
        assertNull(adb.key())
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        assertFalse(store.containsAlias(LocalAdb.ALIAS))
        // Somebody kept the file, and the person paired again.
        adb.keep(adb.seal(Random(8).nextBytes(1_200)))
        file.writeBytes(copy)
        assertNull("an old copy of the file still opened", adb.key())
    }

    /** Anything can hold a port and refuse Relay. The pairing that works must outlive that. */
    @Test
    fun aPairingThatFailsLeavesTheOldOne() {
        adb.keep(adb.seal(key))
        assertEquals(LocalAdb.Result.FAILED, adb.pair(1, "123456"))
        assertArrayEquals(key, adb.key())
    }

    @Test
    fun aDamagedFileIsNoKeyAndNoCrash() {
        adb.keep(adb.seal(key))
        val whole = file.readBytes()
        for (length in listOf(0, 5, 12, 20, whole.size - 1)) {
            file.writeBytes(whole.copyOf(length))
            assertNull("$length bytes", adb.key())
        }
    }
}
