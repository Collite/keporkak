package kp.daemon

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * KP/P4/S4.27 T6 (#150; contracts.md §7 "For S4.27", Amendment 106) — an `office.swap` performed before the daemon's start has
 * returned: the service's [Service.SwapEnding], given to the office's performers before the start, waits for the start and
 * then ends the daemon as any other swap does — closed, then the process ended `0`, once. Before S4.27 it only said that it
 * could not end the daemon, and left that to the helper.
 */
class ASwapBeforeTheStartSpec : StringSpec({
    "asked before the start has returned, the daemon is not ended until it has, and then it is: closed, then exit 0, once" {
        val ended = Ended()
        val ending = Service.SwapEnding(ended::exit)
        ending.ask()
        ending.ask()
        Thread.sleep(QUIET_MILLIS)
        ended.said shouldBe emptyList()

        ending.started(ended.daemon)
        ended.await()
        Thread.sleep(QUIET_MILLIS)
        ended.said shouldBe listOf("closed", "exit 0")
    }

    "asked after the start, the daemon is ended at once: closed, then exit 0" {
        val ended = Ended()
        val ending = Service.SwapEnding(ended::exit)
        ending.started(ended.daemon)
        Thread.sleep(QUIET_MILLIS)
        ended.said shouldBe emptyList()

        ending.ask()
        ended.await()
        ended.said shouldBe listOf("closed", "exit 0")
    }
}) {
    private companion object {
        const val QUIET_MILLIS = 300L
    }
}

/** What a daemon ended by the swap went through: its close and the process's exit, in order. */
private class Ended {
    val said = CopyOnWriteArrayList<String>()
    private val exited = CountDownLatch(1)
    val daemon = AutoCloseable { said += "closed" }

    fun exit(code: Int) {
        said += "exit $code"
        exited.countDown()
    }

    fun await() = check(exited.await(10, TimeUnit.SECONDS)) { "the daemon was not ended" }
}
