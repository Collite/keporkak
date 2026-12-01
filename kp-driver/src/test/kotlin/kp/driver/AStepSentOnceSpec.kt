package kp.driver

import com.sun.net.httpserver.HttpServer
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.JsonPrimitive
import kp.model.SeatId
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.exists

/**
 * S4.0 T7 — the fake agent's message sent once (KP/P3/S3.17's Found line, D-136): a step whose marker was made before its
 * call kept the marker and lost the message when its process ended on the way, and the fake coder never sent it again —
 * `GoingOnAfterAStopSpec` failed by chance at cuts 14 to 16. Seam: S2.1's fake agent behind the driver, its MCP server a
 * local one that answers as the spec says.
 */
class AStepSentOnceSpec : StringSpec({
    "an mcp step that is sent once makes its marker when its call is answered with the tool's result: a call not so answered is made again in the next turn, and none after" {
        val calls = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/mcp") { exchange ->
                exchange.use {
                    // The first call finds no seat API to answer it; the second is answered with the tool's result.
                    val (status, body) = if (calls.incrementAndGet() == 1) 503 to "" else
                        200 to """{"jsonrpc":"2.0","id":1,"result":{"content":[{"type":"text","text":"{\"status\":\"delivered\"}"}]}}"""
                    it.requestBody.readBytes()
                    it.sendResponseHeaders(status, if (body.isEmpty()) -1 else body.length.toLong())
                    if (body.isNotEmpty()) it.responseBody.use { out -> out.write(body.toByteArray()) }
                }
            }
            start()
        }
        try {
            Office().use { office ->
                val marker = office.root.resolve("review-request.sent")
                val step = """{"do": "mcp", "server": "messaging", "tool": "send", "sent": "$marker", "arguments": {"kind": "review-request", "subject": "review-request"}}"""
                val agent = office.agent("""{"turns": [[$step, {"do": "end"}], [$step, {"do": "end"}], [$step, {"do": "end"}]]}""")
                val driver = office.driver()
                driver.start(office.session("coder-1", agent, servers = listOf(McpServer("messaging", "http://127.0.0.1:${server.address.port}/mcp", carriesToken = true)))).ok()

                driver.prompt(SeatId("coder-1"), "send it").ok()
                marker.exists() shouldBe false
                driver.prompt(SeatId("coder-1"), "send it again").ok()
                marker.exists() shouldBe true
                driver.prompt(SeatId("coder-1"), "and once more").ok()

                calls.get() shouldBe 2
                agent.received("mcp").map { (it["status"] as JsonPrimitive).content } shouldBe listOf("503", "200")
            }
        } finally {
            server.stop(0)
        }
    }
})
