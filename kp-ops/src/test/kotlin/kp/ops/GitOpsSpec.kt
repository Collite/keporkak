package kp.ops

import io.kotest.core.spec.style.FreeSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.string.shouldStartWith
import java.nio.file.Path
import java.time.Duration
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * KP/P4/S4.2 T3, T4 — `gitops.roll` and `gitops.revert` (contracts.md §7 "For S4.2", Amendment 99). The seam is `kp-ops`'s
 * performer on a GitOps remote and its main checkout the spec builds with the real `git`, the token the spec's, and a `just`
 * of the spec's on the tools' path — the faked recipe `just pin`, which writes the pin as the case plans and keeps what it saw.
 * A roll: the branch fetched — the main checkout's files unchanged — a detached worktree at its head, the recipe there through
 * the one runner, what it changed one commit by `kp-merger` naming the stage and the pin, pushed to the branch; nothing merged
 * in. A revert: `git revert` of the stage's last roll that ended ok, pushed the same way; none — nothing to revert. After every
 * case no worktree of the GitOps repository is left under the worktrees' root.
 */
class GitOpsSpec : FreeSpec({
    "gitops.roll" - {
        "the recipe runs in a detached worktree at the branch's head; what it changed is one commit by kp-merger naming the stage and the pin, pushed: ok(sha)" {
            Rolled().use { r ->
                val head = git(r.main, "rev-parse", "HEAD")
                val before = r.remote.head(BRANCH)

                val rolled = r.gitops.roll(r.roll())

                rolled shouldBe Performed.Ok(mapOf("sha" to r.remote.head(BRANCH), "target" to TARGET, "pin" to PIN, "repository" to REPO, "branch" to BRANCH))
                git(r.remote.dir, "rev-parse", "${BRANCH}~1") shouldBe before
                git(r.remote.dir, "log", "-1", "--format=%an <%ae>%n%s", BRANCH) shouldBe "kp-merger <kp-merger@keporkak.invalid>\ngitops: $STAGE rolls toy-image to $PIN on $TARGET"
                r.remote.show("clusters/$TARGET/toy-image.yaml", BRANCH) shouldBe "image: toy-image:$PIN"
                r.seen() shouldBe listOf("pin $TARGET toy-image $PIN", "at $before", "branch -", "where ${r.worktrees.toRealPath().resolve(WORKTREE)}", "tokens 0")
                git(r.main, "rev-parse", "HEAD") shouldBe head
                git(r.main, "status", "--porcelain=v1", "--untracked-files=all") shouldBe ""
                r.minted shouldBe listOf("olymp")
                r.left().shouldBeEmpty()
            }
        }

        "the recipe fails, or changes nothing: failed with its last lines, nothing pushed" {
            Rolled().use { r ->
                val before = r.remote.head(BRANCH)
                r.plan("fail")
                (r.gitops.roll(r.roll()) as Performed.Failed).reason shouldBe "just pin $TARGET toy-image $PIN exited 1 in ${r.worktree} — the pin could not be written"
                r.plan("same")
                (r.gitops.roll(r.roll(pin = "v0.1.0")) as Performed.Failed).reason shouldStartWith "just pin $TARGET toy-image v0.1.0 changed nothing in ${r.worktree}"
                r.remote.head(BRANCH) shouldBe before
                r.left().shouldBeEmpty()
            }
        }

        "a run longer than the limit is failed, and nothing is pushed" {
            Rolled().use { r ->
                r.plan("hold")
                (r.gitops.roll(r.roll(limit = Duration.ofMillis(800))) as Performed.Failed).reason shouldStartWith "just pin $TARGET toy-image $PIN did not end within"
                r.left().shouldBeEmpty()
            }
        }

        "the push refused — the branch moved while the recipe ran, or a rule of the remote: failed; nothing merged in, the remote as the other left it" {
            Rolled().use { r ->
                r.plan("move")
                val rolledOver = r.gitops.roll(r.roll())
                val failed = rolledOver as? Performed.Failed ?: error("not failed: " + r.moveLog())
                failed.reason shouldStartWith "the push to $BRANCH of olymp was refused"
                r.remote.show("clusters/$TARGET/toy-image.yaml", BRANCH) shouldBe "image: toy-image:moved-elsewhere"
                git(r.remote.dir, "log", "-1", "--format=%s", BRANCH) shouldBe "moved"
                r.left().shouldBeEmpty()
            }
            Rolled().use { r ->
                val before = r.remote.head(BRANCH)
                write(r.remote.dir, "hooks/pre-receive", "#!/bin/sh\necho 'the branch is protected' >&2\nexit 1\n").toFile().setExecutable(true)
                (r.gitops.roll(r.roll()) as Performed.Failed).reason shouldContain "the branch is protected"
                r.remote.head(BRANCH) shouldBe before
                r.left().shouldBeEmpty()
            }
        }

        "no token reaches the recipe or a failure's words: a token the daemon holds, under any name, is not in the recipe's environment" {
            Rolled(environment = System.getenv() + mapOf("GH_TOKEN" to "ghs_notarealtoken0123456789", "KP_PUBLISH" to "ghp_notarealtoken0123456789")).use { r ->
                r.plan("fail")
                val failed = r.gitops.roll(r.roll()) as Performed.Failed
                r.seen().last() shouldBe "tokens 0"
                failed.reason shouldNotContain SPECS_TOKEN
                r.seen().joinToString("\n") shouldNotContain SPECS_TOKEN
            }
        }

        "a worktree an interrupted roll left is removed before the roll" {
            Rolled().use { r ->
                git(r.main, "worktree", "add", "--quiet", "--detach", r.worktree.toString(), "HEAD")
                r.worktree.resolve("left.txt").writeText("an interrupted roll's\n")
                (r.gitops.roll(r.roll()) is Performed.Ok) shouldBe true
                r.left().shouldBeEmpty()
            }
        }
    }

    "gitops.revert" - {
        "the commit of the stage's last roll that ended ok is reverted, pushed the same way: ok(sha); the branch holds the roll and its revert" {
            Rolled().use { r ->
                val rolled = (r.gitops.roll(r.roll()) as Performed.Ok).result.getValue("sha").toString()

                val reverted = r.gitops.revert(r.revert(rolled))

                reverted shouldBe Performed.Ok(mapOf("sha" to r.remote.head(BRANCH), "reverted" to rolled))
                git(r.remote.dir, "rev-parse", "${BRANCH}~1") shouldBe rolled
                git(r.remote.dir, "log", "-1", "--format=%an%n%s", BRANCH) shouldBe "kp-merger\ngitops: $STAGE reverts its roll ${rolled.take(12)}"
                r.remote.show("clusters/$TARGET/toy-image.yaml", BRANCH) shouldBe "image: toy-image:v0.1.0"
                r.minted shouldBe listOf("olymp", "olymp")
                r.left().shouldBeEmpty()
            }
        }

        "no roll of the stage ended ok: ok, saying there is nothing to revert; nothing is fetched, made or pushed" {
            Rolled().use { r ->
                val before = r.remote.head(BRANCH)
                r.gitops.revert(r.revert(null)) shouldBe Performed.Ok(mapOf("reverted" to "nothing to revert: no gitops.roll of $STAGE ended ok — nothing was pushed"))
                r.remote.head(BRANCH) shouldBe before
                r.minted.shouldBeEmpty()
                r.left().shouldBeEmpty()
            }
        }

        "a revert that conflicts: failed, and the branch is as it was" {
            Rolled().use { r ->
                val rolled = (r.gitops.roll(r.roll()) as Performed.Ok).result.getValue("sha").toString()
                r.remote.moves(mapOf("clusters/$TARGET/toy-image.yaml" to "image: toy-image:changed-by-hand\n"), branch = BRANCH)
                val before = r.remote.head(BRANCH)

                (r.gitops.revert(r.revert(rolled)) as Performed.Failed).reason shouldStartWith "the revert of $rolled conflicts on $BRANCH of olymp: clusters/$TARGET/toy-image.yaml"

                r.remote.head(BRANCH) shouldBe before
                r.left().shouldBeEmpty()
            }
        }
    }
}) {
    private companion object {
        const val STAGE = "TOY/P0/S0.2"
        const val TARGET = "bp-dsk"
        const val PIN = "v0.2.0"
        const val REPO = "olymp"
        const val BRANCH = "deploy"
        const val WORKTREE = "olymp-toy-p0-s0.2-roll"
        const val SPECS_TOKEN = "ghs_theSpecsOwnToken"
    }
}

