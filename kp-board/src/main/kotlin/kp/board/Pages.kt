package kp.board

import kp.board.Html.file
import kp.board.Html.text

/**
 * A file of the board: its path under the board's folder, its title, and its body, made only when asked. A [final] page —
 * one of a stage that has ended — shows what can no longer change: once written, it is not written again (T4).
 */
class Page(val path: String, val title: String, val final: Boolean, private val up: String, private val made: () -> String) {
    /** The body, made now: what the writer compares with what it wrote last, the line of when it was written aside. */
    fun body(): String = made()

    /** The whole page around [body], stamped with when [reading] was made and the `seq` it shows. */
    fun document(body: String, reading: Reading): String = Html.document(title, body, reading.written, reading.seq, up)
}

/**
 * The four pages (T2–T4; contracts.md §13): Board, Seats, Messages and Budgets, and the pages Messages links — one per stage,
 * per seat and per kind, and one per message, its body whole. No page holds a script or a form; each link is to a file of
 * the board, by a name made with [Html.file].
 */
object Pages {
    /** Every page [reading] gives, the style sheet among them. */
    fun of(reading: Reading): List<Page> {
        val threads = Threads(reading)
        return listOf(
            Page(Html.STYLE, "style", final = false, up = "") { Html.css },
            Page("index.html", "Board — office ${reading.office}", final = false, up = "") { board(reading) },
            Page("seats.html", "Seats — office ${reading.office}", final = false, up = "") { seats(reading) },
            Page("budgets.html", "Budgets — office ${reading.office}", final = false, up = "") { budgets(reading) },
            Page("messages.html", "Messages — office ${reading.office}", final = false, up = "") { messages(reading, threads) },
        ) + threads.pages()
    }

    /** The path of the page of the stage [stage], of the seat [seat], of the kind [kind], of the message [id]. */
    fun stagePage(stage: String) = "$MESSAGES/stage-${file(stage)}.html"
    fun seatPage(seat: String) = "$MESSAGES/seat-${file(seat)}.html"
    fun kindPage(kind: String) = "$MESSAGES/kind-${file(kind)}.html"
    fun messagePage(id: String) = "$MESSAGES/message-${file(id)}.html"

    private const val MESSAGES = "messages"

    // ---- Board (T2)

    private fun board(reading: Reading): String = buildString {
        h2("What waits for Bora")
        pre(reading.inbox)
        h2("Position — as kp status --full says it")
        val status = reading.status
        p(status.head)
        p("Bora: ${status.presence}")
        status.board?.let { p("board: $it") }
        positions("stages", status.stages, "")
        positions("seats", status.seats, "")
        if (status.scheduled.isNotEmpty()) list("scheduled seats", status.scheduled)
        status.leftOut?.let { p(it) }
        list("held", status.held)
        list("waiting", status.waiting)
        list("operations in flight", status.inFlight, "in-flight")
        list("open tickets", status.openTickets.map { "#$it" }, "tickets")
        p("budgets: ${status.budgets}")
        if (status.reload.isNotEmpty()) pre(status.reload)
        h2("Register")
        known(reading.register, pre = true)
        for (effort in reading.efforts) {
            h2("Effort ${effort.name}")
            append("<table class=\"head\">")
            listOf("state" to effort.state, "phase" to effort.phase, "next" to effort.next).forEach { (name, value) ->
                append("<tr><th>").append(name).append("</th><td>"); known(value); append("</td></tr>")
            }
            append("</table>\n")
            h3("Its newest entry")
            known(effort.newest, pre = true)
            h3("The plan's dependency chart")
            known(effort.chart, pre = true)
            h3("Its stages — in flight first, the ended below, newest first")
            append("<table class=\"stages\"><tr><th>stage</th><th>state</th><th>since</th><th>seats</th><th>pull request</th></tr>\n")
            for (stage in effort.stages) {
                val position = stage.position
                append("<tr class=\"").append(if (position.ended) "ended" else "live").append("\"><td>")
                link("", stagePage(position.name), position.name)
                append("</td><td>").append(text(position.state)).append("</td><td>").append(text(position.since)).append("</td><td>")
                append(stage.seats.joinToString(", ") { text(it) }.ifEmpty { "none" }).append("</td><td>")
                known(stage.pullRequest)
                append("</td></tr>\n")
            }
            append("</table>\n")
        }
    }

