package kp.daemon

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.io.path.exists
import kotlin.io.path.readLines
import kotlin.io.path.setPosixFilePermissions
import kotlin.io.path.writeText

/**
 * KP/P5/S5.6 T12, T13: kp-notify reads the inbox's lines as they are since — a hold of Bora's at its top (`h-<seq> · <chain> · …`), which
 * has no line of the three: counted at its start, and raised at once when it comes, its chain the title.
 */
class KpNotifyReadsTheHoldsSpec : StringSpec({
    "a hold of Bora's is counted at the start and raised at once when it comes" {
        val dir = Files.createTempDirectory("kp-notify-holds-")
        val raised = dir.resolve("notifications")
        val hold = "12-30 14:02 · h-41 · office.swap for KP/P5/S5.6 ← run.keep for m-dsk-000031 · release: bora · since 12-30 14:00"
        val next = "12-30 14:05 · h-47 · a wake of retro-1 ← the start of retro-1 · release: bora · since 12-30 14:05"
        fun executable(name: String, text: String) =
            dir.resolve(name).apply { writeText(text.trimIndent() + "\n") }.setPosixFilePermissions(java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"))
        // A canned office: the inbox with one hold; followed, a second hold, then the connection stays open.
        executable("ssh", """
            #!/bin/sh
            case "${'$'}*" in
                *--follow*) printf '%s\n%s\n' '$hold' '   kp view hold h-41'; printf '%s\n' '$next'; sleep 30 ;;
                *) printf '%s\n%s\n' '$hold' '   kp view hold h-41' ;;
            esac
        """)
        executable("osascript", """
            #!/bin/sh
            shift
            cat > /dev/null
            printf '%s|%s|%s\n' "$1" "$2" "$3" >> "$raised"
        """)
        val started = ProcessBuilder(checkout.resolve("tools/kp-notify").toString(), "dsk").redirectErrorStream(true).redirectOutput(dir.resolve("said").toFile())
            .apply { environment()["PATH"] = "$dir:" + System.getenv("PATH") }.start()
        try {
            val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
            while (!(raised.exists() && raised.readLines().size >= 2)) {
                check(System.nanoTime() < end) { "the hold not raised: ${if (raised.exists()) raised.readLines() else emptyList()}" }
                Thread.sleep(50)
            }
            raised.readLines() shouldBe listOf("Keporkak|dsk|1 item waits for you", "h-47 a wake of retro-1 ← the start of retro-1||")
        } finally {
            started.destroy()
            started.waitFor(10, TimeUnit.SECONDS)
        }
    }
})
