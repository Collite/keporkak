package kp.daemon.carried

import kotlinx.serialization.json.JsonObject
import java.net.ServerSocket
import java.nio.file.Path

/** S4.9 T3: what a seat's render names — to be built. */
class Renders(@Suppress("UNUSED_PARAMETER") root: Path) {
    fun refusal(seat: String, kind: String, args: JsonObject?): String? = TODO("S4.9 T3: $seat $kind $args")
}

/** S4.9 T5: [count] free ports — to be built. */
fun freePorts(count: Int, open: () -> ServerSocket = { ServerSocket(0) }): List<Int> = TODO("S4.9 T5: $count ${open.javaClass}")
