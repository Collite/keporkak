package kp.daemon

import kp.mailroom.Clock
import kp.log.LogRefusal
import kp.mailroom.MailroomRefusal
import java.net.InetAddress
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.concurrent.CountDownLatch
import kotlin.io.path.createDirectories
import kotlin.system.exitProcess

private const val USAGE = """kp-daemon run [--root DIR] [--office NAME] [--project DIR] [--socket PATH] [--listen HOST:PORT]
kp-daemon rehearse <walk.yaml> [--root DIR] [--office NAME] [--socket PATH] [--seats scripted|fake --fake-classpath CP|real] [--world office [--project DIR] [--check]]
kp-daemon facts <stage> [--root DIR] [--office NAME] [--project DIR]
kp-daemon rules [--root DIR]
kp-daemon fold --check <project> [--office NAME]
kp-daemon apps [merge | prove | --check] [--root DIR] [--office NAME]
kp-daemon as-seat <role> [--in DIR] [--root DIR] [--office NAME] -- <command…>
  as-seat: <command…> in the environment a seat of <role> on the office is started with, in a home thrown away after it (`just as-seat`);
           in --in, else the --root checkout; it prints the PATH it runs with and exits as the command did, asking the daemon for nothing
  apps: what GitHub says of each App of pool/offices.yaml's block github: (`just apps`); it prints no token
  apps --check: each App's permissions and each ruleset's options on GitHub against what pool/ names, both ways (`just apps --check`)
  apps merge: the live proof of a merge, a close and an issue on the toy repository (`just apps merge`); it prints no token
  apps prove: the live proof of a seat's GitHub identity on the toy repository (`just apps prove`); it prints no token
  --root: the keporkak checkout whose rules are in force (default: the working folder)
  --seats: the walk's seats scripted (default), S2.1's fake agent run from --fake-classpath (`just rehearse <walk> --seats fake`),
           or Claude seats on the pinned adapter and the office's token (`just rehearse <walk> --seats real`: it spends tokens)
  --world office: the walk played on the office's own project checkout, log, main checkouts and GitHub, every fact read and every
           operation performed as the service does (contracts.md §12, Amendment 46); --check reads whether it may start, and changes nothing
  rules: the rules hash of the --root checkout's rule files, as `just facts` prints it (`just try-edit`)
  fold --check: folds the office's log of <project> with no socket, no seat and no write (`just fold-check`): the last seq, the
           rules in force and what it passed over, exit 0 — or the first line it cannot read and why, exit 1
  facts: every fact of the project and of git for <stage>, its phase and its effort (`just facts <stage>`): it writes nothing
  --office: the office (default: the short host name) · --project: its project checkout (default: pool/offices.yaml's)
  --listen: where the seat API listens (default: the office's listen.mcp in pool/offices.yaml)
  --socket: the control socket (default: <runtime folder>/keporkak/kp.sock; the runtime folder is ${'$'}XDG_RUNTIME_DIR, or /run/user/<uid>);
           a rehearsal on a throwaway project answers on one of its own beside it, <runtime folder>/keporkak/rehearse.sock, and ends with its walk"""

/**
 * The daemon's entry (architecture.md §7). `run` is the office's daemon — the systemd user service: `just run`,
 * `just stop`, `just logs`. `rehearse` is `just rehearse <walk>`. Either stops cleanly on SIGTERM or Ctrl-C. `facts` is
 * `just facts <stage>` (contracts.md §12): it prints and ends, and needs no running daemon.
 */
