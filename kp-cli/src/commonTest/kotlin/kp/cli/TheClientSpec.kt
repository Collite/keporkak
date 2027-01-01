package kp.cli

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith

/** A machine whose daemon answers with [chunks], cut where a test cuts them; or with no daemon, when [unconnected]. */
class FakeMachine(
    private val chunks: List<ByteArray>,
    private val unconnected: String? = null,
    private val readerGoneAfter: Int = Int.MAX_VALUE,
    override val target: String = "jvm",
    override val uid: Long = 1000,
    override val tty: Boolean = false,
    private val environment: Map<String, String> = mapOf("KP_SOCKET" to "/tmp/kp-test/kp.sock"),
    /** S5.7 T6: the files the machine holds, by path — what a stop and a start leave beside the socket. */
    private val files: Map<String, String> = emptyMap(),
    /** S5.7 T6: the exit of each command the client runs; a 0 from one with no daemon answering starts it — connects succeed after it. */
    private val exits: (List<String>) -> Int = { 127 },
    /** S5.7 T6: the names of the users, by uid. */
    private val users: Map<Long, String> = emptyMap(),
) : Machine {
    /** S5.7 T6: what the client ran, and how many times it paused. */
    val ran = ArrayList<List<String>>()
    var paused = 0
    private var started = false
    val sent = ArrayList<String>()
    val printed = StringBuilder()
    val errors = StringBuilder()
    var connectedTo: String? = null
    var closed = false
    private var outs = 0

    override fun environment(name: String): String? = environment[name]

    override fun cwd(): String = "/home/bora"

    override fun connect(path: String): Link {
        connectedTo = path
        unconnected?.takeIf { !started }?.let { throw Unconnected(it) }
        val remaining = ArrayDeque(chunks)
        return object : Link {
            override fun send(bytes: ByteArray): Boolean = sent.add(bytes.decodeToString())

            override fun receive(buffer: ByteArray): Int? {
                val chunk = remaining.removeFirstOrNull() ?: return null
                if (chunk.size > buffer.size) remaining.addFirst(chunk.copyOfRange(buffer.size, chunk.size))
                val count = minOf(chunk.size, buffer.size)
                chunk.copyInto(buffer, 0, 0, count)
                return count
            }

            override fun close() {
                closed = true
            }
        }
    }

    override fun out(bytes: ByteArray): Boolean {
        if (outs++ >= readerGoneAfter) return false
        printed.append(bytes.decodeToString())
        return true
    }

    override fun err(bytes: ByteArray) {
        errors.append(bytes.decodeToString())
    }

    override fun readFile(path: String): String? = files[path]

    override fun run(words: List<String>): Int = exits(words).also { ran += words; if (it == 0) started = true }

    override fun pause(millis: Long) {
        paused++
    }

    override fun userName(uid: Long): String? = users[uid]
}

fun lines(vararg lines: String): List<ByteArray> = listOf(lines.joinToString("") { "$it\n" }.encodeToByteArray())

