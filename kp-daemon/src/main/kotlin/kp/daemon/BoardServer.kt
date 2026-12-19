package kp.daemon

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.cio.CIOApplicationEngine
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondText
import kotlinx.coroutines.runBlocking
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/**
 * The board served, and only that (KP/P4/S4.4 T7; contracts.md §13 "For S4.4", Amendment 117): on the office's `listen.board`,
 * loopback only — another address is refused at the start — GET and HEAD of a file of the board's [folder], each with the
 * board's content policy. Any other method, a path that leaves the folder by `..`, and one that reaches a file through a
 * link are refused. It writes nothing and decides nothing.
 */
class BoardServer private constructor(private val server: EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration>) : AutoCloseable {
    /** The address the listener is bound to. */
    val address: InetSocketAddress = runBlocking { server.engine.resolvedConnectors().first() }.let { InetSocketAddress(it.host, it.port) }

    override fun close() = server.stop(0, 0)

    companion object {
        /**
         * Starts the listener on [listen] (`host:port`; port 0 picks one) in front of [folder]. A host that is not a loopback
         * address is refused ([Refused]); a port that cannot be bound throws what the engine throws.
         */
        fun start(listen: String, folder: Path): BoardServer {
            val host = listen.substringBeforeLast(':', "")
            val port = listen.substringAfterLast(':').toIntOrNull() ?: throw Refused("listen.board '$listen' names no port")
            val loopback = host.isNotEmpty() && LITERAL.matches(host.removeSurrounding("[", "]")) &&
                runCatching { InetAddress.getByName(host.removeSurrounding("[", "]")).isLoopbackAddress }.getOrDefault(false)
            if (!loopback) throw Refused("listen.board '$listen' is not on the loopback address")
            val root = folder.toAbsolutePath().normalize()
            val server = embeddedServer(CIO, host = host, port = port) {
                install(createApplicationPlugin("kp-board") {
                    onCall { call -> serve(call, root) }
                })
            }
            return BoardServer(server.start(wait = false))
        }

        /** An address the board does not take: it names no port, or is not a loopback address. */
        class Refused(message: String) : RuntimeException(message)

        /** A literal address — IPv4 or IPv6 — never a name to resolve: the start asks no resolver. */
        private val LITERAL = Regex("^([0-9]{1,3}(\\.[0-9]{1,3}){3}|[0-9a-fA-F:]+)$")

        private suspend fun serve(call: io.ktor.server.application.ApplicationCall, root: Path) {
            call.response.header("Content-Security-Policy", kp.board.Html.POLICY)
            call.response.header("X-Content-Type-Options", "nosniff")
            call.response.header("Referrer-Policy", "no-referrer")
            call.response.header(HttpHeaders.CacheControl, "no-store")
            if (!InetAddress.getByName(call.request.local.remoteAddress).isLoopbackAddress) return call.refuse(HttpStatusCode.Forbidden, "only the loopback address is served")
            val method = call.request.local.method
            if (method != HttpMethod.Get && method != HttpMethod.Head) {
                call.response.header(HttpHeaders.Allow, "GET, HEAD")
                return call.refuse(HttpStatusCode.MethodNotAllowed, "the board is read: GET and HEAD only")
            }
            val file = file(root, call.request.local.uri) ?: return call.refuse(HttpStatusCode.NotFound, "no file of the board")
            val bytes = try {
                Files.readAllBytes(file)
            } catch (_: java.io.IOException) {
                return call.refuse(HttpStatusCode.NotFound, "no file of the board")
            }
            val type = if (file.fileName.toString().endsWith(".css")) ContentType.Text.CSS else ContentType.Text.Html
            if (method == HttpMethod.Head) {
                call.respond(object : OutgoingContent.NoContent() {
                    override val contentType = type.withParameter("charset", "utf-8")
                    override val contentLength = bytes.size.toLong()
                })
            } else {
                call.respondBytes(bytes, type.withParameter("charset", "utf-8"))
            }
        }

        /**
         * The file [uri] names under [root]: its path, query cut off, percent-decoded once; `/` is `index.html`. Null when a
         * part of it is `..` or `.`, holds a `\` or a NUL, or when the file is no regular file reached without a link.
         */
        internal fun file(root: Path, uri: String): Path? {
            val raw = uri.substringBefore('?').substringBefore('#')
            if (!raw.startsWith("/")) return null
            val decoded = runCatching { java.net.URLDecoder.decode(raw.replace("+", "%2B"), Charsets.UTF_8) }.getOrNull() ?: return null
            val parts = decoded.removePrefix("/").split('/').filter { it.isNotEmpty() }
            if (parts.any { it == ".." || it == "." || '\\' in it || '\u0000' in it }) return null
            val relative = parts.ifEmpty { listOf("index.html") }
            var at = root
            for (part in relative) {
                at = at.resolve(part)
                // A link anywhere on the way is refused: the board's folder holds none of its own.
                if (Files.isSymbolicLink(at)) return null
            }
            if (!at.normalize().startsWith(root) || !Files.isRegularFile(at, LinkOption.NOFOLLOW_LINKS)) return null
            return at
        }

        private suspend fun io.ktor.server.application.ApplicationCall.refuse(status: HttpStatusCode, why: String) =
            respondText("$why\n", ContentType.Text.Plain, status)
    }
}
