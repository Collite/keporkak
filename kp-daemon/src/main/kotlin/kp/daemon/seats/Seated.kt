package kp.daemon.seats

import kp.daemon.InForceRules
import kp.daemon.Office
import kp.daemon.RuleFiles
import kp.mailroom.Clock
import kp.mailroom.Deliveries
import kp.mailroom.FactSource
import kp.mailroom.OperationRequest
import kp.mailroom.OperationResult
import kp.mailroom.Operations
import kp.model.Message
import kp.rules.duration
import kp.seatapi.SeatApi
import java.nio.file.Path
import java.time.Duration
import kotlin.time.toJavaDuration

/**
 * An office that drives real seats (S2.4; architecture.md §2, §4): its mailroom, the seats in front of the driver, and
 * the seat API on [listen] in front of the mailroom. The seats perform the seat operations and answer the seats' facts;
 * [world] and [operations] the rest. [seats] is made with the rules the office starts on.
 */
class Seated private constructor(val office: Office, val seats: Seats, val api: SeatApi) : AutoCloseable {
    /** The seat API's address, `host:port`: what each session is given for its messaging server and its hooks. */
    val listen: String get() = "${api.address.hostString}:${api.address.port}"

    /**
     * Each seat the state holds live and the driver does not reported gone, then the watch every `watch.every` of the
     * office in `pool/offices.yaml` — or [every], when the caller sets it (null: no watch).
     */
    fun start(every: Duration? = watchEvery()) = seats.start(every)

    /**
     * The follow of the project's origin every `watch.origin_every` of the office (contracts.md §7, Amendment 73) — or
     * [every], when the caller sets it; none for an office that names no period.
     */
    fun follow(every: Duration? = originEvery(), act: () -> Unit) {
        every?.let { seats.follow(it, act) }
    }

    /** The office's `watch.origin_every` (contracts.md §7, §10, Amendment 73); null when it names none. */
    fun originEvery(): Duration? = office.rules.ruleSet.pool.offices[office.name]?.originEvery?.let(::duration)?.toJavaDuration()

    /** The office's `watch.every` (contracts.md §9, Amendment 22). */
    fun watchEvery(): Duration? = office.rules.ruleSet.pool.offices[office.name]?.watchEvery?.let(::duration)?.toJavaDuration()

    /** The seats stopped first — they die with the daemon — then the API. The office is its daemon's to close. */
    override fun close() {
        seats.close()
        api.close()
    }

    companion object {
        /**
         * The office [name] on [project]'s log in front of [seats], the seat API on [listen]; [folded] is told the office
         * before its start carries any judgement again ([Office.start]). A fixture's [hold] is told what the office performs
         * before it begins ([Hold]); the service gives none. [journal] is the mailroom's journal from its start on.
         */
        fun start(
            name: String, project: Path, root: Path, world: FactSource, operations: Operations, clock: Clock, listen: String,
            folded: (Office) -> Unit = {}, hold: Hold? = null, journal: (String) -> Unit = kp.daemon.Journal::say,
            seats: (startingRules: () -> InForceRules?) -> Seats,
        ): Seated {
            var started: Office? = null
            val rules = RuleFiles(root)
            val made = seats { started?.rules ?: InForceRules.of(rules.lastRead.ifEmpty { rules.read() }).first }
            val performed = made.operations(operations).let { performs -> hold?.let { held(performs, it) } ?: performs }
            val deliveries = hold?.let { held(made, it) } ?: made
            val office = try {
                Office.start(name, project, root, made.facts(world), performed, deliveries, clock, folded = folded, journal = journal)
            } catch (error: Exception) {
                made.close()
                throw error
            }
            started = office
            val api = try {
                office.seatApi(made.tokens, listen, made.identity ?: kp.seatapi.GitHubTokens.NONE)
            } catch (error: Exception) {
                made.close()
                office.close()
                throw error
            }
            return Seated(office, made, api).also { made.attach(office, it.listen) }
        }

        /** [performs], each operation told to [hold] before it begins. */
        private fun held(performs: Operations, hold: Hold): Operations = object : Operations by performs {
            override fun perform(request: OperationRequest, done: (OperationResult) -> Unit) =
                hold.operation(request)?.let { done(OperationResult.Failed(it)) } ?: performs.perform(request) { result -> hold.result(request); done(result) }
        }

        /** [seats] as the mailroom's deliveries, each wake's prompt told to [hold] before it is sent. */
        private fun held(seats: Seats, hold: Hold): Deliveries = object : Deliveries by seats {
            override fun prompt(seat: String, message: Message): OperationResult =
                hold.wake(seat, message)?.let { OperationResult.Failed(it) } ?: seats.prompt(seat, message)
        }
    }

    /**
     * A fixture's hand on what the office performs (S3.17, review-042): each operation, and each wake of a seat with its
     * message, is told to it before it begins — on the operation's own lane, outside the mailroom's lock — and it may hold
     * it there as long as it likes: a start, a re-seat or a wake on its way, as a real adapter's takes its time. Null lets
     * it begin; a reason ends it `failed` with that reason, as a performer's failure. The service has none: what it is
     * handed begins at once.
     */
    interface Hold {
        /** Before [request] begins: null to let it, else why it failed. */
        fun operation(request: OperationRequest): String? = null

        /** Before [seat] is prompted with [message] — a `seat.wake` performed: null to let it, else why it failed. */
        fun wake(seat: String, message: Message): String? = null

        /**
         * [request] has its result, not yet handed to the mailroom (S4.27 T4): a fixture may hold it here — a judgement that
         * takes its time — to show that what waits for the result to be judged waits.
         */
        fun result(request: OperationRequest) {}

        /**
         * [seat]'s re-seat has its session up and has not yet sent its prompt, if it sends one (S4.16 T7): a fixture may act
         * here — tell the mailroom the seat is idle, as a delivery to it would — to show the seat is not idle in between.
         */
        fun opened(seat: String, office: kp.daemon.Office) {}

        /**
         * [seat]'s re-seat sent no prompt and is about to end, the seat still opening (S4.17 T6, #98 item 1): a fixture may act
         * here — a robot's wake of the seat, kept — to show that what is kept then is performed once the re-seat has ended.
         */
        fun reseated(seat: String, office: kp.daemon.Office) {}
    }
}
