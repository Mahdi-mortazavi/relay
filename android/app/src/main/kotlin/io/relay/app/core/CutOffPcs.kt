package io.relay.app.core

/**
 * Which connected PCs a VPN on this phone has cut off, for the time in which their last handshake
 * still counts. Silence alone can be a PC with nothing to say; with [look]'s third argument it is not.
 *
 * A PC stays cut off until it is heard again, whatever becomes of the VPN: it has ended its side
 * by then, and one that has not is heard within seconds.
 */
class CutOffPcs {
    private class Heard(val bytes: Long, val at: Long)

    private val heard = mutableMapOf<String, Heard>()
    private val cut = mutableSetOf<String>()

    /** [pcs] is what each has sent so far, by its key. [blocked] is asked only when somebody is silent. */
    fun look(pcs: Map<String, Long>, nowMs: Long, blocked: () -> Boolean): Set<String> {
        heard.keys.retainAll(pcs.keys)
        for ((pc, bytes) in pcs) {
            if (heard[pc]?.bytes != bytes) {
                heard[pc] = Heard(bytes, nowMs)
                cut -= pc
            }
        }
        cut.retainAll(pcs.keys)
        val silent = heard.filter { (pc, last) -> pc !in cut && nowMs - last.at >= SILENT_MS }.keys
        if (silent.isNotEmpty() && blocked()) cut += silent
        return cut.toSet()
    }

    companion object {
        /** Long enough for what was on its way when the VPN came up. */
        const val SILENT_MS = 8_000L
    }
}