fun main(args: Array<String>) {
    if (args.firstOrNull() == "as-seat") exitProcess(asSeat(args.drop(1)))
    val words = args.toMutableList()
    val command = words.removeFirstOrNull()
    fun option(name: String): String? = words.indexOf(name).takeIf { it >= 0 }?.let { at -> words.removeAt(at); words.removeAtOrNull(at) ?: fail("$name needs a value") }
    val root = Path.of(option("--root") ?: ".").toAbsolutePath().normalize()
    val office = option("--office") ?: hostName().substringBefore('.')
    val project = option("--project")?.let(Path::of)
    val given = option("--socket")?.let(Path::of)
    val socket = given ?: defaultSocket()
    val seats = option("--seats") ?: "scripted"
    val fakeClasspath = option("--fake-classpath")
    val listen = option("--listen")
    val world = option("--world")
    val check = words.remove("--check")
    if (command == "rules") {
        // `just try-edit` (S4.20 T5, Amendment 89): the rules hash of the checkout at --root, as `just facts` prints it.
        if (words.isNotEmpty()) fail("unknown words: $words")
        val (rules, loaded) = InForceRules.of(RuleFiles(root).read())
        if (rules == null) fail("the rules are not valid:\n" + loaded.problems.joinToString("\n"))
        println("rules ${rules.hash.take(StageFacts.HASH)}")
        return
    }
    if (command == "fold") {
        // KP S5.2 T4 (Amendment 122 §2.2): a fold of the log as a start reads it, and nothing more — no socket, no seat, no write.
        if (!check) fail("fold reads with --check: fold --check <project>")
        val folded = Path.of(words.singleOrNull() ?: fail("fold --check names one project checkout"))
        exitProcess(FoldCheck.run(folded, office) { println(it) })
    }
    if (command == "facts") {
        val stage = words.singleOrNull() ?: fail("facts names one stage")
        val (rules, loaded) = InForceRules.of(RuleFiles(root).read())
        if (rules == null) fail("the rules are not valid:\n" + loaded.problems.joinToString("\n"))
        StageFacts.lines(rules, office, project ?: projectOf(root, office), stage, root = root).forEach(::println)
        return
    }
    if (command == "apps") {
        val merge = words == listOf("merge")
        val prove = words == listOf("prove")
        if (words.isNotEmpty() && !merge && !prove) fail("unknown words: $words")
        val (rules, loaded) = InForceRules.of(RuleFiles(root).read())
        val inForce = rules ?: fail("the rules are not valid:\n" + loaded.problems.joinToString("\n"))
        exitProcess(
            when {
                // `just apps --check` (S4.20 T6, Amendment 89): what GitHub holds against what pool/ names; it changes nothing.
                check -> if (merge || prove) fail("--check reads the Apps; it is no part of merge or prove") else AppsCheck.run(inForce, office) { println(it) }
                merge -> AppsMerge.run(inForce, office) { println(it) }
                prove -> AppsProve.run(root, inForce, office) { println(it) }
                else -> Apps.run(inForce, office) { println(it) }
            },
        )
    }
    // The project whose log a start opens, once it is known: what a start that cannot write names (S4.20 T3).
    var started: Path? = project
    try {
        val running: AutoCloseable = when (command) {
            "run" -> {
                if (words.isNotEmpty()) fail("unknown words: $words")
                service(root, office, (project ?: projectOf(root, office)).also { started = it }, socket, listen)
            }
            "rehearse" -> {
                val walk = words.singleOrNull()?.let(Path::of) ?: fail("rehearse names one walk")
                if (world != null && world != "office") fail("--world is office")
                if (check && world == null) fail("--check reads a rehearsal on the office: --world office --check")
                if (world == "office") {
                    val checkout = project ?: projectOf(root, office)
                    if (check) exitProcess(OnTheOffice.check(root, walk, office, checkout, socket) { println(it) })
                    val seating = when (seats) {
                        "fake" -> FakeSeating(fakeClasspath ?: fail("--seats fake needs --fake-classpath"))
                        "real" -> RealSeating()
                        else -> fail("--world office plays the walk's seats as processes: --seats fake or --seats real")
                    }
                    val rehearsal = try {
                        Rehearsal.onTheOffice(root, walk, office, checkout, socket, SoPeerCred, seating) { println(it) }
                    } catch (refused: OnTheOffice.Refusal) {
                        println("kp-daemon rehearse: ${refused.message}")
                        exitProcess(1)
                    }
                    // On the office the rehearsal ends with the walk's play: its seats stop with it, and spend no more.
                    Thread.ofPlatform().name("kp-rehearsal-end").start {
                        rehearsal.awaitPlayed()
                        exitProcess(if (rehearsal.passed == true) 0 else 1)
                    }
                    rehearsal
                } else {
                    val throwaway = Files.createTempDirectory(root.resolve("build/rehearsal").createDirectories(), "${walk.fileName.toString().removeSuffix(".yaml")}-")
                    val seating = when (seats) {
                        "scripted" -> null
                        "fake" -> FakeSeating(fakeClasspath ?: fail("--seats fake needs --fake-classpath"))
                        "real" -> RealSeating()
                        else -> fail("--seats is scripted, fake or real")
                    }
                    // A socket of its own beside the office's (S4.16): the rehearsal plays beside the running service, and each `kp`
                    // command it prints names it.
                    val own = given ?: rehearsalSocket()
                    Rehearsal.start(root, walk, throwaway, office, own, SoPeerCred, seating = seating) { println(it) }.also { rehearsal ->
                        // The rehearsal ends with the walk's play (S4.16): a seat that runs it is given its end, and Claude seats
                        // stop with it and spend no more. Its exit says whether the walk was played to its end.
                        Thread.ofPlatform().name("kp-rehearsal-end").start {
                            rehearsal.awaitPlayed()
                            println("the rehearsal ends: the walk ${if (rehearsal.passed == true) "was played to its end" else "stopped"}")
                            exitProcess(if (rehearsal.passed == true) 0 else 1)
                        }
                    }
                }
            }
            else -> fail(if (command == null) "a command" else "no command '$command'")
        }
        val stopped = CountDownLatch(1)
        Runtime.getRuntime().addShutdownHook(Thread {
            running.close()
            stopped.countDown()
        })
        stopped.await()
    } catch (error: Exception) {
        // What would not let it start: the log (a torn line, another writer), the rules, or a daemon on the socket — or a
        // write that failed, a disk full among them (S4.20 T3, Amendment 89): one line that names it, and no stack trace.
        Journal.say("would not start: " + (notStarting(error, started) ?: throw error))
        exitProcess(1)
    }
}

