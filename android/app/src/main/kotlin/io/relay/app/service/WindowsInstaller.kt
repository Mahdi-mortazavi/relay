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

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** What a browser may be given now. */
    fun offer(): InstallerPage.Offer? = (_state.value as? State.Ready)?.offer

    private fun folder(context: Context) = File(context.noBackupFilesDir, "windows")

    /** Offers again what an earlier run of Relay kept, if it is still what it was then. */
    fun recall(context: Context) {
        if (_state.value !is State.None) return
        val folder = folder(context.applicationContext)
        scope.launch {
            val kept = kept(folder) ?: return@launch
            _state.compareAndSet(State.None, State.Ready(kept))
        }
    }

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
        folder.deleteRecursively()
        folder.mkdirs()
        val file = File(folder, InstallerPage.FILE_NAME)
        val got = UpdateFetcher.fetchAsset(file) { percent -> _state.value = State.Getting(percent) }
            ?: return State.Failed(altered = false).also { folder.deleteRecursively() }
        return when (UpdateDownload.verify(file, got.checksums)) {
            is UpdateDownload.Result.Ready -> {
                val sha256 = UpdateDownload.hashFor(got.checksums, file.name).orEmpty()
                File(folder, NOTE).writeText("${got.version}\n$sha256")
                LocalLog.info(LocalLog.Area.UPDATE, "The Windows installer is on this phone", "version" to got.version)
                State.Ready(InstallerPage.Offer(file, got.version, sha256))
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
