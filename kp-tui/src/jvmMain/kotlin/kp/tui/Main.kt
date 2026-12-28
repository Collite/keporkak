package kp.tui

import kotlin.system.exitProcess

/** The same entry on the JVM, which carries the specs and never a terminal (`kb/architecture.md` §2). */
fun main(arguments: Array<String>) {
    val said = entry(arguments.toList(), "jvm") { false }
    print(said.out)
    System.out.flush()
    System.err.print(said.err)
    exitProcess(said.exit ?: 0)
}
