package kp.driver.fake

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.system.exitProcess

/**
 * The scripted fake agent of the driver's specs (S2.1 T1): a real child process that speaks ACP — JSON-RPC, one JSON
 * object per line — over its stdin and stdout, shaped like the Claude adapter the spike recorded (design/06, answers
 * 1 and 3–7), and follows the script a spec gives it. It shares no code with the driver.
 *
 * It appends what it received to the script's `record` file as JSON lines. A secret never goes there: header values
 * and the token variable are written as SHA-256 only.
 *
 * The script (JSON): `record` · `turns` — one list of steps per prompt · optional `loaded_turns` — those of a process
 * whose session was loaded, a re-seated one (S2.5), in place of `turns` · optional `mode`, `model`, `effort` (what a
 * session starts on), `modes`, `models`, `efforts` (what it offers), `w1` (send `auth.status` as `{}`, default true),
 * `onEof` (`exit`, `linger` or `orphan`), `loadable` (default true), `resolve` (a model value → the offered value it
 * is read back as, before the adapter's own rule — see [resolveModel]), `probe` (S2.4: before anything else, call the
 * daemon's stop hook with the session token the process was given, and record the answer's status). Steps: `say`,
 * `tool`, `tool_update`, `ask` (each tool step with an optional `name`, sent as the adapter sends the tool's name),
 * `usage`, `run`, `shell`, `hold`, `hangup`, `leave`, `leak`, `recall`, `mcp`, `end` — see [perform]; any of them `once`,
 * `if_prompt` or `if_file`, and an `mcp` step `sent`. Steps after `end` are sent after the
 * turn's answer. The prompt `/compact` is answered as the pinned adapter answers it (S2.4's probe): the context it
 * reports drops to a fifth.
 */
fun main(args: Array<String>) {
    FakeAgent(Json.parseToJsonElement(File(args[0]).readText()).jsonObject).run()
}

private class FakeAgent(private val script: JsonObject) {
    private val record = File(script.string("record")!!)
    private val pending = ConcurrentHashMap<Int, CompletableFuture<JsonObject>>()
    private val requestIds = AtomicInteger(9000)
    private val turns = Executors.newSingleThreadExecutor()
    private var session: String? = null
    private var mode = script.string("mode") ?: "auto"
    private var model = script.string("model") ?: "default"
    private var effort = script.string("effort") ?: "default"
    private var prompts = 0
    @Volatile private var loaded = false
    @Volatile private var used: Long? = null
    @Volatile private var size: Long? = null
    @Volatile private var cancelled = false
    /** The text of the prompt whose turn is played: what a step's `if_prompt` reads. */
    @Volatile private var prompted = ""
    @Volatile private var child: Process? = null
    @Volatile private var headers: List<String> = emptyList()
    @Volatile private var servers: JsonArray = JsonArray(emptyList())

    private val modes = script.strings("modes") ?: listOf("default", "acceptEdits", "plan", "auto", "bypassPermissions")
    private val models = script.strings("models") ?: listOf("default", "sonnet", "fable", "opus", "haiku")
    private val efforts = listOf("default") + (script.strings("efforts") ?: listOf("low", "medium", "high"))
    private val configHome = System.getenv("CLAUDE_CONFIG_DIR")?.let(::File)

    fun run() {
        note(
            "start",
            "pid" to JsonPrimitive(ProcessHandle.current().pid()),
            "cwd" to JsonPrimitive(File("").absolutePath),
            "env" to JsonArray(System.getenv().keys.sorted().map(::JsonPrimitive)),
            "CLAUDE_CONFIG_DIR" to (System.getenv("CLAUDE_CONFIG_DIR")?.let(::JsonPrimitive) ?: JsonNull),
            "CLAUDE_CODE_OAUTH_TOKEN_sha256" to (System.getenv("CLAUDE_CODE_OAUTH_TOKEN")?.let { JsonPrimitive(sha256(it)) } ?: JsonNull),
            "KP_HOOK_URL" to (System.getenv("KP_HOOK_URL")?.let(::JsonPrimitive) ?: JsonNull),
            "KP_SESSION_TOKEN_sha256" to (System.getenv("KP_SESSION_TOKEN")?.let { JsonPrimitive(sha256(it)) } ?: JsonNull),
        )
        if (script.boolean("probe") == true) probe()
        val input = System.`in`.bufferedReader()
        while (true) {
            val line = input.readLine() ?: break
            if (line.isNotBlank()) handle(Json.parseToJsonElement(line).jsonObject)
        }
        note("eof")
        if (script.string("onEof") == "linger") Thread.sleep(Long.MAX_VALUE)
        // `orphan`: leave on EOF without ending the running command.
        if (script.string("onEof") != "orphan") child?.destroyForcibly()
        exitProcess(0)
    }

