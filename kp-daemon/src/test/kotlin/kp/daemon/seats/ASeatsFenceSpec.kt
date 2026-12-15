package kp.daemon.seats

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import kp.daemon.InForceRules
import kp.daemon.RuleFiles
import kp.daemon.checkout
import kp.daemon.fenceOf
import kp.ops.Fence
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.readLines
import kotlin.io.path.writeText

/**
 * KP/P4/S4.29 T1 to T3 — a seat's session behind the office's fence (contracts.md §7 "For S4.29", Amendment 109), held by
 * cases that need no `bwrap`. The seams: the real pool's dsk fence as `Fence.arguments` gives it (T1); and the daemon composed
 * as the service composes it ([ServiceOffice]), a seat started as the rules start one, on an office whose fence's home is the
 * fixture's folder and whose `bwrap` is the spec's — one that notes its arguments and the agent's environment and runs what
 * follows its `--`, or one that refuses, or none (T2, T3). The real `bwrap` is [ASeatBehindTheRealFenceSpec]'s.
 */
class ASeatsFenceSpec : StringSpec({
    "T1: the real pool's dsk fence writes Gradle's caches and its wrapper, and binds neither ~/.gradle nor its daemon registry" {
        val dsk = InForceRules.of(RuleFiles(checkout).read()).first!!.ruleSet.pool.offices.getValue("dsk")
        val arguments = fenceOf(dsk, emptyMap())!!.arguments(Path.of("/w"))
        val home = System.getProperty("user.home")
        bound(arguments, "--bind-try").shouldContainAll("$home/.gradle/caches", "$home/.gradle/wrapper", "$home/.cache/mise")
        bound(arguments).filter { it == "$home/.gradle" || it.startsWith("$home/.gradle/daemon") }.shouldBeEmpty()
    }
}) {
    companion object {
        /** The paths [arguments] binds, with [flag] or with any. */
        fun bound(arguments: List<String>, flag: String? = null): List<String> =
            arguments.indices.filter { arguments[it] in BINDS && (flag == null || arguments[it] == flag) }.map { arguments[it + 1] }

        private val BINDS = setOf("--bind", "--bind-try", "--ro-bind", "--ro-bind-try")
    }
}
