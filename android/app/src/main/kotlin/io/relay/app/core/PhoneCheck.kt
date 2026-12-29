package io.relay.app.core

/**
 * "Check the connection" on the phone: each part of the way, and the one thing that is wrong
 * (docs/adr/0023-check-the-connection.md). All of this is known on the phone and asks nobody.
 */
object PhoneCheck {

    enum class Verdict { GOOD, WARN, BAD, NOT_YET }

    enum class Part { LINK, WAY_IN, INTERNET, PC }

    enum class Finding { NOTHING, NOT_SHARING, NO_LINK, VPN_BLOCKS, VPN_MAY_BLOCK, NO_INTERNET, INTERNET_UNSURE, PC_SILENT, NO_PC }

    data class Facts(
        val sharing: Boolean,
        /** Whether there is a Wi-Fi, hotspot or cable network that a PC can be on. */
        val link: Boolean,
        /** Known, not suspected: a VPN that keeps the PC out, with no helper past it and no cable. */
        val vpnBlocks: Boolean,
        /** Whether that may be so: Relay is inside a VPN, and nobody can tell. */
        val vpnMayBlock: Boolean,
        /** Android's own word, which some networks make it get wrong. */
        val internet: Boolean,
        val pcs: Int,
        val reconnecting: Boolean,
    )

    data class Result(val parts: Map<Part, Verdict>, val finding: Finding)

    fun judge(facts: Facts): Result {
        val pc = facts.pcs > 0 && !facts.reconnecting
        val parts = linkedMapOf(
            Part.LINK to if (facts.link || pc) Verdict.GOOD else Verdict.BAD,
            Part.WAY_IN to when {
                // A PC that is in has found a way in, whatever the VPN looks like.
                pc -> Verdict.GOOD
                facts.vpnBlocks -> Verdict.BAD
                facts.vpnMayBlock -> Verdict.WARN
                else -> Verdict.GOOD
            },
            Part.INTERNET to if (facts.internet) Verdict.GOOD else Verdict.WARN,
            Part.PC to when {
                pc -> Verdict.GOOD
                facts.reconnecting -> Verdict.BAD
                else -> Verdict.NOT_YET
            },
        )
        val finding = when {
            parts[Part.LINK] == Verdict.BAD -> Finding.NO_LINK
            parts[Part.WAY_IN] == Verdict.BAD -> Finding.VPN_BLOCKS
            !facts.sharing -> Finding.NOT_SHARING
            facts.reconnecting -> Finding.PC_SILENT
            // Some networks close only Android's own test, and then all is well (ADR-0023).
            !facts.internet -> if (pc) Finding.INTERNET_UNSURE else Finding.NO_INTERNET
            pc -> Finding.NOTHING
            facts.vpnMayBlock -> Finding.VPN_MAY_BLOCK
            else -> Finding.NO_PC
        }
        return Result(parts, finding)
    }

    /** Where the PC's traffic comes out. [country] is two letters, or null when it was not said. */
    data class Exit(val address: String, val country: String?)

    /** Reads `/cdn-cgi/trace`: a line for each fact, `name=value`. Null when it is not that. */
    fun parseTrace(text: String): Exit? {
        fun value(name: String) = text.lineSequence().map(String::trim)
            .firstOrNull { it.startsWith("$name=") }?.removePrefix("$name=")
        val address = value("ip")?.takeIf { it.length in 2..45 && it.all { c -> c in "0123456789abcdefABCDEF.:" } } ?: return null
        // XX is "unknown" and T1 is Tor, neither of which is a country.
        return Exit(address, value("loc")?.takeIf { it.length == 2 && it != "XX" && it.all { c -> c in 'A'..'Z' } })
    }
}