    private fun handle(message: JsonObject) {
        val method = message.string("method")
        val id = message["id"]
        val params = message["params"]?.jsonObject ?: JsonObject(emptyMap())
        when {
            method == null && id != null -> pending.remove(id.jsonPrimitive.content.toInt())?.complete(message)
            method == "session/cancel" -> {
                note("cancel")
                cancelled = true
                child?.destroyForcibly()
            }
            id == null -> note("notification", "method" to JsonPrimitive(method))
            method == "initialize" -> {
                note("initialize", "params" to params)
                answer(id, initializeResult())
            }
            method == "session/new" -> {
                headers = headerValues(params.getValue("mcpServers"))
                servers = params.getValue("mcpServers").jsonArray
                note("session/new", "cwd" to params.getValue("cwd"), "mcpServers" to hidden(params.getValue("mcpServers")))
                session = UUID.randomUUID().toString()
                historyFile(session!!)?.apply { parentFile.mkdirs(); createNewFile() }
                answer(id, sessionState(withId = true))
            }
            method == "session/load" -> load(id, params)
            method == "session/set_mode" -> {
                mode = params.string("modeId")!!
                note("session/set_mode", "modeId" to JsonPrimitive(mode))
                answer(id, JsonObject(emptyMap()))
            }
            method == "session/set_config_option" -> setOption(id, params)
            method == "session/prompt" -> prompt(id, params)
            else -> fail(id, -32601, "Method not found: $method")
        }
    }

    private fun initializeResult() = buildJsonObject {
        put("protocolVersion", 1)
        put("agentCapabilities", buildJsonObject {
            put("loadSession", true)
            put("promptCapabilities", buildJsonObject { put("image", true); put("embeddedContext", true) })
            put("mcpCapabilities", buildJsonObject { put("http", true); put("sse", true) })
            // The spike's W1: the adapter sends `{}` where the SDK types a Boolean.
            if (script.boolean("w1") != false) put("auth", buildJsonObject { put("status", JsonObject(emptyMap())) })
        })
        put("authMethods", JsonArray(emptyList()))
        put("agentInfo", buildJsonObject { put("name", "fake-agent"); put("version", "0.0.0") })
    }

    private fun sessionState(withId: Boolean) = buildJsonObject {
        if (withId) put("sessionId", session)
        put("modes", buildJsonObject {
            put("currentModeId", mode)
            put("availableModes", JsonArray(modes.map { buildJsonObject { put("id", it); put("name", it) } }))
        })
        put("configOptions", configOptions())
    }

    private fun configOptions() = JsonArray(listOf(
        select("mode", "Mode", "mode", mode, modes),
        select("model", "Model", "model", model, models),
        select("effort", "Effort", "thought_level", effort, efforts),
    ))

    private fun select(id: String, name: String, category: String, current: String, values: List<String>) = buildJsonObject {
        put("id", id); put("name", name); put("category", category); put("type", "select"); put("currentValue", current)
        put("options", JsonArray(values.map { buildJsonObject { put("value", it); put("name", it) } }))
    }

    private fun setOption(id: JsonElement, params: JsonObject) {
        val option = params.string("configId")!!
        val value = params.string("value")!!
        note("session/set_config_option", "configId" to JsonPrimitive(option), "value" to JsonPrimitive(value))
        val offered = when (option) { "mode" -> modes; "model" -> models; "effort" -> efforts; else -> emptyList() }
        val accepted = (if (option == "model") resolveModel(value) else value.takeIf { it in offered })
            ?: return fail(id, -32602, "Invalid value for config option $option: $value")
        when (option) { "mode" -> mode = accepted; "model" -> model = accepted; "effort" -> effort = accepted }
        answer(id, buildJsonObject { put("configOptions", configOptions()) })
    }

