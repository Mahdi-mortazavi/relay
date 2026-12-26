package io.relay.app.net.lan

import android.content.AttributionSource
import android.content.pm.ProviderInfo
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Process
import android.util.Log
import java.io.File
import kotlin.system.exitProcess

/**
 * What runs as the shell without Shizuku (ADR-0017), from Relay's own APK:
 * `CLASSPATH=<apk> app_process /system/bin io.relay.app.net.lan.HelperMain start|run`.
 *
 * `start` leaves [STARTER] behind and ends. `run` is the helper itself: it brings its
 * binder to Relay and stays only if Relay asked for it.
 */
object HelperMain {

    private const val PKG = "io.relay.app"
    private const val TAG = "RelayLanHelper"

    /** The name `ps` shows for the starter; also how a new one finds the old. */
    private const val STARTER_NAME = "relay-helper-starter"
    private const val LISTEN = "nc -l -s 127.0.0.1 -p ${OwnHelper.STARTER_PORT}"

    /** The starter's first word: it has a session of its own, and outlives whoever started it. */
    private const val HERE = "here"

    /** `run` ends with these when the person has turned the helper off, and when Relay did not call it. */
    private const val TURNED_OFF = 3
    private const val NOT_CALLED = 4

    /**
     * Waits, as small as it can be, for Relay to touch the port, and runs the helper then.
     * The port means nothing but "look": who may use the helper is settled between the
     * helper and Relay. The minute is how long it can outlive an update or an uninstall,
     * after which its APK is gone. Any app can touch the port. The pauses keep one that does
     * so in a loop from costing much, and a Relay that is not running is left alone: asking it
     * would start it, even after "Force stop".
     */
    private val STARTER = """
        echo $HERE
        exec >/dev/null
        while [ -f "$1" ]; do
          timeout 60 $LISTEN </dev/null
          case $? in
            0) if [ -f "$1" ] && pidof $PKG; then
                 CLASSPATH="$1" app_process /system/bin --nice-name=$PKG:helper ${HelperMain::class.java.name} run
                 case $? in
                   $TURNED_OFF) exit;;
                   $NOT_CALLED) sleep 5;;
                 esac
               fi
               sleep 1;;
            124|143) ;;
            126|127) exit;;
            *) sleep 10;;
          esac
        done
    """.trimIndent()

    @JvmStatic
    fun main(args: Array<String>) {
        val code = try {
            when {
                Process.myUid() != Process.SHELL_UID -> refuse("not the shell")
                !isRelaysOwn(System.getenv("CLASSPATH")) -> refuse("not Relay's own APK")
                args.firstOrNull() == "start" -> start(System.getenv("CLASSPATH")!!)
                args.firstOrNull() == "run" -> run()
                else -> refuse("nothing asked")
            }
        } catch (e: Exception) {
            Log.e(TAG, "the helper could not run", e)
            1
        }
        exitProcess(code)
    }

    private fun refuse(why: String): Int {
        Log.w(TAG, "refused: $why")
        return 2
    }

    private fun isRelaysOwn(apk: String?): Boolean =
        apk != null && "package:$apk" in ask("cmd", "package", "path", "--user", "0", PKG)

    private fun start(apk: String): Int {
        // One left by the Relay this one replaced would hold the port for up to a minute.
        ask("pkill", "-f", STARTER_NAME)
        ask("pkill", "-f", LISTEN)
        val nowhere = File("/dev/null")
        val starter = ProcessBuilder("setsid", "sh", "-c", STARTER, STARTER_NAME, apk)
            .directory(File("/"))
            .redirectInput(nowhere).redirectError(nowhere)
            .start()
        // Until then it belongs to adb's session, and the end of this process ends it too.
        return if (starter.inputStream.bufferedReader().readLine() == HERE) 0 else refuse("the starter did not start")
    }

    private fun run(): Int {
        // Every caller of the helper is held against this, by the UID binder reports.
        val owner = ask("cmd", "package", "list", "packages", "-U", "--user", "0", PKG)
            .firstNotNullOfOrNull { Regex("package:${Regex.escape(PKG)} uid:(\\d+)").matchEntire(it) }
            ?.groupValues?.get(1)?.toInt() ?: return refuse("Relay's UID is not known")
        val helper = LanHelper(owner)
        val reply = introduce(helper, owner)
        when (reply?.getString(HelperProvider.ANSWER)) {
            HelperProvider.STAY -> {
                val life = reply.getBinder(HelperProvider.LIFE) ?: return refuse("Relay gave no sign of life")
                life.linkToDeath({ exitProcess(0) }, 0)
                // Also what keeps `life`, and with it the notice above, from being collected.
                while (life.pingBinder()) Thread.sleep(60_000)
                return 0
            }
            HelperProvider.END -> return TURNED_OFF
            else -> {
                Log.i(TAG, "Relay did not call for a helper")
                return NOT_CALLED
            }
        }
    }

    private fun ask(vararg command: String): List<String> {
        val process = ProcessBuilder(*command).redirectErrorStream(true).start()
        process.outputStream.close()
        return process.inputStream.bufferedReader().useLines { lines -> lines.map { it.trim() }.toList() }
            .also { process.waitFor() }
    }

    /**
     * Brings [helper]'s binder to Relay's provider. A process that is not an app has no
     * ContentResolver, so this goes the way Android's own `content` command does. The
     * shapes of the two calls: API 26-28, 29, 30, and 31 on.
     */
    private fun introduce(helper: IBinder, relay: Int): Bundle? {
        val manager = Class.forName("android.app.ActivityManager").getMethod("getService").invoke(null)
        val token = Binder()
        val methods = Class.forName("android.app.IActivityManager").methods
        val get = methods.first { it.name == "getContentProviderExternal" }
        val holder = get.invoke(manager, *arrayOf<Any?>(OwnHelper.AUTHORITY, 0, token, TAG).copyOf(get.parameterCount))
            ?: return null
        val info = holder.javaClass.getField("info").get(holder) as ProviderInfo
        if (info.applicationInfo.uid != relay) throw SecurityException("The provider is not Relay's")
        val provider = holder.javaClass.getField("provider").get(holder) ?: return null

        val call = Class.forName("android.content.IContentProvider").methods
            .filter { it.name == "call" }.maxBy { it.parameterCount }
        val caller: Any = if (Build.VERSION.SDK_INT >= 31) {
            AttributionSource.Builder(Process.myUid()).setPackageName(SHELL).build()
        } else {
            SHELL
        }
        val said = listOf(HelperProvider.ATTACH, null, Bundle().apply { putBinder(HelperProvider.HELPER, helper) })
        val between = when (call.parameterCount - 1 - said.size) {
            0 -> emptyList()
            1 -> listOf(OwnHelper.AUTHORITY)
            else -> listOf(null, OwnHelper.AUTHORITY)
        }
        try {
            val all = buildList<Any?> { add(caller); addAll(between); addAll(said) }
            return call.invoke(provider, *all.toTypedArray()) as Bundle?
        } finally {
            // Android would treat Relay as in the foreground for as long as this holds it.
            methods.first { it.name == "removeContentProviderExternal" }.invoke(manager, OwnHelper.AUTHORITY, token)
        }
    }

    private const val SHELL = "com.android.shell"
}