    // ---- Seats and Budgets (T3)

    private fun seats(reading: Reading): String = buildString {
        append("<table class=\"seats\"><tr><th>seat</th><th>state</th><th>since</th><th>stage</th><th>role</th><th>model</th><th>effort</th>")
        append("<th>counters</th><th>seat.* facts</th><th>its agent last wrote</th><th>transcript</th></tr>\n")
        for (seat in reading.seats) {
            val position = seat.position
            append("<tr class=\"").append(if (position.ended) "ended" else "live").append("\"><td>")
            link("", seatPage(position.name), position.name)
            append("</td><td>").append(text(position.state)).append("</td><td>").append(text(position.since)).append("</td><td>")
            append(seat.stage?.let(::text) ?: "none").append("</td><td>")
            known(seat.role); append("</td><td>"); known(seat.model); append("</td><td>"); known(seat.effort); append("</td><td>")
            append(position.counters.joinToString("<br>") { text("${it.first} ${it.second}") }.ifEmpty { "none" }).append("</td><td>")
            append(seat.facts.joinToString("<br>") { text("${it.first} = ${it.second}") }.ifEmpty { "none on the log" }).append("</td><td>")
            known(seat.wrote)
            append("</td><td>").append(text(seat.transcript)).append("</td></tr>\n")
        }
        append("</table>\n")
        // S4.6 (Amendment 119): the scheduled seats, as kp status says them — live with its job, or what waits and why not started.
        if (reading.status.scheduled.isNotEmpty()) list("scheduled seats", reading.status.scheduled)
    }

    private fun budgets(reading: Reading): String = buildString {
        val budgets = reading.budgets
        h2("The pool's budgets")
        pre(budgets.pool)
        h2("Slots in use, and by whom")
        if (budgets.slots.isEmpty()) p("none") else pre(budgets.slots)
        h2("budget.consumption")
        append("<table class=\"consumption\">")
        budgets.consumption.forEach { (fact, value) -> append("<tr><th>").append(text(fact)).append("</th><td>"); known(value); append("</td></tr>") }
        append("</table>\n")
        h2("seat.usage — the last the log holds of each seat and window")
        if (budgets.usage.isEmpty()) append("<p class=\"unknown\">unknown — the log holds no seat.usage</p>\n")
        else {
            append("<table class=\"usage\">")
            budgets.usage.forEach { (fact, value) -> append("<tr><th>").append(text(fact)).append("</th><td>").append(text(value)).append("</td></tr>") }
            append("</table>\n")
        }
    }

    // ---- Messages (T4)

    private fun messages(reading: Reading, threads: Threads): String = buildString {
        p("The log as threads, newest first. A stage that has ended has its messages on its own page.")
        val ended = threads.endedStages()
        if (ended.isNotEmpty()) {
            h2("Stages ended")
            append("<p>")
            ended.forEach { stage -> link("", stagePage(stage), stage); append(" ") }
            append("</p>\n")
        }
        h2("Threads")
        threads.lines(this, threads.live(), up = "")
    }

    /** The log's messages by thread, and the pages they make. */
    private class Threads(private val reading: Reading) {
        private val ended = reading.ended
        private val mails = reading.messages
        private fun endedMail(mail: Mail) = mail.stage != null && mail.stage in ended

        fun endedStages(): List<String> = mails.mapNotNull { it.stage }.filter { it in ended }.distinct().sortedDescending()