    /**
     * A model value as the Claude adapter resolves one (S2.1 SC-10): the script's `resolve` entry for it, if any;
     * otherwise an offered value is itself, and another — a full id such as `claude-haiku-5-5` — is the offered value
     * other than `default` that is one of its words; anything else is not accepted.
     */
    private fun resolveModel(value: String): String? = (script["resolve"] as? JsonObject)?.string(value)
        ?: value.takeIf { it in models }
        ?: models.firstOrNull { it != "default" && it in value.split('-') }

    /** A loaded session replays its history and starts again on the script's mode, model and effort (spike `06` Q6). */
    private fun load(id: JsonElement, params: JsonObject) {
        headers = headerValues(params.getValue("mcpServers"))
        servers = params.getValue("mcpServers").jsonArray
        val wanted = params.string("sessionId")!!
        note("session/load", "sessionId" to JsonPrimitive(wanted), "cwd" to params.getValue("cwd"), "mcpServers" to hidden(params.getValue("mcpServers")))
        val history = historyFile(wanted)
        if (script.boolean("loadable") == false || history == null || !history.exists()) return fail(id, -32002, "Resource not found: session $wanted")
        // Holds the load until the file `load_hold` exists (S4.13): a session that takes its time to come up, as a real agent's does.
        script.string("load_hold")?.let { path ->
            val until = File(path)
            note("load_hold", "until" to JsonPrimitive(until.path))
            while (!until.exists()) Thread.sleep(25)
        }
        session = wanted
        loaded = true
        history.readLines().filter { it.isNotBlank() }.forEach { send(update(Json.parseToJsonElement(it).jsonObject)) }
        answer(id, sessionState(withId = false))
    }

    private fun prompt(id: JsonElement, params: JsonObject) {
        val text = params.getValue("prompt").jsonArray.joinToString("") { it.jsonObject.string("text") ?: "" }
        note("session/prompt", "text" to JsonPrimitive(text))
        prompted = text
        remember(buildJsonObject { put("sessionUpdate", "user_message_chunk"); put("content", text(text)) })
        if (text == "/compact") return compact(id)
        val played = (if (loaded) script["loaded_turns"] else null) ?: script["turns"]
        val steps = played?.jsonArray?.getOrNull(prompts++)?.jsonArray ?: JsonArray(emptyList())
        cancelled = false
        // Steps after `end` are sent after the turn's answer: updates between turns.
        val endAt = steps.indexOfFirst { it.jsonObject.string("do") == "end" }
        val during = if (endAt < 0) steps else JsonArray(steps.take(endAt + 1))
        val after = if (endAt < 0) emptyList() else steps.drop(endAt + 1)
        turns.submit {
            answer(id, runTurn(during))
            after.forEach { perform(it.jsonObject) }
        }
    }

    private fun runTurn(steps: JsonArray): JsonObject {
        for (step in steps.map { it.jsonObject }) {
            if (cancelled) return stop("cancelled")
            val end = perform(step)
            if (end != null) return end
        }
        return if (cancelled) stop("cancelled") else stop("end_turn")
    }

