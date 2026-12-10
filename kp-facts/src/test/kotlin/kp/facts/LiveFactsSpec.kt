package kp.facts

import io.kotest.core.spec.style.FreeSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readLines
import kotlin.io.path.writeText

/**
 * KP/P4/S4.1 T1 — the two observed facts of a `qa-report` (contracts.md §4.4, §2.2 "For S4.1", Amendment 85; D-207). The
 * seam: one reader of the live target, [LiveTarget] — what the cluster tool answers for a namespace, asked with the target's
 * context — behind [LiveFacts], tabled here with a reader of the spec's own; [ClusterTool], the reader the daemon asks, on
 * the faked tool of `tests/fakes/`; `fixture.exists` through `kp-facts`' one entry on a project checkout.
 */
class LiveFactsSpec : FreeSpec({
    "live.namespace_absent: true, false, and unknown when the reader fails — never false for a failure" - {
        val present = LiveTarget { name -> NamespaceAnswer.Present("namespace/$name") }
        val absent = LiveTarget { NamespaceAnswer.Absent("no such namespace") }
        val failed = LiveTarget { NamespaceAnswer.Failed("Unable to connect to the server") }
        "by name" {
            LiveFacts(absent).observe(ABSENT, mapOf("name" to "qa-s1")).value shouldBe true
            LiveFacts(present).observe(ABSENT, mapOf("name" to "qa-s1")).value shouldBe false
            LiveFacts(failed).observe(ABSENT, mapOf("name" to "qa-s1")).missing!! shouldContain "Unable to connect to the server"
        }
        "by stage: the stage's qa-<stage> namespace" {
            val asked = mutableListOf<String>()
            val reader = LiveTarget { name -> asked += name; NamespaceAnswer.Absent("none") }
            LiveFacts(reader).observe(ABSENT, mapOf("stage" to "KP/P4/S4.1")).value shouldBe true
            asked shouldBe listOf("qa-kp-p4-s4-1")
            LiveFacts(failed).observe(ABSENT, mapOf("stage" to "KP/P4/S4.1")).value shouldBe null
        }
        "a name that is no namespace's, or neither name nor stage, is unknown and the reader is not asked" {
            val asked = mutableListOf<String>()
            val reader = LiveTarget { name -> asked += name; NamespaceAnswer.Absent("none") }
            listOf(mapOf("name" to "--all"), mapOf("name" to "Qa_S1"), mapOf("name" to "x".repeat(64)), emptyMap<String, Any>()).forEach { params ->
                LiveFacts(reader).observe(ABSENT, params).value shouldBe null
            }
            asked shouldBe emptyList()
        }
        "live.rollout_complete stays unknown: it is S4.2's" {
            LiveFacts(absent).observe("live.rollout_complete", mapOf("target" to "bp-dsk", "pin" to "x")).missing!! shouldContain "S4.2"
        }
    }

    "the reader on the faked cluster tool: every call names the context and the kubeconfig, and a failure is a failure" - {
        "a namespace that stands is present, one that does not is absent, and an unreachable target fails" {
            val tool = FakeTool(tempdir().toPath())
            val reader = ClusterTool(tool.path, tool.kubeconfig, "bp-dsk")
            tool.world("""{"namespaces": {"qa-s1": {"labels": {}, "annotations": {}, "pods": [], "terminating": true}}}""")
            (reader.namespace("qa-s1") is NamespaceAnswer.Present) shouldBe true
            (reader.namespace("qa-s2") is NamespaceAnswer.Absent) shouldBe true
            tool.world("""{"namespaces": {}, "fail": "Unable to connect to the server"}""")
            val failed = reader.namespace("qa-s1")
            (failed as NamespaceAnswer.Failed).reason shouldContain "Unable to connect to the server"
            failed.reason shouldNotContain SECRET
            tool.calls().forEach { args ->
                args.windowed(2).any { it == listOf("--context", "bp-dsk") } shouldBe true
                args.windowed(2).any { it == listOf("--kubeconfig", tool.kubeconfig.toString()) } shouldBe true
            }
            tool.calls().size shouldBe 3
        }
        "no tool on the path, or one that does not end, fails" {
            (ClusterTool(null, Path.of("/nonexistent"), "bp-dsk").namespace("qa-s1") is NamespaceAnswer.Failed) shouldBe true
            val folder = tempdir().toPath()
            val slow = folder.resolve("slow").apply { writeText("#!/bin/sh\nexec sleep 30\n"); toFile().setExecutable(true) }
            (ClusterTool(slow, Path.of("/nonexistent"), "bp-dsk", java.time.Duration.ofMillis(300)).namespace("qa-s1") as NamespaceAnswer.Failed).reason shouldContain "did not end"
        }
        "an answer that is neither nothing nor the namespace fails" {
            val folder = tempdir().toPath()
            val odd = folder.resolve("odd").apply { writeText("#!/bin/sh\necho 'pod/x'\n"); toFile().setExecutable(true) }
            (ClusterTool(odd, Path.of("/nonexistent"), "bp-dsk").namespace("qa-s1") is NamespaceAnswer.Failed) shouldBe true
        }
    }

    "`fixture.exists`: a pointer in the project that is there, one that is not, one that leaves the project" {
        val office = Office(tempdir())
        office.project.write("toy/fixtures/s1.json", "{}\n")
        office.observe(FIXTURE, "pointer" to "toy/fixtures/s1.json").value shouldBe true
        office.observe(FIXTURE, "pointer" to "project:toy/fixtures/s1.json").value shouldBe true
        office.observe(FIXTURE, "pointer" to "toy/fixtures/s2.json").value shouldBe false
        office.observe(FIXTURE, "pointer" to "../keporkak/README.md").value shouldBe false
        office.observe(FIXTURE, "pointer" to office.keporkak.dir.resolve("README.md").toString()).value shouldBe false
        Files.createSymbolicLink(office.project.dir.resolve("out"), office.keporkak.dir)
        office.observe(FIXTURE, "pointer" to "out/README.md").value shouldBe false
        office.observe(FIXTURE).value shouldBe null
    }
}) {
    private companion object {
        const val ABSENT = "live.namespace_absent"
        const val FIXTURE = "fixture.exists"
        const val SECRET = "a-made-up-credential"
    }
}

/** The faked cluster tool of `tests/fakes/`, copied into [folder] with its world beside it, and a made-up kubeconfig. */
private class FakeTool(folder: Path) {
    val path: Path = folder.resolve("bin").createDirectories().resolve("kubectl").also { Files.copy(Path.of(System.getProperty("kp.root"), "tests/fakes/kubectl"), it); it.toFile().setExecutable(true) }
    val kubeconfig: Path = folder.resolve("kubeconfig.yaml").apply { writeText("# made up\nusers:\n- name: u\n  user: {token: a-made-up-credential}\n") }

    fun world(json: String) = path.resolveSibling("state.json").writeText(json)

    fun calls(): List<List<String>> = path.resolveSibling("calls.jsonl").readLines().filter { it.isNotBlank() }.map { line ->
        (Json.parseToJsonElement(line) as JsonObject).getValue("args").jsonArray.map { it.jsonPrimitive.content }
    }
}
