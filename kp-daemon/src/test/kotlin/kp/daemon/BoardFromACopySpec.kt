package kp.daemon

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kp.mailroom.FactSource
import kp.mailroom.OperationResult
import kp.mailroom.Operations
import java.nio.file.Path
import kotlin.io.path.exists

/**
 * KP/P4/S4.4's hand-off: the four pages written from a copy of an office's log. Runs only where `KP_BOARD_FROM` names a
 * copy of a project folder (its `mail/` with the office's log) — never the project itself; the office on it performs
 * nothing and delivers to no seat. The pages land in `KP_BOARD_TO`.
 */
class BoardFromACopySpec : StringSpec({
    val from = System.getenv("KP_BOARD_FROM")
    val to = System.getenv("KP_BOARD_TO")
    "the board written from a copy of an office's log".config(enabled = from != null && to != null) {
        val project = Path.of(from!!)
        val office = Office.start(System.getenv("KP_BOARD_OFFICE") ?: "dsk", project, checkout, FactSource { _, _ -> null },
            Operations { _, done -> done(OperationResult.Failed("the hand-off's office performs nothing")) }, NoSeats, serviceClock)
        office.use {
            val board = Board(office, Path.of(to!!), FactSource { _, _ -> null }, say = { println(it) })
            board.use {
                board.run()
                println("board: seq ${office.state.seq}, ${board.wroteLast.size} files, ${board.lastTook} to ${board.folder}")
                listOf("index.html", "seats.html", "messages.html", "budgets.html").all { board.folder.resolve(it).exists() } shouldBe true
            }
        }
    }
})
