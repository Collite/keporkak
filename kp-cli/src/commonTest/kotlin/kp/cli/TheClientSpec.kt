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
) : Machine {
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
        unconnected?.let { throw Unconnected(it) }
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

    test("a line of neither text nor done nor frame is passed over") {
        val machine = FakeMachine(lines("""{"text": "a"}""", """{"tick": 1}""", """{"text": "b"}""", """{"done": true, "code": 0}"""))
        client(listOf("status"), machine) shouldBe 0
        machine.printed.toString() shouldBe "a\nb\n"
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