/** The client (contracts.md §6; KP S5.15 T3, T4): what it prints of an answer's lines, and how it exits. */
class TheClientSpec : FunSpec({
    test("it sends one request line to the socket and prints each text until done, exiting with its code") {
        val machine = FakeMachine(lines("""{"text": "#5 · B"}""", """{"text": "   rolls: none"}""", """{"done": true, "code": 0}"""))
        client(listOf("approve", "5"), machine) shouldBe 0
        machine.connectedTo shouldBe "/tmp/kp-test/kp.sock"
        machine.sent shouldBe listOf("""{"v": 1, "cmd": "approve", "args": ["5"], "tty": false}""" + "\n")
        machine.printed.toString() shouldBe "#5 · B\n   rolls: none\n"
        machine.closed shouldBe true
    }

    test("done ends the answer with its code; a line after it is not read") {
        val machine = FakeMachine(lines("""{"text": "refused"}""", """{"done": true, "code": 3}""", """{"text": "never"}"""))
        client(listOf("approve", "5"), machine) shouldBe 3
        machine.printed.toString() shouldBe "refused\n"
    }

    test("done with no code is 0") {
        client(listOf("status"), FakeMachine(lines("""{"done": true}"""))) shouldBe 0
    }

    test("a done that is false does not end the answer") {
        val machine = FakeMachine(lines("""{"text": "a", "done": false}""", """{"done": true, "code": 1}"""))
        client(listOf("status"), machine) shouldBe 1
        machine.printed.toString() shouldBe "a\n"
    }

    test("S5.7 T10: a line of neither text nor done nor frame is an office newer than this kp — it says so with the line to type, and ends") {
        val machine = FakeMachine(lines("""{"text": "a"}""", """{"tick": 1}""", """{"text": "b"}""", """{"done": true, "code": 0}"""))
        client(listOf("status"), machine) shouldBe NO_DAEMON
        machine.printed.toString() shouldBe "a\n"
        machine.errors.toString() shouldBe "$OLDER\n"
        machine.closed shouldBe true
    }

    test("S5.7 T6: no daemon answering, a stop's mark beside the socket says since when the office is stopped, how and by whom") {
        val stopped = """{"at": "2027-01-01T10:00:00Z", "by": "the Admin", "how": "stop"}"""
        val machine = FakeMachine(emptyList(), unconnected = "Connection refused", files = mapOf("/tmp/kp-test/stopped.json" to stopped))
        client(listOf("inbox"), machine) shouldBe NO_DAEMON
        machine.errors.toString() shouldBe "kp: the office is stopped since 2027-01-01T10:00:00Z — stop by the Admin; sudo kp start starts it\n"
    }

    test("S5.7 T6: a daemon's own mark and no stop's is a daemon that ended on its own; neither is no office, in today's words") {
        val running = """{"at": "2027-01-01T09:00:00Z", "by": "panda", "how": "running", "detail": "pid 7"}"""
        val crashed = FakeMachine(emptyList(), unconnected = "Connection refused", files = mapOf("/tmp/kp-test/running.json" to running, "/tmp/kp-test/stopped.json" to "{not json"))
        client(listOf("inbox"), crashed) shouldBe NO_DAEMON
        crashed.errors.toString() shouldBe "kp: the office's daemon ended with no stop — it started at 2027-01-01T09:00:00Z and crashed or was killed; " +
            "journalctl --user -u keporkak.service says why, sudo kp start starts it\n"
        val none = FakeMachine(emptyList(), unconnected = "No such file or directory")
        client(listOf("inbox"), none) shouldBe NO_DAEMON
        none.errors.toString() shouldStartWith "kp: no daemon answers at /tmp/kp-test/kp.sock (No such file or directory)"
    }

    test("S5.7 T6: kp start with no daemon answering runs systemctl as the caller — under sudo for the user of SUDO_UID — and waits for the socket") {
        val stopped = """{"at": "2027-01-01T10:00:00Z", "by": "the Admin", "how": "restart"}"""
        val machine = FakeMachine(emptyList(), unconnected = "Connection refused", uid = 0, files = mapOf("/tmp/kp-test/stopped.json" to stopped),
            exits = { 0 }, users = mapOf(1000L to "bora"), environment = mapOf("KP_SOCKET" to "/tmp/kp-test/kp.sock", "SUDO_UID" to "1000"))
        client(listOf("start"), machine) shouldBe 0
        machine.ran shouldBe listOf(listOf("systemctl", "--user", "-M", "bora@", "start", "keporkak.service"))
        machine.printed.toString() shouldBe "starting the office: systemctl --user -M bora@ start keporkak.service\n" +
            "the office answers again — it was stopped since 2027-01-01T10:00:00Z (restart by the Admin); its start records it\n"
        machine.sent shouldBe emptyList()
    }

    test("S5.7 T6: kp start whose systemctl fails says so and ends 3; one whose daemon never answers ends 4 after its tries") {
        val failing = FakeMachine(emptyList(), unconnected = "Connection refused", exits = { 1 }, environment = mapOf("KP_SOCKET" to "/tmp/kp-test/kp.sock", "KP_UNIT" to "kp-rehearsal.service"))
        client(listOf("start"), failing) shouldBe NOT_STARTED
        failing.ran shouldBe listOf(listOf("systemctl", "--user", "start", "kp-rehearsal.service"))
        failing.errors.toString() shouldBe "kp: systemctl exited 1: the office is not started\n"
        val silent = object : Machine by FakeMachine(emptyList(), unconnected = "Connection refused") {
            override fun run(words: List<String>): Int = 0
        }
        client(listOf("start"), silent) shouldBe NO_DAEMON
    }

    test("the connection closed with no done: the message on standard error, and exit 4") {
        val machine = FakeMachine(lines("""{"text": "half an answer"}"""))
        client(listOf("status"), machine) shouldBe 4
        machine.printed.toString() shouldBe "half an answer\n"
        machine.errors.toString() shouldBe "kp: the daemon closed the connection without an answer\n"
    }

    test("a last line with no line end is read all the same") {
        val machine = FakeMachine(listOf("""{"text": "a"}""" + "\n" + """{"done": true, "code": 2}""").map { it.encodeToByteArray() })
        client(listOf("status"), machine) shouldBe 2
    }

    test("no daemon: one line on standard error naming the socket and the system's reason, and exit 4") {
        val machine = FakeMachine(emptyList(), unconnected = "No such file or directory")
        client(listOf("inbox"), machine) shouldBe 4
        machine.printed.toString() shouldBe ""
        machine.errors.toString() shouldBe "kp: no daemon answers at /tmp/kp-test/kp.sock (No such file or directory) — start it with " +
            "`just run`, or rehearse a walk with `just rehearse <walk>`\n"
    }

    test("a line cut anywhere, inside a character too, is printed once it is whole") {
        val whole = (lines("""{"text": "zwei · ü 🐋"}""", """{"done": true, "code": 0}""").single())
        val machine = FakeMachine(whole.indices.map { whole.copyOfRange(it, it + 1) })
        client(listOf("status"), machine) shouldBe 0
        machine.printed.toString() shouldBe "zwei · ü 🐋\n"
    }

    test("a line longer than a read is printed whole") {
        val long = "x".repeat(200_000)
        val machine = FakeMachine(lines("""{"text": "$long"}""", """{"done": true, "code": 0}"""))
        client(listOf("status"), machine) shouldBe 0
        machine.printed.toString() shouldBe "$long\n"
    }

    test("the reader went away: silence, and exit 0") {
        val machine = FakeMachine(lines("""{"text": "a"}""", """{"text": "b"}""", """{"done": true, "code": 1}"""), readerGoneAfter = 1)
        client(listOf("inbox"), machine) shouldBe 0
        machine.printed.toString() shouldBe "a\n"
        machine.errors.toString() shouldBe ""
    }

    test("a line that is no JSON object fails with exit 1, as scripts/kp does") {
        val machine = FakeMachine(lines("not json"))
        client(listOf("status"), machine) shouldBe 1
        machine.errors.toString() shouldStartWith "kp: the daemon sent a line that is no JSON"
    }

    test("--client prints kp-cli, its version and its target, and asks no daemon") {
        val machine = FakeMachine(emptyList(), target = "linuxX64")
        client(listOf("--client"), machine) shouldBe 0
        machine.printed.toString() shouldBe "kp-cli $VERSION linuxX64\n"
        machine.connectedTo shouldBe null
    }
})
