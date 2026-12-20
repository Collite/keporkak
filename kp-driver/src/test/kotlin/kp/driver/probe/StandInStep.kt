package kp.driver.probe

import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.system.exitProcess

/**
 * A handshake step's stand-in, for TheConformanceSpec: run as `just conformance` runs a step of `just handshake`, it writes
 * the arguments it was given to `<--root>/asked-<step>.txt` and ends as `<--root>/ends-<step>.txt` says — `<exit> <tokens>`,
 * else `0 7` — with the two lines a handshake ends with. `<step>` is its last word, `models` or `hooks`, else `tools`.
 */
fun main(args: Array<String>) {
    val root = Path.of(args[args.indexOf("--root") + 1])
    val step = args.last().takeIf { it in setOf("models", "hooks") } ?: "tools"
    root.resolve("asked-$step.txt").writeText(args.joinToString(" "))
    val (exit, tokens) = root.resolve("ends-$step.txt").takeIf { it.exists() }?.readText()?.trim()?.split(" ")?.map(String::toInt) ?: listOf(0, 7)
    println("tokens spent: $tokens")
    println("RESULT: ${if (exit == 0) "PASS" else "FAIL"} — evidence: $root/handshake-$step.md")
    exitProcess(exit)
}
