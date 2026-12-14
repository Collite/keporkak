package kp.ops

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Duration
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlin.io.path.deleteIfExists

/**
 * The swap `office.swap` asks (KP/P4/S4.26; contracts.md §7, Amendment 104): the [stage] and the message that asked it
 * ([cause]); the office's [checkout] of its own repository and the commit it is to move [to] — the one `office.build` built,
 * whose launcher is kept as [launcher], `<data home>/keporkak/next/<sha>/`; the commit the office runs now, [from] — null when
 * the install names none; the folder the helper reads and writes, [folder], `<data home>/keporkak/swap/`; and how long the
 * swap may wait for nothing else in flight, [wait], asking again every [poll].
 */
data class Swap(
    val stage: String, val cause: String, val checkout: Path, val to: String, val launcher: Path, val from: String?, val folder: Path,
    val wait: Duration = OfficeSwap.WAIT, val poll: Duration = OfficeSwap.POLL,
) {
    /** What the helper reads: the swap asked. */
    val request: Path get() = folder.resolve(REQUEST)

    /** What the helper writes, and the start after it reads: the swap's result. */
    val last: Path get() = folder.resolve(LAST)

    companion object {
        const val REQUEST = "request.json"
        const val LAST = "last.json"
    }
}

/**
 * The result the helper wrote in `<data home>/keporkak/swap/last.json` (Amendment 104): the commit it was asked to swap [to],
 * for the message that asked it ([cause]); whether the new daemon was installed ([ok]) and, when not, what [failed]; the
 * office check's last line, [check]. Null from [read] for a file that is not there or not one.
 */
data class Swapped(val to: String, val cause: String?, val ok: Boolean, val failed: String?, val check: String?) {
    companion object {
        fun read(file: Path): Swapped? = runCatching {
            val json = Json.parseToJsonElement(Files.readString(file)).jsonObject
            fun text(key: String) = (json[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
            Swapped(text("to") ?: return null, text("cause"), json.getValue("ok").jsonPrimitive.content == "true", text("failed"), text("check"))
        }.getOrNull()
    }
}

/**
 * `office.swap` (Amendment 104), as the office user. It waits, up to [Swap.wait], until [held] says nothing holds it — no other
 * operation in flight, no stage in an active state or `paused`; past that it is `failed`, saying what held it, and nothing is
 * left. The launcher of the commit must be at hand. Then it leaves the helper what it needs, [Swap.request] — the result of a
 * swap before, [Swap.last], removed — and starts the second unit, `keporkak-swap.service`, with `systemctl --user start
 * --no-block` found on the [environment]'s path: the unit's start is queued, and the daemon that asked it is not waited for.
 * `ok(sha)`: the unit's start was queued — **the daemon then ends clean**, and the start after the swap records its result
 * (the one exception to Amendment 36). `failed`: the request is removed, and nothing else has changed.
 */
class OfficeSwap(
    private val environment: Map<String, String> = System.getenv(),
    private val sleep: (Duration) -> Unit = { Thread.sleep(it.toMillis()) },
    private val now: () -> Instant = Instant::now,
) {
    fun perform(swap: Swap, held: () -> String?): Performed {
        val until = now().plus(swap.wait)
        var holding = held()
        while (holding != null) {
            val left = Duration.between(now(), until)
            if (left <= Duration.ZERO) return Performed.Failed("held back past ${swap.wait} by $holding — nothing was swapped")
            sleep(minOf(swap.poll, left))
            holding = held()
        }
        if (!Files.isRegularFile(swap.launcher.resolve(LAUNCHER))) return Performed.Failed("no launcher of ${swap.to} is kept at ${swap.launcher} — nothing was swapped")
        runCatching { left(swap) }.onFailure {
            runCatching { swap.request.deleteIfExists() }
            return Performed.Failed("what the helper needs could not be left in ${swap.folder}: ${it.message} — nothing was swapped")
        }
        val started = started()
        if (started != null) {
            runCatching { swap.request.deleteIfExists() }
            return Performed.Failed("$started — nothing was swapped")
        }
        return Performed.Ok(mapOf(SHA to swap.to))
    }

    /** The request written whole — a file of its own moved into place — and the result of a swap before removed. */
    private fun left(swap: Swap) {
        Files.createDirectories(swap.folder)
        swap.last.deleteIfExists()
        val request = JsonObject(listOfNotNull(
            "stage" to JsonPrimitive(swap.stage), "cause" to JsonPrimitive(swap.cause), "checkout" to JsonPrimitive(swap.checkout.toString()),
            "to" to JsonPrimitive(swap.to), "launcher" to JsonPrimitive(swap.launcher.toString()), swap.from?.let { "from" to JsonPrimitive(it) },
            "asked" to JsonPrimitive(now().toString()),
        ).toMap())
        val writing = Files.createTempFile(swap.folder, ".request-", ".json")
        Files.writeString(writing, request.toString() + "\n")
        Files.move(writing, swap.request, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    /** `systemctl --user start --no-block keporkak-swap.service`: null when it exited 0, else why not. */
    private fun started(): String? {
        val path = environment["PATH"].orEmpty()
        val systemctl = path.split(File.pathSeparator).filter { it.isNotEmpty() }.map { Path.of(it, SYSTEMCTL) }
            .firstOrNull { Files.isExecutable(it) && !Files.isDirectory(it, LinkOption.NOFOLLOW_LINKS) }
            ?: return "no $SYSTEMCTL on the path ($path)"
        val command = listOf(systemctl.toString(), "--user", "start", "--no-block", UNIT)
        val output = Files.createTempFile("kp-swap-", ".log")
        try {
            val builder = ProcessBuilder(command).redirectErrorStream(true).redirectOutput(output.toFile()).redirectInput(ProcessBuilder.Redirect.from(File("/dev/null")))
            builder.environment().apply {
                clear()
                putAll(environment.filter { (name, value) -> !Recipe.holdsAToken(name, value) })
            }
            val process = try {
                builder.start()
            } catch (error: java.io.IOException) {
                return "$SYSTEMCTL could not be started: ${error.message}"
            }
            if (!process.waitFor(START_LIMIT.toMillis(), TimeUnit.MILLISECONDS)) {
                process.destroyForcibly()
                return "${command.drop(1).joinToString(" ")} did not end within $START_LIMIT"
            }
            val said = Files.readAllLines(output).filter { it.isNotBlank() }.takeLast(RecipeRan.LAST_LINES).joinToString(" | ")
            return if (process.exitValue() == 0) null else "$SYSTEMCTL ${command.drop(1).joinToString(" ")} exited ${process.exitValue()}: $said"
        } finally {
            output.deleteIfExists()
        }
    }

    companion object {
        /** The second unit, a oneshot: the helper `scripts/office-swap.py` (Amendment 104). */
        const val UNIT = "keporkak-swap.service"
        private const val SYSTEMCTL = "systemctl"
        private const val LAUNCHER = "bin/kp-daemon"
        private const val SHA = "sha"
        /** How long a swap waits for nothing else in flight and no stage in an active state or `paused` (Amendment 104). */
        val WAIT: Duration = Duration.ofHours(1)
        /** How often a waiting swap asks again what holds it. */
        val POLL: Duration = Duration.ofSeconds(30)
        /** How long `systemctl --user start --no-block` may take: it only queues the unit's start. */
        private val START_LIMIT: Duration = Duration.ofSeconds(60)
    }
}