/**
 * One case's GitOps repository: a remote `olymp.git` whose branch `deploy` pins `toy-image` at `v0.1.0`, its main checkout
 * cloned on `master`, the worktrees' root, and the faked `just` on the tools' path — `pin` writes `clusters/<target>/<what>.yaml`
 * as [plan] says: the pin, `fail`, `same` (nothing changed), `hold` (sleeps), or `move` (the remote moved elsewhere first).
 */
private class Rolled(environment: Map<String, String> = System.getenv()) : AutoCloseable {
    val remote = Remote("olymp.git", mapOf("README.md" to "# olymp\n"))
    val main: Path = remote.clone("olymp").also { main ->
        git(main, "checkout", "--quiet", "-b", "deploy")
        write(main, "clusters/bp-dsk/toy-image.yaml", "image: toy-image:v0.1.0\n")
        git(main, "add", "-A")
        git(main, "commit", "--quiet", "-m", "toy-image at v0.1.0")
        git(main, "push", "--quiet", "origin", "deploy")
        git(main, "checkout", "--quiet", "master")
    }
    private val elsewhere: Path = remote.clone("elsewhere-deploy").also { git(it, "checkout", "--quiet", "deploy") }
    val worktrees: Path = folder("worktrees-")
    val worktree: Path = worktrees.resolve("olymp-toy-p0-s0.2-roll")
    private val tools: Path = folder("tools-")
    private val record: Path = tools.resolve("seen")
    private val planned: Path = tools.resolve("plan")
    val minted = ArrayList<String>()
    val gitops = GitOps({ repository -> minted += repository; Minted.Ok(Token("ghs_theSpecsOwnToken", "2026-12-13T10:00:00Z")) }, environment = environment)