        /** The messages of no ended stage. */
        fun live(): List<Mail> = mails.filterNot(::endedMail)

        fun pages(): List<Page> {
            // Every stage and seat a page links has its page, whether or not a message names it.
            val stages = (mails.mapNotNull { it.stage } + reading.status.stages.map { it.name } + reading.efforts.flatMap { e -> e.stages.map { it.position.name } }).distinct()
            val seats = (mails.flatMap { listOf(it.from, it.to) + it.cc } + reading.status.seats.map { it.name } + reading.seats.map { it.position.name }).distinct()
            val kinds = mails.map { it.kind }.distinct()
            return stages.map { stage ->
                Page(stagePage(stage), "Messages of stage $stage", final = stage in ended, up = "../") { filtered(mails.filter { it.stage == stage }, emptyList()) }
            } + seats.map { seat ->
                val of = { mail: Mail -> mail.from == seat || mail.to == seat || seat in mail.cc }
                Page(seatPage(seat), "Messages of seat $seat", final = false, up = "../") { filtered(live().filter(of), mails.filter { endedMail(it) && of(it) }) }
            } + kinds.map { kind ->
                Page(kindPage(kind), "Messages of kind $kind", final = false, up = "../") { filtered(live().filter { it.kind == kind }, mails.filter { endedMail(it) && it.kind == kind }) }
            } + mails.map { mail ->
                Page(messagePage(mail.id), "Message ${mail.id}", final = endedMail(mail), up = "../") { message(mail) }
            }
        }

        /** A filter's page: [shown] as threads, and the ended stages that hold more of [elsewhere]. */
        private fun filtered(shown: List<Mail>, elsewhere: List<Mail>): String = buildString {
            val stages = elsewhere.mapNotNull { it.stage }.distinct().sortedDescending()
            if (stages.isNotEmpty()) {
                append("<p>Also in stages ended: ")
                stages.forEach { link("../", stagePage(it), it); append(" ") }
                append("</p>\n")
            }
            lines(this, shown, up = "../")
        }

        /** [shown] as threads — the thread whose newest message is newest first; in a thread, its messages in order. */
        fun lines(out: StringBuilder, shown: List<Mail>, up: String) {
            if (shown.isEmpty()) {
                out.append("<p>none</p>\n")
                return
            }
            val threads = shown.groupBy { it.thread }.values.sortedByDescending { thread -> thread.maxOf { it.seq } }
            for (thread in threads) {
                out.append("<table class=\"thread\">\n")
                for (mail in thread.sortedBy { it.seq }) {
                    out.append("<tr class=\"").append(mark(mail.outcome)).append("\"><td>").append(mail.seq).append("</td><td>").append(text(mail.at)).append("</td><td>")
                    out.link(up, kindPage(mail.kind), mail.kind)
                    out.append("</td><td>")
                    mail.stage?.let { out.link(up, stagePage(it), it) } ?: out.append("no stage")
                    out.append("</td><td>")
                    out.link(up, seatPage(mail.from), mail.from)
                    out.append(" → ")
                    out.link(up, seatPage(mail.to), mail.to)
                    mail.cc.forEach { out.append(", cc "); out.link(up, seatPage(it), it) }
                    out.append("</td><td>")
                    out.link(up, messagePage(mail.id), mail.subject)
                    out.append("</td><td>").append(text(said(mail.outcome))).append("</td></tr>\n")
                }
                out.append("</table>\n")
            }
        }