    /**
     * One step of a turn; returns the prompt's result when the step ends the turn. A step with `once` (a file's path) is
     * performed by the first of the seat's processes to reach it, and passed by every later one — a re-seated process
     * among them (S2.9). A step with `if_prompt` is performed only in a turn whose prompt holds that text, and one with
     * `if_file` only while that file exists (S3.5): what a seat does depends on what it was told, not on its turn's number.
     * An `mcp` step with `sent` (a file's path) is passed while that file exists, and the file is made once the call is
     * answered with the tool's result — the message sent, whatever the mailroom said of it (S4.0 T7): a process ended, or a
     * server that does not answer, while its message is on its way leaves no file, and the seat sends it again.
     */
    private fun perform(step: JsonObject): JsonObject? {
        step.string("if_prompt")?.let { text -> if (text !in prompted) return null }
        step.string("if_file")?.let { path -> if (!File(path).exists()) return null }
        step.string("once")?.let { marker -> if (!File(marker).createNewFile()) return null }
        step.string("sent")?.let { marker -> if (File(marker).exists()) return null }
        when (step.string("do")) {
            "say" -> emit(buildJsonObject { put("sessionUpdate", "agent_message_chunk"); put("content", text(step.string("text")!!)) })
            "tool" -> emit(buildJsonObject {
                put("sessionUpdate", "tool_call"); put("toolCallId", step.string("id")); put("title", step.string("title"))
                put("kind", step.string("kind") ?: "execute"); put("status", "pending"); put("rawInput", step["input"] ?: JsonNull)
                // The tool's name, where the adapter puts it beside the protocol's fields (S2.2 probe).
                step.string("name")?.let { name -> put("name", name); put("_meta", buildJsonObject { put("claudeCode", buildJsonObject { put("toolName", name) }) }) }
            })
            // A tool's result, when the step gives one (S2.5): `text` as its content — each `${'$'}{NAME}` in it that variable of the
            // process's environment (S3.6) — `raw` as its raw output.
            "tool_update" -> emit(buildJsonObject {
                put("sessionUpdate", "tool_call_update"); put("toolCallId", step.string("id")); put("status", step.string("status"))
                step.string("text")?.let { said -> put("content", JsonArray(listOf(buildJsonObject { put("type", "content"); put("content", text(VARIABLE.replace(said) { System.getenv(it.groupValues[1]).orEmpty() })) }))) }
                step["raw"]?.let { put("rawOutput", it) }
            })
            // `rate_limit`: the vendor's words on the subscription, where the pinned adapter puts them (S3.13): `_meta["_claude/rateLimit"]`.
            // `cost` and `origin` (S4.11 T5): what the pinned adapter (0.106.0) sends at the result of a model turn Claude Code started
            // with no prompt open — a task's notification — and nothing else of it: the session's cost so far in USD, and the turn's
            // origin under `_meta["_claude/origin"]`. No token is in it.
            "usage" -> emit(buildJsonObject {
                used = step.long("used"); size = step.long("size")
                put("sessionUpdate", "usage_update"); put("used", step.long("used")); put("size", step.long("size"))
                step["cost"]?.let { amount -> put("cost", buildJsonObject { put("amount", amount); put("currency", "USD") }) }
                val meta = listOfNotNull(step["rate_limit"]?.let { "_claude/rateLimit" to it }, step.string("origin")?.let { "_claude/origin" to buildJsonObject { put("kind", it) } })
                if (meta.isNotEmpty()) put("_meta", JsonObject(meta.toMap()))
            })
            // Holds the turn in flight until the file `until` exists, or the turn is cancelled (S2.4: a busy seat).
            "hold" -> {
                val until = File(step.string("until")!!)
                note("hold", "until" to JsonPrimitive(until.path))
                while (!until.exists() && !cancelled) Thread.sleep(25)
            }
            "ask" -> ask(step)
            // An agent that repeats its secrets: the token in its environment and the headers it was given.
            "leak" -> emit(buildJsonObject {
                put("sessionUpdate", "agent_message_chunk")
                put("content", text("my token is ${System.getenv("CLAUDE_CODE_OAUTH_TOKEN")} and my headers are ${headers.joinToString(" ")}" +
                    " and my hook is ${System.getenv("KP_HOOK_URL")} with ${System.getenv("KP_SESSION_TOKEN")}"))
            })
            // Closes stdout and stays: the protocol closes while the process lives.
            "hangup" -> {
                System.out.close()
                Thread.sleep(Long.MAX_VALUE)
            }
            // Ends its process while a child it leaves behind holds its stdout for `seconds`: the process is gone before the
            // protocol closes (S2.9).
            "leave" -> {
                val holder = ProcessBuilder("sleep", step.long("seconds").toString()).redirectOutput(ProcessBuilder.Redirect.INHERIT).start()
                note("child", "pid" to JsonPrimitive(holder.pid()))
                exitProcess(0)
            }
            "run" -> runCommand(step)
            "shell" -> shell(step)
            "mcp" -> if (mcp(step)) step.string("sent")?.let { File(it).createNewFile() }
            "recall" -> {
                val first = historyFile(session!!)!!.readLines().map { Json.parseToJsonElement(it).jsonObject }
                    .first { it.string("sessionUpdate") == "user_message_chunk" }.getValue("content").jsonObject.string("text")
                emit(buildJsonObject { put("sessionUpdate", "agent_message_chunk"); put("content", text("you first said: $first")) })
            }
            "end" -> return if (cancelled) stop("cancelled") else stop(step.string("stopReason") ?: "end_turn", step["usage"]?.jsonObject)
            else -> error("unknown step $step")
        }
        return null
    }

