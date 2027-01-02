package kp.tui

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

private const val HEARD = "office dsk · rules 278b46af6c93 · log at seq 48211 · as of 14:02:07        Bora: present · not signed in"
private const val STALE = "office dsk · rules 278b46af6c93 · log at seq 48211 · stale — last heard 14:02:07        Bora: present · not signed in"

private const val MUTE = "dsk: its kp says nothing and may be too old — start kp-tui again once it is replaced"

/** The rules of time (`kb/contracts.md` §3; design §4.6; KB S1.2, flags 3 to 5). The time comes in as an event: no spec here waits. */
class LiveSpec : FunSpec({
    val start = listOf(Effect.StartFeed(0))
    val next = FIRST_SCREEN[1].replace("13:02:07Z", "13:02:19Z")
    fun State.top() = drawn().lines.first()
    /** The seconds, up to [last], at which the feed of the office is started. */
    fun State.starts(last: Int): List<Int> = ((now / 1000).toInt() + 1..last).fold(this to emptyList<Int>()) { (state, starts), second ->
        state.at(second).let { it.state to if (it.effects == start) starts + second else starts }
    }.second

    test("the first tick starts every office's feed, and no later one while they run") {
        val offices = started(listOf("dsk", "mac"), Size(120, 13)).at(0)
        offices.effects shouldBe listOf(Effect.StartFeed(0), Effect.StartFeed(1))
        for (second in 1..30) withClue(second) { offices.state.at(second).effects shouldBe emptyList() }
    }

    test("no head for two of the office's beats is stale: at the tenth second, not before") {
        live().until(9).top() shouldBe HEARD
        live().until(10).top() shouldBe STALE
        // The last screen stays, and the feed runs: it is not started a second time.
        live().until(10).drawn().lines.drop(1) shouldBe live().drawn().lines.drop(1)
        live().until(10).starts(60) shouldBe emptyList()
    }

    test("every head begins the two beats anew, and nothing else does") {
        live().until(8).hears(0, listOf(next)).until(17).drawn().lines.first() shouldBe HEARD.replace("14:02:07", "14:02:19")
        live().until(8).hears(0, listOf(next)).until(18).drawn().lines.first() shouldBe STALE.replace("14:02:07", "14:02:19")
        live().until(8).hears(0, listOf(FIRST_SCREEN[2], "no frame")).until(10).top() shouldBe STALE
    }

    test("the next head clears it") {
        live().until(12).hears(0, listOf(next)).top() shouldBe HEARD.replace("14:02:07", "14:02:19")
        live().ends(255, "ssh: closed").until(5).hears(0, FIRST_SCREEN.take(1)).top() shouldBe STALE
        live().ends(255, "ssh: closed").until(5).hears(0, FIRST_SCREEN.take(2)).top() shouldBe HEARD
    }

    test("the beat is the office's; one this program cannot read is 5 seconds") {
        fun beating(beat: String) = live(FIRST_SCREEN.map { it.replace("\"beat\": \"5s\"", "\"beat\": \"$beat\"") })
        for ((beat, stale) in listOf("2s" to 4, "20s" to 40, "" to 10, "0s" to 10, "-3s" to 10, "soon" to 10, "5" to 10, "99999999999999999999s" to 10, "9223372036854775s" to 10)) withClue(beat) {
            beating(beat).until(stale - 1).top() shouldBe HEARD
            beating(beat).until(stale).top() shouldBe STALE
        }
        beating("2s").until(3).ends(0).starts(9) shouldBe listOf(5)
    }

    test("a feed that ended is stale at once, and is started again a beat later; one that ends each time, at every beat") {
        val ended = live().until(3).ends(4)
        ended.top() shouldBe STALE
        ended.starts(60) shouldBe listOf(8)
        // It ends in the second after each start.
        val starts = ArrayList<Int>()
        (4..40).fold(ended) { state, second ->
            val after = state.at(second)
            if (after.effects == start) { starts += second; after.state.ends(4) } else after.state
        }
        starts shouldBe listOf(8, 13, 18, 23, 28, 33, 38)
    }

    test("a feed started again begins with every view whole, and the cursor is on its row again by the row's key") {
        val on = live().presses(Key.Down, Key.Down, Key.Down)
        on.drawn().let { it.lines[it.cursor!!] } shouldBe "> KP/P5/S5.9 · re_review · 0:12 · coder-9 idle, reviewer-5 ready · 5.84 USD · #100"
        val fewer = """{"view": {"name": "inbox", "seq": 48300, "title": "inbox · 0", "empty": "nothing waits for Bora", "rows": []}}"""
        val again = on.ends(4).until(5).hears(0, FIRST_SCREEN.take(2) + fewer + FIRST_SCREEN.drop(3))
        again shows """
            $HEARD

            inbox · 0
              nothing waits for Bora

            holds · 1
              reviewer-5 stuck ← budget refusals spent · release: teamlead · 0:04

            stages · 1
            > KP/P5/S5.9 · re_review · 0:12 · coder-9 idle, reviewer-5 ready · 5.84 USD · #100


            <enter> open   <d> what kp prints   <:> kind   </> narrow   <?> keys
        """
    }

    test("an office never heard says why, and is tried again: no daemon, not reached, and any other end") {
        val silent = started(listOf("dsk"), Size(150, 5)).at(0).state
        silent.top() shouldBe "dsk has not been heard yet"
        silent.ends(4, "kp: no daemon answers at /run/user/1000/keporkak/kp.sock").top() shouldBe "dsk: no daemon answers — it is tried again"
        silent.ends(255, "ssh: connect to host dsk port 22: No route to host").top() shouldBe
            "dsk cannot be reached: ssh: connect to host dsk port 22: No route to host — it is tried again"
        silent.ends(255).top() shouldBe "dsk cannot be reached — it is tried again"
        silent.ends(1, "kp: the office serves 8 feeds").top() shouldBe "dsk: its feed ended with 1: kp: the office serves 8 feeds — it is tried again"
        silent.ends(0).top() shouldBe "dsk: its feed ended with 0 — it is tried again"
        silent.ends(255, "\u001b[2Jgone").top() shouldBe "dsk cannot be reached: \\u001b[2Jgone — it is tried again"
        silent.ends(4).starts(12) shouldBe listOf(5)
        // The reason stays while it is tried again, and goes with the first head.
        silent.ends(4).until(7).top() shouldBe "dsk: no daemon answers — it is tried again"
        silent.ends(4).until(7).hears(0, FIRST_SCREEN).copy(size = Size(120, 13)).top() shouldBe HEARD
    }

    test("a feed that says nothing for thirty seconds, of an office never heard: its kp may be too old; it is ended, and none is started again") {
        val silent = started(listOf("dsk"), Size(120, 5)).at(0).state
        silent.until(29).top() shouldBe "dsk has not been heard yet"
        silent.until(29).at(30).effects shouldBe listOf(Effect.End(0, listOf("feed")))
        silent.until(30).top() shouldBe MUTE
        // Nothing more is done for it, also when its end is still told.
        for (second in 31..90) withClue(second) { silent.until(second - 1).at(second).effects shouldBe emptyList() }
        silent.until(30).ends(255, "ssh: closed").let { it.top() shouldBe MUTE; it.starts(60) shouldBe emptyList() }
    }

    test("its hello in time, and it is not too old, whatever it does after it") {
        val greeted = started(listOf("dsk"), Size(120, 13)).at(0).state.until(29).hears(0, FIRST_SCREEN.take(1))
        greeted.until(60).top() shouldBe "dsk has not been heard yet"
        greeted.starts(60) shouldBe emptyList()
        greeted.until(60).hears(0, FIRST_SCREEN).top() shouldBe HEARD
    }

    test("an office that was heard since the start is never too old: started again and silent, it is stale") {
        val silent = live().ends(4).until(60)
        silent.top() shouldBe STALE
        silent.hears(0, FIRST_SCREEN).top() shouldBe HEARD
        val other = live(listOf("""{"hello": {"feed": 2, "office": "dsk"}}"""), Size(80, 5)).ends(4).until(60)
        other.top() shouldBe "dsk speaks feed 2; this kp-tui reads feed 1"
    }

    test("a connection that ssh still held and that is dead: silent for 25 seconds, ended with 255, and tried again") {
        val dead = started(listOf("dsk"), Size(120, 13)).at(0).state.until(25)
        dead.top() shouldBe "dsk has not been heard yet"
        val ended = dead.ends(255, "Timeout, server dsk not responding.")
        ended.top() shouldBe "dsk cannot be reached: Timeout, server dsk not responding. — it is tried again"
        ended.starts(60) shouldBe listOf(30)
        ended.until(31).hears(0, FIRST_SCREEN).top() shouldBe HEARD
    }

    test("the thirty seconds are those of one feed: an office that cannot be reached is tried again for as long as it takes") {
        // Every feed ends in the 29th second after its start, and the next one begins a beat later.
        val starts = ArrayList<Int>()
        val last = (1..90).fold(started(listOf("dsk"), Size(120, 5)).at(0).state) { state, second ->
            val next = state.at(second)
            if (next.effects == start) starts += second
            if (second % 34 == 29) next.state.ends(255, "ssh: timed out") else next.state
        }
        starts shouldBe listOf(34, 68)
        last.top() shouldBe "dsk cannot be reached: ssh: timed out — it is tried again"
        last.until(97).top() shouldBe "dsk cannot be reached: ssh: timed out — it is tried again"
        last.until(98).top() shouldBe MUTE
    }

    test("a sleep of the machine is no silence of the office: after it the thirty seconds begin anew") {
        val slept = started(listOf("dsk"), Size(120, 13)).at(0).state.until(28).at(3600).state
        slept.top() shouldBe "dsk has not been heard yet"
        slept.hears(0, FIRST_SCREEN).top() shouldBe HEARD
        slept.until(3629).top() shouldBe "dsk has not been heard yet"
        slept.until(3630).top() shouldBe MUTE
    }

    test("an office too old does not hold the others up, and has its line among them") {
        val two = started(listOf("mac.local", "dsk"), Size(180, 12)).at(0).state.hears(0, MAC_OF_TWO).until(29)
        two.at(30).effects shouldBe listOf(Effect.End(1, listOf("feed")))
        two.until(30).offices.map { it.mute } shouldBe listOf(false, true)
        two.until(30).drawn().lines.count { it.trimStart('>', ' ') == MUTE } shouldBe 2
        two.until(30).hears(0, listOf(MAC_OF_TWO[1])).until(32).offices[0].stale shouldBe false
    }

    test("this machine's office is called so until it has said its name") {
        for (word in listOf("", ".")) started(listOf(word), Size(80, 5)).let {
            it.top() shouldBe "this machine has not been heard yet"
            it.ends(4).top() shouldBe "this machine: no daemon answers — it is tried again"
        }
    }

    test("an office of another feed is started again too when its feed ends: it may have been brought up to date") {
        val other = live(listOf("""{"hello": {"feed": 2, "office": "dsk"}}"""), Size(80, 5))
        other.until(60).top() shouldBe "dsk speaks feed 2; this kp-tui reads feed 1"
        other.ends(4).starts(12) shouldBe listOf(5)
        other.ends(4).top() shouldBe "dsk speaks feed 2; this kp-tui reads feed 1"
        other.ends(4).until(5).hears(0, FIRST_SCREEN).copy(size = Size(120, 13)).top() shouldBe HEARD
    }

    test("one office's end is its own: the others stay as they are") {
        val two = started(listOf("mac.local", "dsk"), Size(180, 12)).at(0).state.hears(1, DSK_OF_TWO).hears(0, MAC_OF_TWO)
        val one = two.ends(255, "ssh: closed", office = 0)
        one.offices.map { it.stale } shouldBe listOf(true, false)
        one.drawn().lines.take(2) shouldBe listOf("all offices · as of 14:02:07", "stale — mac, last heard 14:02:07")
        one.at(5).effects shouldBe listOf(Effect.StartFeed(0))
    }
})
