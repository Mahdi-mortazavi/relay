package io.relay.app.net.lan

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process
import io.relay.app.service.Settings
import kotlinx.coroutines.runBlocking

/**
 * Where a PC on the cable asks about Relay's helper, and where the helper brings its
 * binder (ADR-0017). The manifest lets in only holders of a permission that ordinary
 * apps cannot have; [call] lets in only the shell.
 */
class HelperProvider : ContentProvider() {

    @Volatile private var keepOffered = false

    override fun onCreate(): Boolean = true

    /** Runs on a binder thread, so it may wait for the person. */
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        // The platform's own word for who is calling. Root is refused too: nothing here needs it.
        if (Binder.getCallingUid() != Process.SHELL_UID) throw SecurityException("Not the shell")
        val settings = Settings(requireNotNull(context))
        return Bundle().apply {
            when (method) {
                ASK -> {
                    val answer = runBlocking {
                        OwnHelper.ask(arg, extras?.getString(HOST), { settings.ownHelper }, { settings.ownHelper = it })
                    }
                    putString(ANSWER, answer)
                    // Only with the key that closes the port again (ADR-0020).
                    if (answer == OwnHelper.START && settings.keepHelper && LocalAdb(requireNotNull(context)).key() != null) {
                        keepOffered = true
                        putString(KEEP, YES)
                    }
                }
                AWAIT -> {
                    putString(ANSWER, runBlocking { OwnHelper.await() })
                    // Turned off while the PC was opening the port.
                    if (keepOffered && !settings.keepHelper) LocalAdb(requireNotNull(context)).stopKeeping()
                    keepOffered = false
                }
                ATTACH -> {
                    val helper = extras?.getBinder(HELPER)?.let(ILanHelper.Stub::asInterface)
                    if (settings.ownHelper != OwnHelper.Consent.ALLOWED) {
                        putString(ANSWER, END)
                    } else if (helper != null && OwnHelper.arrived(helper)) {
                        putString(ANSWER, STAY)
                        putBinder(LIFE, OwnHelper.life)
                    } else {
                        putString(ANSWER, OwnHelper.NO)
                    }
                }
                else -> putString(ANSWER, OwnHelper.NO)
            }
        }
    }

    override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?): Int = 0

    companion object {
        const val ASK = "ask"
        const val AWAIT = "await"
        const val ATTACH = "attach"
        const val ANSWER = "answer"
        const val HOST = "host"

        /** With "start": the person wants the helper kept, so have the phone go on listening first. */
        const val KEEP = "keep"
        const val YES = "yes"

        const val HELPER = "helper"
        const val LIFE = "life"

        /** To the helper: Relay uses you; or, you were turned off, starter and all. */
        const val STAY = "stay"
        const val END = "end"
    }
}
