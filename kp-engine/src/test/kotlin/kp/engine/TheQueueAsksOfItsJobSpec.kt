package kp.engine

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

/**
 * KP/P4/S4.18 T1, T5 — a robot's queue asks its `next_when` only once it has handed over a job, and of that job's stage
 * (contracts.md §2.2 "For S4.18", §8, Amendment 87; S4.1's Found line 7). `QA-6` asked `live.namespace_absent` of no stage
 * while it had handed over no job: the fact was unknown, so every first `qa-request` was held and let go as its own arrival
 * ended — a `held` record with no wait behind it. Now a request the queue would let go in the same arrival is not held; a
 * second job still waits while the first one's namespace stands, and its hold names that job's stage. `robots/qa.yaml` is
 * master's. The seam: the engine's `react` and `hears` on a table, as the mailroom hands them over.
 */
class TheQueueAsksOfItsJobSpec : StringSpec({
    val engine = supervised()
    val certify = """{"task": "T5", "done": "D1", "verify": "the candidate"}"""
    val first = "KP/P4/S4.1"
    val second = "KP/P4/S4.2"
    fun asked(id: String, stage: String) = message("qa-request", "coder-1", certify, id = id, stage = stage, to = "qa")

    "with no job handed over, a first qa-request is not held, and the queue's next_when is not asked" {
        val arrival = Trigger.Arrival(asked("m-panda-000010", first))

        engine.hears(State(), arrival).none { it.name == "live.namespace_absent" } shouldBe true
        engine.react(State(), arrival, table("now" to NOW)).held shouldBe null

        // A request a log before S4.18 left held with no job handed over: the queue lets it go without asking next_when.
        val stray = folded(after(State(), """{"id":"m-panda-000010","thread":"m-panda-000010","from":"coder-1","to":"qa","kind":"qa-request","stage":"$first","subject":"qa-request","created":"$NOW","by":"seat:coder-1","args":$certify}""",
            """{"event":"held","id":"m-panda-000010","by":"robot:QA-6","until":"live.namespace_absent"}"""))
        val release = engine.holders(stray).single()
        release.job shouldBe null
        engine.hears(stray, release).none { it.name == "live.namespace_absent" } shouldBe true
        engine.react(stray, release, table("now" to NOW)).released shouldBe listOf("m-panda-000010")
    }

    "with a job handed over whose namespace stands, the second is held naming that job's stage, and let go when it is gone" {
        val handed = folded(after(State(), *sent("m-panda-000010", "qa-request", "coder-1", to = "qa", args = certify, stage = first)))
        val arrival = Trigger.Arrival(asked("m-panda-000020", second))

        // B1: the arrival asks the queue's next_when of the job's stage — the table the mailroom collects for `queued`'s release.
        val asked = engine.queued(handed, arrival)
        asked?.job shouldBe "m-panda-000010"
        engine.react(handed, arrival, table("now" to NOW), queued = table("now" to NOW, "live.namespace_absent" to true)).held shouldBe null
        engine.react(handed, arrival, table("now" to NOW), queued = table("now" to NOW, "live.namespace_absent" to false)).held?.by shouldBe "robot:QA-6"

        val held = engine.react(handed, arrival, table("now" to NOW)).held
        held?.by shouldBe "robot:QA-6"
        held?.until shouldBe "live.namespace_absent(stage=$first)"

        val waiting = folded(after(handed, """{"id":"m-panda-000020","thread":"m-panda-000020","from":"coder-1","to":"qa","kind":"qa-request","stage":"$second","subject":"qa-request","created":"$NOW","by":"seat:coder-1","args":$certify}""",
            """{"event":"held","id":"m-panda-000020","by":"robot:QA-6","until":"live.namespace_absent(stage=$first)"}"""), handed)
        val release = engine.holders(waiting).single()
        release.job shouldBe "m-panda-000010"
        engine.hears(waiting, release).filter { it.name == "live.namespace_absent" } shouldBe listOf(Need("live.namespace_absent", emptyMap()))
        engine.react(waiting, release, table("now" to NOW, "live.namespace_absent" to false)).released shouldBe emptyList()
        engine.react(waiting, release, table("now" to NOW, "live.namespace_absent" to true)).released shouldBe listOf("m-panda-000020")
    }
})
