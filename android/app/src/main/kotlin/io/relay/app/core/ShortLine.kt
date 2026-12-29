package io.relay.app.core

import java.io.BufferedReader
import java.io.IOException

/**
 * The next line from somebody who may be anybody on the network, or null at the end. readLine()
 * would keep a line without an end for as long as it comes, until the app has no memory left.
 */
@Throws(IOException::class)
fun BufferedReader.shortLine(most: Int = 16 * 1024): String? {
    val line = StringBuilder()
    while (true) {
        when (val c = read()) {
            -1 -> return line.toString().ifEmpty { null }
            '\n'.code -> return line.removeSuffix("\r").toString()
            else -> {
                if (line.length >= most) throw IOException("a line without an end")
                line.append(c.toChar())
            }
        }
    }
}
