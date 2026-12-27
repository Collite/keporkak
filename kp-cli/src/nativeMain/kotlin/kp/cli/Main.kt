package kp.cli

import kotlin.system.exitProcess

/** T1's proof (D-452): connect to the socket at the first word, write the second as a line, copy what comes to the end. */
fun main(arguments: Array<String>) {
    val connection = try {
        UnixConnection.connect(arguments[0])
    } catch (failure: Unconnected) {
        writeAll(2, "kp: ${failure.reason}\n".encodeToByteArray())
        exitProcess(4)
    }
    connection.send((arguments[1] + "\n").encodeToByteArray())
    val buffer = ByteArray(65536)
    while (true) {
        val count = connection.receive(buffer) ?: break
        writeAll(1, buffer.copyOf(count))
    }
    connection.close()
}