    init {
        tools.resolve("just").apply {
            writeText("""
                #!/bin/sh
                [ "§1" = pin ] || { echo "no recipe §1"; exit 9; }
                { echo "pin §2 §3 §4"; echo "at §(git rev-parse HEAD)"; echo "branch §(git branch --show-current)-"; echo "where §(pwd -P)"; echo "tokens §(env | cut -d= -f1 | grep -ci token)"; } > '$record'
                plan=§(cat '$planned' 2>/dev/null)
                case "§plan" in
                  fail) echo "the pin could not be written"; exit 1 ;;
                  same) exit 0 ;;
                  hold) exec sleep 60 ;;
                  move) { git -C '$elsewhere' pull --quiet --no-rebase origin deploy && echo "image: toy-image:moved-elsewhere" > "$elsewhere/clusters/§2/§3.yaml" &&
                        git -C '$elsewhere' -c user.name=Fixture -c user.email=fixture@example.invalid commit --quiet -am moved && git -C '$elsewhere' push --quiet origin deploy >> '$record.move' 2>&1; } >> '$record.move' 2>&1 ;;
                esac
                mkdir -p "clusters/§2" && echo "image: §3:§4" > "clusters/§2/§3.yaml"
            """.trimIndent().replace('§', '$') + "\n")
            toFile().setExecutable(true)
        }
    }

    fun plan(what: String) = planned.writeText(what)

    fun roll(pin: String = "v0.2.0", limit: Duration = Duration.ofMinutes(1)) =
        StageRoll("TOY/P0/S0.2", "bp-dsk", "toy-image", pin, "olymp", main, "deploy", worktree, listOf(tools), limit)

    fun revert(commit: String?) = StageRevert("TOY/P0/S0.2", commit, "olymp", main, "deploy", worktrees.resolve("olymp-toy-p0-s0.2-revert"))

    fun moveLog(): String = tools.resolve("seen.move").let { if (it.exists()) it.readText() else "no move log" }

    /** What the recipe saw, line by line. */
    fun seen(): List<String> = record.readText().lines().filter { it.isNotBlank() }

    /** The worktrees under the root, and those the main checkout still lists beside itself. */
    fun left(): List<String> = worktrees.listDirectoryEntries().map { it.fileName.toString() } +
        git(main, "worktree", "list", "--porcelain").lines().filter { it.startsWith("worktree ") }.drop(1)

    override fun close() {}
}
