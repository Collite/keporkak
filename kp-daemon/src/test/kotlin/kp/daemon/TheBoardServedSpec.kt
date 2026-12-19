package kp.daemon

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import kp.daemon.carried.FixtureOffice
import kp.daemon.carried.Serviced
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * KP/P4/S4.4 T7 — served, and only that (contracts.md §13 "For S4.4", Amendment 117). The seam: the board's listener on a port
 * the system gives, in front of a folder of the spec's, asked with requests written byte by byte — no client mends a path
 * before it is sent — and the service started on S3.5's fixture office with its board's port taken.
 */
class TheBoardServedSpec : StringSpec({
    "GET and HEAD of a file of the board's folder, each with the content policy that allows no script, form or outside address" {
        served { address, _ ->
            val get = ask(address, "GET / HTTP/1.1")
            get.status shouldBe 200
            get.header("content-security-policy") shouldBe kp.board.Html.POLICY
            get.header("content-type") shouldStartWith "text/html"
            get.body shouldContain "the index"
            ask(address, "GET /messages/one.html HTTP/1.1").body shouldContain "a message"
            val head = ask(address, "HEAD /index.html HTTP/1.1")
            head.status shouldBe 200
            head.header("content-length") shouldBe "${"<html>the index</html>".length}"
            head.body shouldBe ""
        }
    }

    "another method is refused, and so is a path that leaves the folder by .. or a link" {
        served { address, folder ->
            listOf("POST", "PUT", "DELETE", "OPTIONS", "PATCH").forEach { method -> ask(address, "$method /index.html HTTP/1.1").status shouldBe 405 }
            ask(address, "GET /../secret.txt HTTP/1.1").status shouldBe 404
            ask(address, "GET /messages/../../secret.txt HTTP/1.1").status shouldBe 404
            ask(address, "GET /%2e%2e/secret.txt HTTP/1.1").status shouldBe 404
            ask(address, "GET /messages/%2E%2E%2F..%2Fsecret.txt HTTP/1.1").status shouldBe 404
            ask(address, "GET /..%5csecret.txt HTTP/1.1").status shouldBe 404
            // A link in the folder — to a file outside it, and to a folder outside it — is no file of the board.
            Files.createSymbolicLink(folder.resolve("linked.html"), folder.resolveSibling("secret.txt"))
            Files.createSymbolicLink(folder.resolve("out"), folder.parent)
            ask(address, "GET /linked.html HTTP/1.1").status shouldBe 404
            ask(address, "GET /out/secret.txt HTTP/1.1").status shouldBe 404
            ask(address, "GET /out/board/index.html HTTP/1.1").status shouldBe 404
            ask(address, "GET /nothing.html HTTP/1.1").status shouldBe 404
        }
    }

    "an address that is not loopback is refused at the start" {
        val folder = Files.createTempDirectory(checkout.resolve("build").createDirectories(), "served-")
        listOf("0.0.0.0:0", "10.1.2.3:0", "localhost:0", "example.org:0", ":0", "127.0.0.1").forEach { listen ->
            shouldThrow<BoardServer.Companion.Refused> { BoardServer.start(listen, folder) }
        }
    }

    "a board whose port is taken: the service starts, says one line, serves no board, and kp status says so" {
        val office = FixtureOffice(standing = true)
        // The fixture's board port, taken before the service starts.
        ServerSocket(office.ports[1], 50, InetAddress.getLoopbackAddress()).use { taken ->
            Serviced(office).use { serviced ->
                serviced.start()
                val status = serviced.kp("status")
                status.code shouldBe 0
                status.text.lines().single { it.startsWith("board: ") } shouldStartWith "board: not served — 127.0.0.1:${taken.localPort}: "
                serviced.said.count { it.startsWith("board: not served") } shouldBe 1
                serviced.said.any { it.startsWith("start: up in ") } shouldBe true
            }
        }
    }

    "a spec's launched daemon serves its board on a port the system gives, never the pool's listen.board — the office's own" {
        // B1 of review-073. The pool's port for the launched office, held here for the case: by this spec, or else by whoever
        // holds it already (the installed daemon's board) — either way not the spec daemon's to take.
        val pooled = Regex("""^  panda:\n(?:    .*\n)*?    listen: \{[^}]*board: "127\.0\.0\.1:(\d+)"""", RegexOption.MULTILINE)
            .find(checkout.resolve("pool/offices.yaml").readText())!!.groupValues[1].toInt()
        val held = runCatching { ServerSocket(pooled, 50, InetAddress.getLoopbackAddress()) }.getOrNull()
        try {
            val socket = Files.createTempDirectory("kp-").resolve("kp.sock")
            val daemon = Launched(Files.createTempDirectory(checkout.resolve("build").createDirectories(), "service-"), socket)
            try {
                daemon.awaitLine("started: office panda")
                val line = kp(socket, "status").text.lines().single { it.startsWith("board: ") }
                line shouldStartWith "board: served on 127.0.0.1:"
                line.removePrefix("board: served on 127.0.0.1:").substringBefore(',').toInt() shouldNotBe pooled
            } finally {
                daemon.process.toHandle().destroy()
                daemon.ended()
            }
        } finally {
            held?.close()
        }
    }
})

/** The listener on a port the system gives, in front of a folder holding two pages; outside it, a file it must never serve. */
private fun served(check: (java.net.InetSocketAddress, Path) -> Unit) {
    val base = Files.createTempDirectory(checkout.resolve("build").createDirectories(), "served-")
    base.resolve("secret.txt").writeText("the secret outside the board")
    val folder = base.resolve("board").createDirectories()
    folder.resolve("index.html").writeText("<html>the index</html>")
    folder.resolve("messages").createDirectories().resolve("one.html").writeText("<html>a message</html>")
    BoardServer.start("127.0.0.1:0", folder).use { server -> check(server.address, folder) }
}

private class Answered(val status: Int, val headers: Map<String, String>, val body: String) {
    fun header(name: String): String? = headers[name]
}

/** [line] sent as it is — no client normalizes its path — with a Host and Connection: close; the answer read whole. */
private fun ask(address: java.net.InetSocketAddress, line: String): Answered = Socket(address.address, address.port).use { socket ->
    socket.soTimeout = 60_000
    socket.getOutputStream().apply { write("$line\r\nHost: 127.0.0.1\r\nConnection: close\r\nContent-Length: 0\r\n\r\n".toByteArray()); flush() }
    val text = String(socket.getInputStream().readAllBytes())
    val head = text.substringBefore("\r\n\r\n").split("\r\n")
    Answered(head.first().split(' ')[1].toInt(), head.drop(1).associate { it.substringBefore(':').lowercase() to it.substringAfter(':').trim() }, text.substringAfter("\r\n\r\n", ""))
}
