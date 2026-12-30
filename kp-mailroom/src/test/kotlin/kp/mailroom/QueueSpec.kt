package kp.mailroom

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.should
import io.kotest.matchers.shouldBe
import kp.model.Delivered
import kp.model.Held
import kotlin.time.Duration.Companion.minutes

/** S1.4 T7 — QA's queue (robots/qa.yaml `queue:`): one request at a time, in the order of kinds given, then first come first served. */
class QueueSpec : StringSpec({
    afterTest { Office.checkAndCloseAll() }

    val certify = """{"task": "T5", "done": "D1", "verify": "the candidate"}"""
    val roll = """{"pin": "image-head-1", "smoke": "the stage smoke"}"""
    fun qa() = Office(walk = "H-3", others = (1..4).associate { "KP/P3/S3.$it" to "released" }, robots = true)
    fun Office.handed(): List<String> = readBack().records<Delivered>().filter { "qa" in it.to }.map { it.id }

    "the first request is handed over at once — S4.18 T5: not kept, the queue having handed over no job — its deadline counted from the hand-over" {
        val office = qa()

        val first = office.send("coder-1", """{"kind": "qa-request", "stage": "KP/P3/S3.1", "args": $certify}""")

        office.readBack().story() shouldBe listOf("qa-request delivered")
        office.readBack().records<Held>() shouldBe emptyList()
        office.readBack().records<Delivered>().single { it.id == first.id }.deadline?.value shouldBe "2026-11-16T11:00:00Z"
    }

    "a second request is kept while the first job's wait stands, its hold naming that job's stage, and let go on the first one's namespace gone" {
        val office = qa()

        office.send("coder-1", """{"kind": "qa-request", "stage": "KP/P3/S3.1", "args": $certify}""")
        val second = office.send("coder-2", """{"kind": "qa-request", "stage": "KP/P3/S3.2", "args": $certify}""")

        office.readBack().records<Held>().map { "${it.id} ${it.by} until ${it.until}" } shouldBe listOf("${second.id} robot:QA-6 until live.namespace_absent(stage=KP/P3/S3.1)")
        office.handed().size shouldBe 1
        office.clock.advance(121.minutes)
        office.mailroom.tick()
        office.handed().last() shouldBe second.id
    }

    "the waiting go deploys first, then first come first served, each when the last one's wait is over" {
        val office = qa()

        val running = office.send("coder-1", """{"kind": "qa-request", "stage": "KP/P3/S3.1", "args": $certify}""")
        val early = office.send("coder-2", """{"kind": "qa-request", "stage": "KP/P3/S3.2", "args": $certify}""")
        val late = office.send("coder-1", """{"kind": "qa-request", "stage": "KP/P3/S3.3", "args": $certify}""")
        val deploy = office.send("teamlead", """{"kind": "deploy-request", "stage": "KP/P3/S3.4", "args": $roll}""")
        repeat(3) { office.clock.advance(121.minutes); office.mailroom.tick() }

        office.handed() shouldBe listOf(running.id, deploy.id, early.id, late.id)
    }

    "B1 — once a job has been handed over and its wait is over, a request the queue lets go in the same arrival leaves no held record; while the job's namespace stands, it is held" {
        val office = qa()
        office.facts.set("KP/P3/S3.1", "live.namespace_absent", false)
        office.send("coder-1", """{"kind": "qa-request", "stage": "KP/P3/S3.1", "args": $certify}""")
        office.clock.advance(121.minutes)
        office.mailroom.tick()

        val standing = office.send("coder-2", """{"kind": "qa-request", "stage": "KP/P3/S3.2", "args": $certify}""")
        // S5.6 T5: QA's job, past its promised time while the namespace stands, is a hold of its own on the seat (SEAT-68) — not the queue's.
        office.readBack().records<Held>().filter { it.by.startsWith("robot:") }.map { "${it.id} until ${it.until}" } shouldBe listOf("${standing.id} until live.namespace_absent(stage=KP/P3/S3.1)")

        val other = qa()
        other.facts.set("KP/P3/S3.1", "live.namespace_absent", true)
        other.send("coder-1", """{"kind": "qa-request", "stage": "KP/P3/S3.1", "args": $certify}""")
        other.clock.advance(121.minutes)
        other.mailroom.tick()

        val second = other.send("coder-2", """{"kind": "qa-request", "stage": "KP/P3/S3.2", "args": $certify}""")
        other.readBack().records<Held>().filter { it.by.startsWith("robot:") } shouldBe emptyList()
        other.handed().last() shouldBe second.id
        other.readBack().story().filter { it.startsWith("qa-request") } shouldBe listOf("qa-request delivered", "qa-request delivered")
    }

    "a request the queue would keep that its kind refuses is refused at once, not kept" {
        val office = qa()
        office.facts.set("list.task_exists", false)

        val asked = office.send("coder-1", """{"kind": "qa-request", "stage": "KP/P3/S3.1", "args": $certify}""")

        asked should refusedBy("qa-request", "{fact: list.task_exists, id: {arg: task}}")
        office.readBack().records<Held>() shouldBe emptyList()
    }
})