/**
 * What a start that [error] ended says after "would not start: " (contracts.md §2.2 "For S4.20", Amendment 89): a refusal's
 * own words — of the log, the mailroom or the socket — or, for an input or output that failed, which: the log under
 * [project]'s `mail/` when the log's writer failed, else the error; null for any other, which is no refusal and ends as it did.
 */
internal fun notStarting(error: Throwable, project: Path?): String? {
    if (error is MailroomRefusal || error is LogRefusal || error is SocketRefusal) return error.message
    val failed = generateSequence(error) { it.cause }.firstOrNull { it is java.io.IOException } ?: return null
    val what = "${failed.javaClass.simpleName}: ${failed.message ?: "no message"}"
    val log = generateSequence(error) { it.cause }.any { cause -> cause.stackTrace.any { it.className.startsWith("kp.log.LogWriter") } }
    return if (log) "the log could not be written under ${project?.resolve("mail") ?: "the project's mail/"} ($what)" else "a file could not be read or written at the start ($what)"
}

private fun fail(why: String): Nothing {
    System.err.println("kp-daemon: $why\n$USAGE")
    exitProcess(2)
}

/** The short host name the office check also defaults to: the kernel's, without a lookup that may fail. */
private fun hostName(): String =
    runCatching { Files.readString(Path.of("/proc/sys/kernel/hostname")).trim() }.getOrNull()?.takeIf { it.isNotEmpty() } ?: InetAddress.getLocalHost().hostName

private fun <T> MutableList<T>.removeAtOrNull(index: Int): T? = if (index < size) removeAt(index) else null

/** The control socket in the office user's runtime folder (contracts.md §6): where `kp` looks for it. */
/** The service's clock: the machine's, to the second. */
internal val serviceClock = Clock { Instant.now().truncatedTo(ChronoUnit.SECONDS) }

internal fun defaultSocket(): Path {
    val runtime = System.getenv("XDG_RUNTIME_DIR")?.takeIf { it.isNotBlank() } ?: "/run/user/${Files.getAttribute(Path.of("/proc/self"), "unix:uid")}"
    return Path.of(runtime, "keporkak", "kp.sock")
}

/** A throwaway rehearsal's own control socket, beside the office's (S4.16): it plays while the service runs. */
internal fun rehearsalSocket(): Path = defaultSocket().resolveSibling("rehearse.sock")

/** The office's one project checkout (contracts.md §9: `pool/offices.yaml`), `~` being the office user's home. */
/**
 * `kp-daemon as-seat <role> [--in DIR] [--root DIR] [--office NAME] -- <command…>` (`just as-seat`, contracts.md §12,
 * Amendment 54): the words before `--` are the role and the options, every word after it the command, as given.
 */
private fun asSeat(args: List<String>): Int {
    val cut = args.indexOf("--").takeIf { it >= 0 } ?: fail("as-seat: <role> [--in DIR] -- <command…>: no --")
    val words = args.take(cut).toMutableList()
    fun option(name: String): String? = words.indexOf(name).takeIf { it >= 0 }?.let { at -> words.removeAt(at); words.removeAtOrNull(at) ?: fail("$name needs a value") }
    val root = Path.of(option("--root") ?: ".").toAbsolutePath().normalize()
    val office = option("--office") ?: hostName().substringBefore('.')
    val folder = option("--in")?.let(Path::of)
    val role = words.singleOrNull() ?: fail("as-seat names one role, not $words")
    return AsSeat.run(root, office, role, folder, args.drop(cut + 1)) { println(it) }
}

internal fun projectOf(root: Path, office: String): Path {
    val (rules, loaded) = InForceRules.of(RuleFiles(root).read())
    val checkout = rules?.ruleSet?.pool?.offices?.get(office)?.project?.checkout
        ?: fail(if (rules == null) "the rules are not valid:\n" + loaded.problems.joinToString("\n") else "pool/offices.yaml names no office '$office'")
    return Path.of(checkout.replaceFirst(Regex("^~(?=/|$)"), System.getProperty("user.home")))
}

/** The office's daemon (S2.4 T8): [Service], on the office's own agent, GitHub, clock and journal. */
private fun service(root: Path, office: String, project: Path, socket: Path, listening: String?): AutoCloseable = try {
    Service.start(root, office, project, socket, listening)
} catch (refused: Service.Refused) {
    fail(refused.message ?: "the service would not start")
}