    /**
     * The stop hook's call as a seat's hook makes it (contracts.md §11), before the agent answers anything: the status of
     * `POST $KP_HOOK_URL/hook/stop` with the process's session token — 200 when the token was live before the process.
     */
    private fun probe() {
        val url = System.getenv("KP_HOOK_URL")
        val token = System.getenv("KP_SESSION_TOKEN")
        val status = if (url == null || token == null) -1 else runCatching {
            val request = java.net.http.HttpRequest.newBuilder(java.net.URI.create("$url/hook/stop"))
                .header("Authorization", "Bearer $token").header("Content-Type", "application/json")
                .POST(java.net.http.HttpRequest.BodyPublishers.ofString("""{"stop_hook_active": false}""")).build()
            java.net.http.HttpClient.newHttpClient().send(request, java.net.http.HttpResponse.BodyHandlers.discarding()).statusCode()
        }.getOrDefault(-2)
        note("probe", "status" to JsonPrimitive(status))
    }

    /** `/compact`, as the pinned adapter does it: a turn with the compact tool call, the context reported smaller, `end_turn`. */
    private fun compact(id: JsonElement) {
        turns.submit {
            emit(buildJsonObject { put("sessionUpdate", "tool_call"); put("toolCallId", "compact-$prompts"); put("title", "Compact conversation"); put("kind", "think"); put("status", "in_progress") })
            emit(buildJsonObject { put("sessionUpdate", "tool_call_update"); put("toolCallId", "compact-$prompts"); put("status", "completed") })
            emit(buildJsonObject { put("sessionUpdate", "usage_update"); put("used", (used ?: 0L) / 5); put("size", size ?: 1_000_000L) })
            answer(id, stop("end_turn"))
        }
    }

    /** A permission request with the options the step names, by kind; the answer is recorded as it came. */
    private fun ask(step: JsonObject) {
        val toolCallId = step.string("id")!!
        val options = step.strings("options")!!.map { kind -> buildJsonObject { put("optionId", "opt-$kind"); put("name", kind); put("kind", kind) } }
        val requestId = requestIds.incrementAndGet()
        val reply = CompletableFuture<JsonObject>().also { pending[requestId] = it }
        send(buildJsonObject {
            put("jsonrpc", "2.0"); put("id", requestId); put("method", "session/request_permission")
            put("params", buildJsonObject {
                put("sessionId", session)
                put("toolCall", buildJsonObject {
                    put("toolCallId", toolCallId); put("title", step.string("title")); put("kind", step.string("kind") ?: "execute")
                    put("status", "pending"); put("rawInput", step["input"] ?: JsonNull)
                    step.string("name")?.let { put("name", it) }
                })
                put("options", JsonArray(options))
            })
        })
        val outcome = reply.get().getValue("result").jsonObject.getValue("outcome").jsonObject
        val chosen = outcome.string("optionId")
        note("permission", "toolCallId" to JsonPrimitive(toolCallId), "outcome" to JsonPrimitive(outcome.string("outcome")),
            "kind" to (options.firstOrNull { it.string("optionId") == chosen }?.getValue("kind") ?: JsonNull))
        val allowed = chosen != null && chosen.startsWith("opt-allow")
        emit(buildJsonObject { put("sessionUpdate", "tool_call_update"); put("toolCallId", toolCallId); put("status", if (allowed) "completed" else "failed") })
    }

