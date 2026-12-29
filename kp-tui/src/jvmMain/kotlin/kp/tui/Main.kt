package kp.tui

import java.time.Instant
import java.time.ZoneId
import kotlin.system.exitProcess

/** The same entry on the JVM, which carries the specs and never a terminal (`kb/architecture.md` §2). */
fun main(arguments: Array<String>) {
    val said = entry(arguments.toList(), "jvm", { System.`in`.readBytes().decodeToString().lines() }, { ZoneId.systemDefault().rules.getOffset(Instant.ofEpochSecond(it)).totalSeconds }) { false }
    System.out.write(said.out.encodeToByteArray())
    System.out.flush()
    System.err.print(said.err)
    exitProcess(said.exit ?: 0)
}
