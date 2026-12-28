package io.relay.app.net.lan

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import java.io.File
import java.io.IOException
import java.lang.reflect.InvocationTargetException
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * This phone's own wireless debugging, for the one thing Relay does with it (ADR-0018).
 * The protocol is in `/wg/internal/localadb`, reached by name like the rest of that
 * library, because a build without it still has to compile.
 */
class LocalAdb(private val context: Context) {

    enum class Result { DONE, WRONG_CODE, NOT_PAIRED, FAILED }

    /**
     * The key, encrypted by one that cannot leave the Keystore, in the directory that is
     * never backed up or moved to another phone.
     */
    private val file = File(context.noBackupFilesDir, "local-adb.key")

    fun paired(): Boolean = file.exists()

    /** Pairs with a key of its own, which is kept only if that works. */
    fun pair(port: Int, code: String): Result = ask {
        val key = library.getMethod("newLocalAdbKey").invoke(null) as ByteArray
        // Before the phone is asked: one it accepted and Relay could not keep would be no use.
        val half = seal(key)
        try {
            library.getMethod("pairLocalAdb", Long::class.java, String::class.java, ByteArray::class.java)
                .invoke(null, port.toLong(), code, key)
            keep(half)
        } finally {
            half.delete() // Gone already when it is the one in use.
        }
    }

    /** With [keep], [restart] works from then on, until the phone restarts (ADR-0020). */
    fun start(port: Int, keep: Boolean = false): Result {
        val key = key() ?: return Result.NOT_PAIRED
        return ask {
            val name = if (keep) "startLocalHelperKept" else "startLocalHelper"
            library.getMethod(name, Long::class.java, ByteArray::class.java, String::class.java)
                .invoke(null, port.toLong(), key, context.applicationInfo.sourceDir)
        }
    }

    /** Starts the helper again with neither Wi-Fi nor a cable. Fails at once when nothing was kept. */
    fun restart(): Result {
        val key = key() ?: return Result.NOT_PAIRED
        return ask {
            library.getMethod("restartLocalHelper", ByteArray::class.java, String::class.java)
                .invoke(null, key, context.applicationInfo.sourceDir)
        }
    }

    /** Closes what [start] left open, which also ends the helper. */
    fun stopKeeping() {
        val key = key() ?: return
        ask { library.getMethod("closeLocalAdb", ByteArray::class.java).invoke(null, key) }
    }

    fun forget() {
        file.delete()
        File(file.path + ".new").delete()
        runCatching { keystore().deleteEntry(ALIAS) }
    }

    private val library get() = Class.forName("relaywg.Relaywg")

    private fun ask(question: () -> Unit): Result = try {
        question()
        Result.DONE
    } catch (e: InvocationTargetException) {
        when (e.cause?.message) {
            "wrong code" -> Result.WRONG_CODE
            "not paired" -> Result.NOT_PAIRED
            else -> failed(e.cause ?: e)
        }
    } catch (e: Exception) {
        failed(e)
    }

    private fun failed(e: Throwable): Result {
        Log.w(TAG, "wireless debugging: $e")
        return Result.FAILED
    }

    // --- keeping the key ----------------------------------------------------------------

    /** Writes [key], encrypted, beside the one in use. */
    internal fun seal(key: ByteArray): File {
        val secret = keystore().getKey(ALIAS, null) as? SecretKey ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).run {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            generateKey()
        }
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, secret) }
        val sealed = cipher.iv + cipher.doFinal(key)
        return File(file.path + ".new").apply { writeBytes(sealed) }
    }

    /** Whole or not at all: a half-written file would look like a pairing. */
    internal fun keep(half: File) {
        check(half.renameTo(file)) { "the key could not be kept" }
    }

    /** Null when there is none, or it can no longer be read, and then it is as good as none. */
    internal fun key(): ByteArray? = try {
        val sealed = file.readBytes()
        val secret = keystore().getKey(ALIAS, null) as? SecretKey
        secret?.let {
            Cipher.getInstance(TRANSFORMATION).run {
                init(Cipher.DECRYPT_MODE, it, GCMParameterSpec(TAG_BITS, sealed, 0, IV_BYTES))
                doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES)
            }
        }
    } catch (_: IOException) {
        null
    } catch (e: GeneralSecurityException) {
        Log.w(TAG, "the pairing cannot be read: $e")
        null
    } catch (e: RuntimeException) { // A file cut short, or a Keystore that lost the key.
        Log.w(TAG, "the pairing cannot be read: $e")
        null
    }

    private fun keystore() = KeyStore.getInstance(KEYSTORE).apply { load(null) }

    companion object {
        /** Whether the phone says that wireless debugging is on. False when it will not say. */
        fun wirelessDebuggingOn(context: Context): Boolean = runCatching {
            android.provider.Settings.Global.getInt(context.contentResolver, "adb_wifi_enabled", 0) != 0
        }.getOrDefault(false)

        /** Wireless debugging came with Android 11. */
        val supported: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

        internal const val ALIAS = "relay-local-adb"
        private const val KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_BYTES = 12
        private const val TAG_BITS = 128
        private const val TAG = "RelayLocalAdb"
    }
}