    /**
     * A seat tool called as a seat calls it (S2.5): `tools/call` of `tool` with `arguments` posted to the MCP server named
     * `server` (default `messaging`) the session was given, with the headers it was given — each `${'$'}{NAME}` in a string
     * of the arguments replaced by that variable of the process's environment. The call and its result go out as a tool
     * call and its update, as the adapter reports an MCP tool's; the record notes the tool and the result's text. True when
     * the server answered with the tool's result; a call it did not answer so — no connection, an HTTP error — has failed.
     */
    private fun mcp(step: JsonObject): Boolean {
        val name = step.string("server") ?: "messaging"
        val server = servers.map { it.jsonObject }.firstOrNull { it.string("name") == name } ?: error("no MCP server named $name was given")
        val tool = step.string("tool")!!
        val callId = step.string("id") ?: "mcp-${requestIds.incrementAndGet()}"
        val given = step["arguments"] ?: JsonObject(emptyMap())
        emit(buildJsonObject {
            put("sessionUpdate", "tool_call"); put("toolCallId", callId); put("title", "mcp__${name}__$tool"); put("kind", "other")
            put("status", "pending"); put("rawInput", given); put("name", "mcp__${name}__$tool")
        })
        val body = buildJsonObject {
            put("jsonrpc", "2.0"); put("id", 1); put("method", "tools/call")
            put("params", buildJsonObject { put("name", tool); put("arguments", expanded(given)) })
        }
        val request = java.net.http.HttpRequest.newBuilder(java.net.URI.create(server.string("url")!!))
            .header("Content-Type", "application/json").header("Accept", "application/json, text/event-stream")
            .apply { (server["headers"]?.jsonArray ?: JsonArray(emptyList())).forEach { header(it.jsonObject.string("name")!!, it.jsonObject.string("value")!!) } }
            .POST(java.net.http.HttpRequest.BodyPublishers.ofString(body.toString())).build()
        val answered = runCatching { java.net.http.HttpClient.newHttpClient().send(request, java.net.http.HttpResponse.BodyHandlers.ofString()) }
        // Streamable HTTP answers with JSON, or with an event stream whose data line is the JSON.
        val payload = answered.getOrNull()?.body()?.let { body -> body.lines().firstOrNull { it.startsWith("data:") }?.removePrefix("data:")?.trim() ?: body }.orEmpty()
        val result = runCatching { Json.parseToJsonElement(payload).jsonObject["result"]?.jsonObject }.getOrNull()
        val said = result?.get("content")?.jsonArray?.joinToString(" ") { it.jsonObject.string("text") ?: "" }
            ?: answered.fold({ "HTTP ${it.statusCode()}: $payload" }, { "no answer: ${it.message ?: it.javaClass.simpleName}" })
        val failed = result == null || result.boolean("isError") == true
        note("mcp", "tool" to JsonPrimitive(tool), "status" to JsonPrimitive(answered.getOrNull()?.statusCode() ?: 0), "result" to JsonPrimitive(said))
        emit(buildJsonObject {
            put("sessionUpdate", "tool_call_update"); put("toolCallId", callId); put("status", if (failed) "failed" else "completed")
            put("content", JsonArray(listOf(buildJsonObject { put("type", "content"); put("content", text(said)) })))
        })
        return result != null
    }

    /** [value] with each `${'$'}{NAME}` in its strings replaced by that variable of the environment (empty when unset). */
    private fun expanded(value: JsonElement): JsonElement = when (value) {
        is JsonObject -> JsonObject(value.mapValues { expanded(it.value) })
        is JsonArray -> JsonArray(value.map(::expanded))
        is JsonPrimitive -> if (value.isString) JsonPrimitive(VARIABLE.replace(value.content) { System.getenv(it.groupValues[1]).orEmpty() }) else value
        else -> value
    }

    /**
     * A command run as a seat's shell tool runs it (S3.7): `/bin/sh -c <command>` in the process's own environment and
     * working directory, its standard input closed; its output — standard output, then standard error — goes out as the
     * tool's result, as the adapter reports a tool's. The record notes its exit code only, never what it printed.
     * S4.0: the command reads the prompt of its turn in `FAKE_PROMPT` — what a seat that answers its mail reads it by.
     */
    private fun shell(step: JsonObject) {
        val callId = step.string("id") ?: "shell-${requestIds.incrementAndGet()}"
        val command = step.string("command")!!
        emit(buildJsonObject {
            put("sessionUpdate", "tool_call"); put("toolCallId", callId); put("title", "Bash"); put("kind", "execute")
            put("status", "pending"); put("rawInput", buildJsonObject { put("command", command) }); put("name", "Bash")
        })
        val process = ProcessBuilder("/bin/sh", "-c", command).redirectInput(ProcessBuilder.Redirect.from(File("/dev/null")))
            .apply { environment()["FAKE_PROMPT"] = prompted }.start()
        val err = CompletableFuture.supplyAsync { process.errorStream.bufferedReader().readText() }
        val out = process.inputStream.bufferedReader().readText()
        val exit = process.waitFor()
        note("shell", "id" to JsonPrimitive(callId), "exit" to JsonPrimitive(exit))
        emit(buildJsonObject {
            put("sessionUpdate", "tool_call_update"); put("toolCallId", callId); put("status", if (exit == 0) "completed" else "failed")
            put("content", JsonArray(listOf(buildJsonObject { put("type", "content"); put("content", text(out + err.get())) })))
        })
    }

