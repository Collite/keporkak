package kp.tui

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kp.cli.Frame
import kp.cli.FrameJson
import kp.cli.Head
import kp.cli.Hello
import kp.cli.View

/** The feed this program reads (`kb/contracts.md` §0, §8). */
const val FEED = 1

/** What one line of an office is to this program. */
internal sealed interface Told {
    data class Greeting(val hello: Hello) : Told

    /** A `hello` of a feed this program does not read; [office] is null when it does not say its name in the way we know. */
    data class OtherFeed(val office: String?, val feed: Int) : Told
    data class Position(val head: Head) : Told
    data class Shown(val view: View) : Told
}

/**
 * A line of a feed, or of `kp view`, read with `kp-cli`'s shapes. Null for a line that is no frame, a frame of a kind this module
 * does not know, and one that lacks what the contract says is always there: passed over, never a failure.
 */
internal fun told(line: String): Told? {
    val frame = runCatching { FrameJson.parseToJsonElement(line) as? JsonObject }.getOrNull() ?: return null
    // The number is read before the shape: what else a hello of another feed holds is not known here.
    (frame["hello"] as? JsonObject)?.let { hello ->
        val feed = (hello["feed"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
        if (feed != null && feed != FEED) return Told.OtherFeed((hello["office"] as? JsonPrimitive)?.contentOrNull, feed)
    }
    val read = runCatching { FrameJson.decodeFromJsonElement(Frame.serializer(), frame) }.getOrNull() ?: return null
    read.hello?.let { return Told.Greeting(it) }
    read.head?.let { return Told.Position(it) }
    return read.view?.let { Told.Shown(it) }
}
