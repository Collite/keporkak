package kp.engine

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kp.model.Envelope
import kp.model.parseLine

/**
 * KP/P5/S5.3 T2 — the fold keeps each seat's open jobs, in the order asked (contracts.md §2.2, §9 "For S5.3", Amendment 124):
 * `asked` opens a job, `asked_again` counts and gives it the record's deadline, `closed` ends it; an `expired` naming it ends
 * its promised time and leaves it open; a delivery from its seat that carries a deadline moves its oldest open job's. Each
 * line here is a judgement of its own.
 */
class FoldsAJobSpec : StringSpec({
    "asked opens, in the order asked; asked again counts and takes its deadline; closed ends" {
        val log = Log().job("j-1", "asked", "reaper-1", "2026-12-27T07:00:00Z").job("j-2", "asked", "qa-1", "2026-12-27T08:00:00Z").job("j-3", "asked", "reaper-1", null)
        val asked = fold(log.lines)
        asked.jobs.keys.toList() shouldBe listOf("j-1", "j-2", "j-3")
        asked.openJobs("reaper-1").map { it.id } shouldBe listOf("j-1", "j-3")
        asked.jobs.getValue("j-1").let { listOf(it.cause, it.since, it.deadline, it.notes, it.askedAgain) } shouldBe
            listOf("m-j-1", "2026-12-27T06:30:00Z", "2026-12-27T07:00:00Z", "notes/reaper-1.md", 0)

        val again = fold(log.copy().job("j-1", "asked_again", "reaper-1", "2026-12-27T09:00:00Z").job("j-1", "asked_again", "reaper-1", "2026-12-27T10:00:00Z").lines)
        again.jobs.getValue("j-1").let { it.askedAgain to it.deadline } shouldBe (2 to "2026-12-27T10:00:00Z")
        again.jobs.keys.toList() shouldBe listOf("j-1", "j-2", "j-3")

        fold(log.copy().job("j-1", "closed", "reaper-1", null).lines).openJobs("reaper-1").map { it.id } shouldBe listOf("j-3")
    }

    "a job asked again that this log never saw asked is open, asked again once" {
        fold(Log().job("j-9", "asked_again", "retro-1", "2026-12-27T07:00:00Z").lines).jobs.getValue("j-9").askedAgain shouldBe 1
    }

    "an expired naming a job ends its promised time and leaves it open" {
        val state = fold(Log().job("j-1", "asked", "reaper-1", "2026-12-27T07:00:00Z").record("""{"event":"expired","id":"j-1","report":"bora","class":"C","ticket":3,"deadline":null}""").lines)
        state.jobs.getValue("j-1").deadline shouldBe null
        state.openTickets().getValue(3).item shouldBe "j-1"
    }

    "a delivery from the seat that carries a deadline moves its oldest open job's; one from another seat, or with none, moves nothing" {
        val log = Log().job("j-1", "asked", "reviewer-1", "2026-12-27T14:30:00Z").job("j-2", "asked", "reviewer-1", "2026-12-27T15:00:00Z")
        val moved = fold(log.copy().message("m-panda-000010", from = "reviewer-1").record("""{"event":"delivered","id":"m-panda-000010","to":["bora"],"class":"B","deadline":"2026-12-28T06:30:00Z"}""").lines)
        moved.jobs.getValue("j-1").deadline shouldBe "2026-12-28T06:30:00Z"
        moved.jobs.getValue("j-2").deadline shouldBe "2026-12-27T15:00:00Z"
        val other = fold(log.copy().message("m-panda-000010", from = "coder-1").record("""{"event":"delivered","id":"m-panda-000010","to":["bora"],"class":"B","deadline":"2026-12-28T06:30:00Z"}""").lines)
        other.jobs.getValue("j-1").deadline shouldBe "2026-12-27T14:30:00Z"
        val none = fold(log.copy().message("m-panda-000010", from = "reviewer-1").record("""{"event":"delivered","id":"m-panda-000010","to":["coder-1"],"class":"A"}""").lines)
        none.jobs.getValue("j-1").deadline shouldBe "2026-12-27T14:30:00Z"
    }
})

/** A log, line by line, each its own judgement, at 06:30 on 27 December. */
private class Log(private val text: MutableList<String> = ArrayList()) {
    fun copy() = Log(ArrayList(text))

    fun record(body: String) = apply { text += body }

    fun job(id: String, phase: String, seat: String, deadline: String?) = record(
        """{"event":"job","job":"$id","phase":"$phase","seat":"$seat","cause":"m-$id"""" + (deadline?.let { ""","deadline":"$it"""" } ?: "") + ""","notes":"notes/$seat.md"}""")

    fun message(id: String, from: String) = record(
        """{"id":"$id","thread":"$id","from":"$from","to":"bora","kind":"classify-request","subject":"s","created":"2026-12-27T06:30:00Z","by":"seat:$from"}""")

    val lines: List<Envelope> get() = text.flatMapIndexed { index, body ->
        val seq = 2 * index + 1
        listOf(parseLine("""{"v":1,"seq":$seq,"at":"2026-12-27T06:30:00Z",""" + body.removePrefix("{")), parseLine("""{"v":1,"seq":${seq + 1},"at":"2026-12-27T06:30:00Z","event":"judged","first":$seq}"""))
    }
}