    /** A command that runs until it ends or the turn is cancelled; its pid is recorded. */
    private fun runCommand(step: JsonObject) {
        val process = ProcessBuilder("sleep", step.long("seconds").toString()).start()
        child = process
        note("child", "pid" to JsonPrimitive(process.pid()))
        process.waitFor()
    }

    /** The turn's answer; its usage, when the step gives one: `input`, `output`, `total`, and `cache_read`, `cache_write`, `thought` when given (S3.6). */
    private fun stop(reason: String, usage: JsonObject? = null) = buildJsonObject {
        put("stopReason", reason)
        if (usage != null) put("usage", buildJsonObject {
            put("inputTokens", usage.long("input")); put("outputTokens", usage.long("output")); put("totalTokens", usage.long("total"))
            usage["cache_read"]?.let { put("cachedReadTokens", usage.long("cache_read")) }
            usage["cache_write"]?.let { put("cachedWriteTokens", usage.long("cache_write")) }
            usage["thought"]?.let { put("thoughtTokens", usage.long("thought")) }
        })
    }

    private fun emit(update: JsonObject) {
        remember(update)
        send(update(update))
    }

    private fun update(update: JsonObject) = buildJsonObject {
        put("jsonrpc", "2.0"); put("method", "session/update")
        put("params", buildJsonObject { put("sessionId", session); put("update", update) })
    }

    private fun remember(update: JsonObject) {
        historyFile(session ?: return)?.apply { parentFile.mkdirs(); appendText(update.toString() + "\n") }
    }

    private fun historyFile(id: String) = configHome?.resolve("fake-sessions/$id.jsonl")

    private fun answer(id: JsonElement, result: JsonObject) = send(buildJsonObject { put("jsonrpc", "2.0"); put("id", id); put("result", result) })

    private fun fail(id: JsonElement, code: Int, message: String) = send(buildJsonObject {
        put("jsonrpc", "2.0"); put("id", id); put("error", buildJsonObject { put("code", code); put("message", message) })
    })

    @Synchronized
    private fun send(message: JsonObject) {
        System.out.write((message.toString() + "\n").toByteArray())
        System.out.flush()
    }

    @Synchronized
    private fun note(event: String, vararg fields: Pair<String, JsonElement>) {
        record.appendText(JsonObject(mapOf("event" to JsonPrimitive(event)) + fields).toString() + "\n")
    }

    private fun headerValues(servers: JsonElement) = servers.jsonArray.flatMap { server ->
        (server.jsonObject["headers"]?.jsonArray ?: JsonArray(emptyList())).map { it.jsonObject.string("value")!! }
    }

    /** MCP servers as received, each header's value replaced by its SHA-256. */
    private fun hidden(servers: JsonElement) = JsonArray(servers.jsonArray.map { server ->
        val fields = server.jsonObject
        JsonObject(fields + ("headers" to JsonArray((fields["headers"]?.jsonArray ?: JsonArray(emptyList())).map { header ->
            buildJsonObject { put("name", header.jsonObject.string("name")); put("sha256", sha256(header.jsonObject.string("value")!!)) }
        })))
    })
}

private fun text(value: String) = buildJsonObject { put("type", "text"); put("text", value) }
private fun JsonObject.string(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull
private fun JsonObject.long(key: String) = getValue(key).jsonPrimitive.content.toLong()
private fun JsonObject.boolean(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull()
private fun JsonObject.strings(key: String) = (get(key) as? JsonArray)?.map { it.jsonPrimitive.content }
private fun sha256(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

private val VARIABLE = Regex("""\$\{([A-Z_]+)}""")
