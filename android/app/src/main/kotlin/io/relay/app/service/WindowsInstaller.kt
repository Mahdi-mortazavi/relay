package io.relay.app.service

import android.content.Context
import io.relay.app.core.InstallerPage
import io.relay.app.core.UpdateDownload
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

/**
 * Relay's Windows installer, kept on this phone for a PC that has no internet yet
 * (docs/adr/0024-windows-installer-from-the-phone.md). [PairingServer][io.relay.app.net.PairingServer]
 * hands it out while Relay shares.
 */
object WindowsInstaller {

    sealed interface State {
        data object None : State

        /** [percent] is null until the size is known. */
        data class Getting(val percent: Int?) : State
        data class Ready(val offer: InstallerPage.Offer) : State

        /** [altered]: something came, and it was not what the release published. */
        data class Failed(val altered: Boolean) : State
    }

    private val _state = MutableStateFlow<State>(State.None)
    val state: StateFlow<State> = _state.asStateFlow()

    /** One thing at a time: a folder still being deleted is not the one to download into. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    /** What a browser may be given now. */
    fun offer(): InstallerPage.Offer? = (_state.value as? State.Ready)?.offer

    private fun folder(context: Context) = File(context.noBackupFilesDir, "windows")

    /** Offers again what an earlier run of Relay kept, if it is still what it was then. */
    fun recall(context: Context) {
        if (_state.value !is State.None) return
        val folder = folder(context.applicationContext)
        scope.launch {
            arriving(folder).deleteRecursively() // Left when Relay was ended in the middle of it.
            val kept = kept(folder) ?: return@launch
            _state.compareAndSet(State.None, State.Ready(kept))
        }
    }

    private fun arriving(folder: File) = File(folder.path + "-arriving")

    private fun kept(folder: File): InstallerPage.Offer? = runCatching {
        val file = File(folder, InstallerPage.FILE_NAME)
        val (version, sha256) = File(folder, NOTE).readLines()
        InstallerPage.Offer(file, version, sha256).takeIf { UpdateDownload.sha256(file.inputStream()) == sha256 }
    }.getOrNull()

    fun get(context: Context) {
        val before = _state.value
        if (before is State.Getting || !_state.compareAndSet(before, State.Getting(null))) return
        val folder = folder(context.applicationContext)
        scope.launch { _state.value = fetch(folder) }
    }

    private fun fetch(folder: File): State {
        // Somewhere else until it is checked: a browser may still be asking for the one before.
        val arriving = arriving(folder)
        folder.deleteRecursively()
        arriving.deleteRecursively()
        arriving.mkdirs()
        return try {
            receive(arriving, folder)
        } finally {
            arriving.deleteRecursively()
        }
    }

    private fun receive(arriving: File, folder: File): State {
        val file = File(arriving, InstallerPage.FILE_NAME)
        val got = UpdateFetcher.fetchAsset(file) { percent -> _state.value = State.Getting(percent) }
            ?: return State.Failed(altered = false)
        return when (UpdateDownload.verify(file, got.checksums)) {
            is UpdateDownload.Result.Ready -> {
                val sha256 = UpdateDownload.hashFor(got.checksums, file.name).orEmpty()
                File(arriving, NOTE).writeText("${got.version}\n$sha256")
                if (!arriving.renameTo(folder)) return State.Failed(altered = false)
                LocalLog.info(LocalLog.Area.UPDATE, "The Windows installer is on this phone", "version" to got.version)
                State.Ready(InstallerPage.Offer(File(folder, file.name), got.version, sha256))
            }
            UpdateDownload.Result.Unavailable -> State.Failed(altered = false)
            else -> {
                LocalLog.error(LocalLog.Area.UPDATE, "Windows installer REJECTED: it did not match the published checksum")
                State.Failed(altered = true)
            }
        }
    }

    fun delete(context: Context) {
        if (_state.value is State.Getting) return
        _state.value = State.None
        val folder = folder(context.applicationContext)
        scope.launch { folder.deleteRecursively() }
    }

    private const val NOTE = "about"
}