        /** A message's page: its head, subject, body whole, pointers and args, and what became of it. */
        private fun message(mail: Mail): String = buildString {
            append("<table class=\"message\">")
            row("id", mail.id); row("thread", mail.thread); mail.re?.let { row("re", it) }
            append("<tr><th>kind</th><td>"); link("../", kindPage(mail.kind), mail.kind); append("</td></tr>")
            append("<tr><th>stage</th><td>"); mail.stage?.let { link("../", stagePage(it), it) } ?: append("no stage"); append("</td></tr>")
            append("<tr><th>from</th><td>"); link("../", seatPage(mail.from), mail.from); append("</td></tr>")
            append("<tr><th>to</th><td>"); link("../", seatPage(mail.to), mail.to); mail.cc.forEach { append(", cc "); link("../", seatPage(it), it) }; append("</td></tr>")
            row("at", mail.at); row("seq", mail.seq.toString())
            append("<tr><th>outcome</th><td class=\"").append(mark(mail.outcome)).append("\">").append(text(said(mail.outcome))).append("</td></tr>")
            row("subject", mail.subject)
            append("</table>\n")
            h2("body")
            mail.body?.let { pre(listOf(it)) } ?: p("none")
            h2("pointers")
            if (mail.pointers.isEmpty()) p("none") else pre(mail.pointers)
            h2("args")
            mail.args?.let { pre(listOf(it)) } ?: p("none")
        }

        private fun StringBuilder.row(name: String, value: String) {
            append("<tr><th>").append(name).append("</th><td>").append(text(value)).append("</td></tr>")
        }

        private fun mark(outcome: Outcome) = when (outcome) {
            is Outcome.Delivered -> "delivered"
            is Outcome.Refused -> "refused"
            is Outcome.Held -> "held"
            Outcome.Pending -> "pending"
        }

        private fun said(outcome: Outcome) = when (outcome) {
            is Outcome.Delivered -> "delivered, class ${outcome.deliveryClass}"
            is Outcome.Refused -> "REFUSED by ${outcome.rule}: ${outcome.requirement}"
            is Outcome.Held -> "HELD by ${outcome.by} until ${outcome.until}"
            Outcome.Pending -> "not judged yet"
        }
    }

    // ---- the pieces, each value through Html.text

    private fun StringBuilder.h2(title: String) = append("<h2>").append(text(title)).append("</h2>\n")
    private fun StringBuilder.h3(title: String) = append("<h3>").append(text(title)).append("</h3>\n")
    private fun StringBuilder.p(line: String) = append("<p>").append(text(line)).append("</p>\n")
    private fun StringBuilder.pre(lines: List<String>) = append("<pre>").append(lines.joinToString("\n") { text(it) }).append("</pre>\n")

    private fun StringBuilder.link(up: String, path: String, name: String) =
        append("<a href=\"").append(text(up + path)).append("\">").append(text(name)).append("</a>")

    private fun StringBuilder.known(value: Known, pre: Boolean = false) {
        when (value) {
            is Known.Is -> if (pre) pre(listOf(value.text)) else append(text(value.text))
            is Known.Unknown -> append("<span class=\"unknown\">unknown — ").append(text(value.missing)).append("</span>")
        }
    }

    private fun StringBuilder.positions(what: String, positions: List<Position>, up: String) {
        append("<table class=\"").append(what).append("\"><tr><th>").append(what).append("</th><th>state</th><th>since</th><th>counters</th></tr>\n")
        for (position in positions) {
            append("<tr class=\"").append(if (position.ended) "ended" else "live").append("\"><td class=\"name\">")
            if (what == "stages") link(up, stagePage(position.name), position.name) else link(up, seatPage(position.name), position.name)
            append("</td><td class=\"state\">").append(text(position.state)).append("</td><td>").append(text(position.since)).append("</td><td>")
            append(position.counters.joinToString(" · ") { text("${it.first} ${it.second}") }).append("</td></tr>\n")
        }
        append("</table>\n")
    }

    private fun StringBuilder.list(name: String, entries: List<String>, kind: String = name) {
        append("<p class=\"").append(kind).append("\">").append(text(name)).append(": ")
        append(entries.joinToString("; ") { "<span class=\"entry\">${text(it)}</span>" }.ifEmpty { "none" })
        append("</p>\n")
    }
}
