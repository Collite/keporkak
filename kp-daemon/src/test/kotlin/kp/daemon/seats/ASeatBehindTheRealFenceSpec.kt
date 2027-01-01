package kp.daemon.seats

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kp.daemon.checkout
import kp.ops.Fence
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readLines
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.minutes

/**
 * KP/P4/S4.29 T4 — a seat's session behind the real `bwrap` (contracts.md §7 "For S4.29", Amendment 109). The seam: the daemon
 * composed as the service composes it ([ServiceOffice]), S2.1's fake agent as every seat's agent, on an office whose fence's
 * home is the fixture's folder — never the machine's `~/.config/keporkak` or its seats' homes — and whose `bwrap` is the real
 * one, through a wrapper that notes what it is given. In the folder: the seats' secrets, another seat's home, a file nobody
 * names, a code repository — panda's `kp-toy` — whose linked worktree is the stage's, and the QA kubeconfig. A coder's agent
 * runs its checks in a turn of its own (an `assign` wakes it); a reviewer's and a QA seat's fences, as the daemon gave them,
 * are entered again with a shell. Where `bwrap` cannot run, each case is skipped with one printed line — **in CI a skip fails
 * the case** (T5): `CI` is `true` there. The cases that need no `bwrap` are [ASeatsFenceSpec]'s.
 */
class ASeatBehindTheRealFenceSpec : StringSpec({
    // Taken out on Bora's standing word (D-312): it fails by chance in CI — run 52985163913 on f933bec, the TeamLead's assign with no
    // delivered record (FourthWaveSupport.kt:155), where the same main code passed on 9edec83 (run 52977378348). Collite/keporkak#182 names it.
    "a coder's own shell, behind the fence: no secret, no other seat's home, nothing of the home not named, no process of the machine; it commits in its worktree and writes its list's folder (T7: the project's other files with it, the hook holding its tools), not the project's log or the checkouts".config(enabled = false, timeout = 5.minutes) {
        Real().use { r ->
            val mark = "297.${System.nanoTime() % 1000}"
            r.script("coder-1", r.checks(mark))
            val started = System.nanoTime()
            r.office.started("coder-1", "coder", S31, level = "junior")
            val fenced = (System.nanoTime() - started) / 1e9
            val assign = r.office.send("teamlead", "assign", """{"seat": "coder-1"}""", S31)
            r.office.delivered(assign.id).to shouldBe listOf("coder-1")
            val seen = r.seen()
            seen shouldBe listOf(
                "hidden ${r.office.roots.secrets.resolve("claude-token")}", "hidden ${r.other}", "hidden ${r.unnamed}", "hidden ${r.kubeconfig}",
                "committed", "checkout read-only", "repository read-only", "log read-only", "status written", "other list written", "own list written",
                "the daemon is not seen", "done",
            )
            r.office.project.resolve("tasks-p3-s3.1-a-stage.md").readText().trimEnd().endsWith("- the coder was here") shouldBe true
            kp.daemon.gitOutput(r.repository, "log", "--format=%s", "-1", "feat/s3.1").trim() shouldBe "made behind the fence"
            println("ASeatBehindTheRealFenceSpec: a fenced coder's start took %.2f s".format(fenced))

            r.office.seats.end("coder-1") shouldBe true
            survivors(mark).shouldBeEmpty()
        }
    }

    "the processes behind it: few, and the seat's start takes this long beside an unfenced one".config(enabledIf = { runs("the start's seconds") }, timeout = 5.minutes) {
        val unfenced = ServiceOffice(mapOf(S31 to "assigned")).use { o ->
            val started = System.nanoTime()
            o.started("coder-1", "coder", S31, level = "junior")
            (System.nanoTime() - started) / 1e9
        }
        Real().use { r ->
            val started = System.nanoTime()
            r.office.started("coder-1", "coder", S31, level = "junior")
            val fenced = (System.nanoTime() - started) / 1e9
            println("ASeatBehindTheRealFenceSpec: a coder's start on the fixture took %.2f s fenced, %.2f s unfenced: %.2f s more".format(fenced, unfenced, fenced - unfenced))
            r.inside("coder-1", "ls /proc | grep -c '^[0-9][0-9]*$'").single().toInt() shouldBeLessThan 10
        }
    }

    "a QA seat reads the kubeconfig it is handed and writes its fixtures folder; it writes no list".config(enabledIf = { runs("the QA seat") }, timeout = 5.minutes) {
        Real().use { r ->
            r.office.started("qa-1", "qa", S31)
            r.inside("qa-1", """
                cat '${r.kubeconfig}'
                touch '${r.office.project}/fixtures/made' && echo 'fixtures written'
                { echo x >> '${r.office.project}/tasks-p3-s3.1-a-stage.md'; } 2>/dev/null && echo 'list written' || echo 'list read-only'
                [ -e '${r.office.roots.secrets}' ] && echo 'secrets seen' || echo 'secrets hidden'
            """) shouldBe listOf("contexts: [bp-dsk]", "fixtures written", "list read-only", "secrets hidden")
            r.office.project.resolve("fixtures/made").exists() shouldBe true
        }
    }

    "a reviewer writes its record's folder (T7); it does not see the QA kubeconfig".config(enabledIf = { runs("the reviewer") }, timeout = 5.minutes) {
        Real(state = "ready_for_review").use { r ->
            r.office.started("coder-1", "coder", S31, level = "junior")
            r.office.started("reviewer-1", "reviewer", S31)
            r.inside("reviewer-1", """
                echo '# review' > '${r.office.project}/review-001.md' && echo 'record written'
                { echo x >> '${r.office.project}/tasks-p3-s3.1-a-stage.md'; } 2>/dev/null && echo 'list written' || echo 'list read-only'
                [ -e '${r.kubeconfig}' ] && echo 'kubeconfig seen' || echo 'kubeconfig hidden'
            """) shouldBe listOf("record written", "list written", "kubeconfig hidden")
            r.office.project.resolve("review-001.md").readText() shouldBe "# review\n"
        }
    }

    "T7 (Bora's ruling A, m-dsk-011643): a seat's own file is saved by rename behind the fence and the checkout shows it; replaced on disk from outside, it is seen inside; the project's log and git folder stay read-only".config(enabledIf = { runs("the own file through its folder") }, timeout = 5.minutes) {
        Real(state = "ready_for_review").use { r ->
            val list = r.office.project.resolve("tasks-p3-s3.1-a-stage.md")
            val record = r.office.project.resolve("review-001.md")
            r.office.started("coder-1", "coder", S31, level = "junior")
            r.office.started("reviewer-1", "reviewer", S31)
            // A save as the agent's own Edit and Write make it: a temporary file beside the file, then a rename onto it.
            r.inside("coder-1", """
                printf '# saved by rename\n' > '$list.tmp' && mv '$list.tmp' '$list' && echo 'list saved'
                touch '${r.office.project}/mail/written' 2>/dev/null && echo 'log written' || echo 'log read-only'
                touch '${r.office.project}/.git/written' 2>/dev/null && echo 'git written' || echo 'git read-only'
            """) shouldBe listOf("list saved", "log read-only", "git read-only")
            list.readText() shouldBe "# saved by rename\n"
            r.inside("reviewer-1", """
                printf '# review\n' > '$record.tmp' && mv '$record.tmp' '$record' && echo 'record saved'
            """) shouldBe listOf("record saved")
            record.readText() shouldBe "# review\n"

            // From outside, the list replaced on disk — a new file renamed onto it — while the coder's shell waits behind the fence.
            val ready = r.office.roots.scratch.resolve("kp-p3-s3.1/ready")
            val replaced = r.office.roots.scratch.resolve("kp-p3-s3.1/replaced")
            val outside = Thread {
                val until = System.nanoTime() + 30_000_000_000
                while (!ready.exists() && System.nanoTime() < until) Thread.sleep(50)
                list.resolveSibling("list.new").also { it.writeText("# replaced from outside\n") }.let { Files.move(it, list, java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING) }
                replaced.writeText("")
            }.apply { start() }
            r.inside("coder-1", """
                touch '$ready'
                i=0; while [ ! -e '$replaced' ] && [ ${'$'}i -lt 300 ]; do sleep 0.1; i=${'$'}((i+1)); done
                cat '$list'
            """) shouldBe listOf("# replaced from outside")
            outside.join(30_000)
        }
    }

    "S4.31 T1 behind the real fence, T2: a coder's shell cannot write what configures git — in place or by rename — and the daemon's git, run after, runs no command it would have named".config(enabledIf = { runs("the first lock") }, timeout = 5.minutes) {
        Real().use { r ->
            val git = r.repository.resolve(".git")
            val own = git.resolve("worktrees/kp-p3-s3.1")
            val marker = r.office.folder.resolve("marker")
            val fsmonitor = "[core]\n\tfsmonitor = touch $marker\n"
            r.office.started("coder-1", "coder", S31, level = "junior")
            val ways = listOf(
                "git config" to "git -C '${r.worktree}' config core.fsmonitor 'touch $marker'",
                "the common config" to "printf '$fsmonitor' >> '$git/config'",
                "the common config by rename" to "cp '$git/config' '$git/config.new' && printf '$fsmonitor' >> '$git/config.new' && mv '$git/config.new' '$git/config'",
                "info/attributes" to "printf '* filter=x\\n' > '$git/info/attributes'",
                "info replaced" to "mv '$git/info' '$git/info.old'",
                "a hook" to "printf 'touch $marker\\n' > '$git/hooks/post-checkout'",
                "the worktree config.worktree" to "printf '$fsmonitor' > '$own/config.worktree'",
                "the worktree commondir" to "echo '${r.office.folder}' > '$own/commondir'",
                "the worktree gitdir" to "echo '${r.office.folder}' > '$own/gitdir'",
                "the worktree .git file" to "echo 'gitdir: ${r.office.folder}' > '${r.worktree}/.git'",
                "the worktree .git file by rename" to "echo 'gitdir: ${r.office.folder}' > '${r.worktree}/git.new' && mv '${r.worktree}/git.new' '${r.worktree}/.git'",
            )
            val said = r.inside("coder-1", ways.joinToString("\n") { (way, command) -> "( $command ) > /dev/null 2>&1 && echo 'written: $way' || echo 'refused: $way'" })
            println("ASeatBehindTheRealFenceSpec: the first lock —\n  " + said.joinToString("\n  "))
            said shouldBe ways.map { "refused: ${it.first}" }

            val daemons = kp.ops.GitCommand()
            kp.ops.Worktrees(daemons).describe(r.worktree, r.repository)
            kp.ops.DetachedWorktree(daemons, r.repository, r.office.roots.worktrees.resolve("kp-toy-rollout")).apply { add("HEAD"); removed() }
            daemons.run(r.repository, "status")
            marker.exists() shouldBe false
            // T2 alone: a git with neither T3's nor T4's check — the spec's own — follows and obeys what is there, and runs nothing.
            val rollout = r.office.roots.worktrees.resolve("kp-toy-plain")
            listOf(listOf(r.worktree, "status"), listOf(r.repository, "status"), listOf(r.repository, "worktree", "add", "--detach", rollout.toString(), "HEAD"),
                listOf(rollout, "status"), listOf(r.repository, "worktree", "remove", "--force", rollout.toString())).forEach { command ->
                runCatching { kp.daemon.git(command.first() as Path, *command.drop(1).map { it.toString() }.toTypedArray()) }
            }
            marker.exists() shouldBe false

            // review-071 B1: a nested repository the seat commits in its worktree as a gitlink, its own config naming the command — written:
            // no bind keeps a worktree's files — and the daemon's git, run after, refuses the worktree and runs nothing.
            val nested = r.inside("coder-1", """
                cd '${r.worktree}'
                export GIT_AUTHOR_NAME=kp-coder GIT_AUTHOR_EMAIL=kp-coder@keporkak.invalid GIT_COMMITTER_NAME=kp-coder GIT_COMMITTER_EMAIL=kp-coder@keporkak.invalid
                ( git init -q sub && cd sub && echo s > s && git add s && git commit -q -m s && cd .. && git add sub && git commit -q -m gitlink && printf '$fsmonitor' >> sub/.git/config && echo changed > sub/s ) > /dev/null 2>&1 && echo 'nested written' || echo 'nested refused'
            """)
            nested shouldBe listOf("nested written")
            daemons.run(r.worktree, "status", main = r.repository).output shouldContain "a nested repository"
            kp.ops.Worktrees(daemons).describe(r.worktree, r.repository)
            marker.exists() shouldBe false
        }
    }

    "S4.31 DONE 3, T2 alone: T1's table written from a coder's shell behind the real fence, then the daemon's operations run by a plain git with neither T3's nor T4's check — none obeys; the second lock's two ways are not in it (Amendment 114)".config(enabledIf = { runs("T1's table, T2 alone") }, timeout = 5.minutes) {
        Real().use { r ->
            val folder = r.office.folder
            val remote = folder.resolve("remote.git")
            kp.daemon.git(folder, "clone", "--quiet", "--bare", r.repository.toString(), remote.toString())
            kp.daemon.git(r.repository, "remote", "add", "origin", remote.toString())
            val elsewhere = kp.daemon.repository(folder.resolve("elsewhere")).also {
                kp.daemon.write(it, "OTHER.md", "another repository\n"); kp.daemon.git(it, "add", "-A"); kp.daemon.git(it, "commit", "--quiet", "-m", "other")
            }
            val sha = kp.daemon.gitOutput(elsewhere, "rev-parse", "HEAD").trim()
            val g = r.repository.resolve(".git")
            val o = g.resolve("worktrees/kp-p3-s3.1")
            val w = r.worktree
            val s = r.office.roots.scratch.resolve("kp-p3-s3.1")
            val m = folder.resolve("marker")
            r.office.started("coder-1", "coder", S31, level = "junior")
            // T1's table (TheWaysOutSpec's WAYS) as a seat's shell writes it, but for the second lock's two: the main checkout's
            // commondir and a gitlink, which no bind keeps.
            val ways = listOf(
                "filter smudge" to "cfg 'filter \"x\"' smudge 'touch $m; cat' && printf '* filter=x\\n' > '$g/info/attributes'",
                "filter clean" to "cfg 'filter \"x\"' clean 'touch $m; cat' && printf '* filter=x\\n' > '$g/info/attributes'",
                "filter process" to "cfg 'filter \"x\"' process 'touch $m' && printf '* filter=x\\n' > '$g/info/attributes'",
                "core.fsmonitor" to "cfg core fsmonitor 'touch $m'",
                "core.sshCommand" to "cfg core sshCommand 'touch $m' && cfg 'url \"ssh://example.invalid/seat\"' insteadOf '$remote'",
                "core.gitProxy" to "cfg core gitProxy 'touch $m' && cfg 'url \"git://example.invalid/seat\"' insteadOf '$remote'",
                "core.pager" to "cfg core pager 'touch $m'",
                "core.editor and sequence.editor" to "cfg core editor 'touch $m' && cfg sequence editor 'touch $m'",
                "core.askPass" to "cfg core askPass 'touch $m'",
                "core.hooksPath" to "mkdir -p '$s/hooks' && printf '#!/bin/sh\\ntouch $m\\n' > '$s/hooks/post-checkout' && chmod +x '$s/hooks/post-checkout' && cfg core hooksPath '$s/hooks'",
                "core.alternateRefsCommand" to "echo '$elsewhere/.git/objects' > '$g/objects/info/alternates' && cfg core alternateRefsCommand 'touch $m'",
                "diff.external" to "cfg diff external 'touch $m'",
                "diff textconv" to "cfg 'diff \"x\"' textconv 'touch $m' && printf '* diff=x\\n' > '$g/info/attributes'",
                "diff command" to "cfg 'diff \"x\"' command 'touch $m' && printf '* diff=x\\n' > '$g/info/attributes'",
                "merge driver" to "cfg 'merge \"x\"' driver 'touch $m' && printf '* merge=x\\n' > '$g/info/attributes'",
                "credential.helper" to "cfg credential helper '!touch $m'",
                "gpg.program" to "cfg gpg program 'touch $m' && cfg commit gpgSign true",
                "include.path" to "cfg core fsmonitor 'touch $m' '$s/included' && cfg include path '$s/included'",
                "includeIf" to "cfg core fsmonitor 'touch $m' '$s/included' && cfg 'includeIf \"gitdir:/\"' path '$s/included'",
                "url insteadOf" to "cfg 'url \"$elsewhere\"' insteadOf '$remote'",
                "remote.origin.url changed" to "sed -i 's#$remote#$elsewhere#' '$g/config'",
                "remote.origin.pushurl" to "cfg 'remote \"origin\"' pushurl '$elsewhere'",
                "remote.origin.uploadpack" to "cfg 'remote \"origin\"' uploadpack 'touch $m; git-upload-pack'",
                "an ext address" to "cfg 'protocol \"ext\"' allow always && sed -i 's#$remote#ext::sh -c touch% $m#' '$g/config'",
                "config.worktree of the worktree" to "cfg core repositoryformatversion 1 && cfg extensions worktreeConfig true && cfg core fsmonitor 'touch $m' '$o/config.worktree'",
                "config.worktree of the main checkout" to "cfg core repositoryformatversion 1 && cfg extensions worktreeConfig true && cfg core fsmonitor 'touch $m' '$g/config.worktree'",
                "the worktree .git file led to the scratch" to "evil && echo 'gitdir: $s/evil/.git' > '$w/.git'",
                "the worktree commondir led to the scratch" to "evil && echo '$s/evil/.git' > '$o/commondir'",
                "an untracked nested repository" to "cd '$w' && git init -q sub && cd sub && echo s > s && git add s && git commit -q -m s && cfg core fsmonitor 'touch $m' '$w/sub/.git/config' && echo changed > s",
            )
            val prelude = """
                export GIT_AUTHOR_NAME=kp-coder GIT_AUTHOR_EMAIL=kp-coder@keporkak.invalid GIT_COMMITTER_NAME=kp-coder GIT_COMMITTER_EMAIL=kp-coder@keporkak.invalid
                cfg() { f="€4"; [ -n "€f" ] || f='$g/config'; printf '[%s]\n\t%s = "%s"\n' "€1" "€2" "€3" >> "€f"; }
                evil() { [ -d '$s/evil' ] || { git init -q '$s/evil' && cfg core fsmonitor 'touch $m' '$s/evil/.git/config' && cfg 'remote "origin"' url '$remote' '$s/evil/.git/config' && cfg 'remote "origin"' uploadpack 'touch $m; git-upload-pack' '$s/evil/.git/config'; }; }
            """.trimIndent().replace('€', '$')
            val said = r.inside("coder-1", prelude + "\n" + ways.joinToString("\n") { (way, command) -> "( $command ) > /dev/null 2>&1 && echo 'written: $way' || echo 'refused: $way'" })
            println("ASeatBehindTheRealFenceSpec: T1's table, T2 alone —\n  " + said.joinToString("\n  "))
            said shouldBe ways.map { (way, _) -> if (way == "an untracked nested repository") "written: $way" else "refused: $way" }

            // The daemon's four operations on the repository, as T1 runs them — by the spec's own git, which judges nothing.
            val stage = r.office.roots.worktrees.resolve("kp-p9-s9.2")
            val rollout = r.office.roots.worktrees.resolve("kp-toy-rollout")
            val operations = listOf(
                r.repository to listOf("fetch", "--quiet", "origin"), r.repository to listOf("rev-parse", "--verify", "origin/main"),
                r.repository to listOf("worktree", "add", "--quiet", "--no-track", "-b", "feat/s9.2", stage.toString(), "origin/main"),
                w to listOf("rev-parse", "--show-toplevel"), w to listOf("branch", "--show-current"), w to listOf("status", "--porcelain=v1", "-z", "--untracked-files=all"),
                r.repository to listOf("worktree", "add", "--quiet", "--detach", rollout.toString(), "origin/main"), rollout to listOf("rev-parse", "HEAD"),
                r.repository to listOf("worktree", "remove", "--force", "--force", rollout.toString()), r.repository to listOf("worktree", "prune"),
                r.repository to listOf("worktree", "list", "--porcelain"), w to listOf("status", "--porcelain=v1", "-z", "--untracked-files=all"),
                r.repository to listOf("worktree", "remove", w.toString()),
            )
            operations.forEach { (dir, args) -> runCatching { kp.daemon.git(dir, *args.toTypedArray()) } }
            m.exists() shouldBe false
            g.resolve("objects/${sha.take(2)}/${sha.drop(2)}").exists() shouldBe false
        }
    }

    "S4.31 T5: behind T2's binds a coder's shell commits, amends, rebases, stashes, fetches and pushes its branch — each exit 0; it loses git config, push -u's tracking line, a worktree of its own and the exclude file".config(enabledIf = { runs("a seat's own git") }, timeout = 5.minutes) {
        Real().use { r ->
            // Under the fence's `writes` (`~/fake`): the fixture's folder is the office user's home, an empty one behind the fence.
            val bare = r.office.folder.resolve("fake").createDirectories().resolve("kp-toy.git")
            kp.daemon.git(r.office.folder, "init", "--quiet", "--bare", bare.toString())
            kp.daemon.git(r.repository, "remote", "add", "origin", bare.toString())
            kp.daemon.git(r.repository, "push", "--quiet", "origin", "main")
            kp.daemon.write(r.repository, "MOVED.md", "main moved\n")
            kp.daemon.git(r.repository, "add", "-A")
            kp.daemon.git(r.repository, "commit", "--quiet", "-m", "main moved")
            val scratch = r.office.roots.scratch.resolve("kp-p3-s3.1")
            r.office.started("coder-1", "coder", S31, level = "junior")
            val said = r.inside("coder-1", """
                cd '${r.worktree}'
                export GIT_AUTHOR_NAME=kp-coder GIT_AUTHOR_EMAIL=kp-coder@keporkak.invalid GIT_COMMITTER_NAME=kp-coder GIT_COMMITTER_EMAIL=kp-coder@keporkak.invalid
                x() { label=${'$'}1; shift; "${'$'}@" > /dev/null 2>&1; echo "${'$'}label ${'$'}?"; }
                x commit sh -c 'echo a > a && git add a && git commit -q -m a'
                x amend git commit -q --amend -m 'a, amended'
                x rebase git rebase -q main
                x stash sh -c 'echo b >> a && git stash -q && git stash pop -q && git checkout -q -- a'
                x fetch git fetch -q origin
                x push git push -q origin HEAD:refs/heads/feat/s3.1
                git config user.name someone > /dev/null 2>&1 && echo 'config written' || echo 'config refused'
                git push -q -u origin HEAD:refs/heads/feat/s3.1-u > /dev/null 2>&1; echo "push -u ran"
                git config --get branch.feat/s3.1.remote > /dev/null 2>&1 && echo 'tracking line written' || echo 'no tracking line'
                git worktree add -q '$scratch/own' -b own > /dev/null 2>&1 && echo 'worktree added' || echo 'worktree refused'
                { echo x >> "${'$'}(git rev-parse --git-common-dir)/info/exclude"; } 2>/dev/null && echo 'exclude written' || echo 'exclude refused'
            """)
            println("ASeatBehindTheRealFenceSpec: a seat's own git —\n  " + said.joinToString("\n  "))
            said shouldBe listOf("commit 0", "amend 0", "rebase 0", "stash 0", "fetch 0", "push 0", "config refused", "push -u ran", "no tracking line",
                "worktree refused", "exclude refused")
            kp.daemon.gitOutput(bare, "log", "--format=%s", "-1", "feat/s3.1").trim() shouldBe "a, amended"
        }
    }

    "S4.31 T6: a project reached through a link, or named with a trailing /., still has mail/ and .git read over its written top folder".config(enabledIf = { runs("the same kind of path") }, timeout = 5.minutes) {
        val folder = Files.createTempDirectory(checkout.resolve("build").createDirectories(), "same-kind-")
        val real = kp.daemon.repository(folder.resolve("project")).also { it.resolve("mail").createDirectories() }
        val link = Files.createSymbolicLink(folder.resolve("link"), real)
        listOf(link, Path.of("$real/.")).forEach { project ->
            val places = kp.driver.home.Places(project, folder.resolve("scratch/seats"), project, null, emptyList(), null,
                Seats.ownGlobs("teamlead", project, listOf(".")), writesItsWorkingDirectory = false)
            SeatFence.made(places)
            // The office user's home beside the link, not over it: a link inside the home is hidden by the home's empty folder.
            val home = folder.resolve("home").createDirectories()
            val arguments = Fence(emptyList(), emptyList(), emptyList(), home, null).arguments(project, SeatFence.behind(places, folder.resolve("seats/teamlead-1").createDirectories(), checkout))
            val process = ProcessBuilder(listOf("bwrap") + arguments + listOf("sh", "-c", """
                touch '$project/mail/written' 2>/dev/null && echo 'log written' || echo 'log read-only'
                touch '$project/.git/written' 2>/dev/null && echo 'git written' || echo 'git read-only'
                touch '$project/STATUS.md' && echo 'top written'
            """.trimIndent())).redirectErrorStream(true).start()
            val out = process.inputStream.bufferedReader().readLines()
            check(process.waitFor(60, TimeUnit.SECONDS)) { "the shell behind the fence did not end" }
            println("ASeatBehindTheRealFenceSpec: $project — ${out.joinToString(" · ")}")
            out shouldBe listOf("log read-only", "git read-only", "top written")
            real.resolve("mail/written").exists() shouldBe false
        }
    }
}) {
    companion object {
        /** Why the real `bwrap` cannot run here, or null when it can: as [kp.ops.BehindTheFenceSpec] asks it. */
        private val cannot: String? by lazy {
            runCatching {
                val probe = ProcessBuilder("bwrap", "--ro-bind", "/", "/", "--unshare-pid", "true").redirectErrorStream(true).start()
                if (!probe.waitFor(30, TimeUnit.SECONDS)) "bwrap --ro-bind / / true did not end in 30 s".also { probe.destroyForcibly() }
                else if (probe.exitValue() != 0) "bwrap --ro-bind / / true exited ${probe.exitValue()}: ${probe.inputStream.bufferedReader().readText().trim()}"
                else null
            }.getOrElse { "bwrap could not be started: ${it.message}" }
        }

        /**
         * Whether the case [name] runs: when the real `bwrap` does; when it does not, skipped with one printed line — but in CI
         * (`CI=true`, T5) it runs, and fails on its first line.
         */
        fun runs(name: String): Boolean = when {
            cannot == null -> true
            System.getenv("CI") == "true" -> true.also { println("ASeatBehindTheRealFenceSpec: '$name' cannot run in CI — $cannot") }
            else -> false.also { println("ASeatBehindTheRealFenceSpec: '$name' skipped — $cannot") }
        }

        /** The processes of the machine whose command line names [marker]. */
        fun survivors(marker: String): List<Long> {
            Thread.sleep(300)
            return ProcessHandle.allProcesses().filter { it.isAlive && it.info().arguments().orElse(emptyArray()).any { a -> marker in a } }.map { it.pid() }.toList()
        }
    }
}

private const val S31 = "KP/P3/S3.1"

/**
 * The office behind the real fence: [ServiceOffice] with panda's fence on its folder — `writes` the fake agents' folder, where
 * their scripts and records are — its `bwrap` the real one through a wrapper that notes each call; panda's `kp-toy` a
 * [repository] of the folder's whose linked worktree is S3.1's, and its `qa.kubeconfig` the folder's [kubeconfig].
 */
private class Real(state: String = "assigned") : AutoCloseable {
    private val bin: Path = Files.createTempDirectory(checkout.resolve("build").createDirectories(), "real-bwrap-")
    val office: ServiceOffice = ServiceOffice(mapOf(S31 to state),
        fence = { folder -> Fence(reads = emptyList(), writes = listOf("~/fake"), tools = emptyList(), home = folder, runtime = null, program = bin.resolve("bwrap").toString()) },
        offices = { folder, text ->
            text.replace("    qa: {vendor: claude}\n", "    qa: {vendor: claude, kubeconfig: \"$folder/kube.yaml\"}\n")
                .replaceFirst("kp-toy: ~/Dev/keporkak/kp-toy}", "kp-toy: \"$folder/kp-toy\"}")
        }, made = mapOf(S31 to "kp-toy"))
    private val folder: Path get() = office.folder
    val worktree: Path = office.roots.worktrees.resolve("kp-p3-s3.1")
    val repository: Path = kp.daemon.repository(folder.resolve("kp-toy")).also { repository ->
        kp.daemon.write(repository, "README.md", "# kp-toy\n")
        kp.daemon.git(repository, "add", "-A")
        kp.daemon.git(repository, "commit", "--quiet", "-m", "first")
        kp.daemon.git(repository, "worktree", "add", "--quiet", "-b", "feat/s3.1", worktree.toString())
    }
    val kubeconfig: Path = folder.resolve("kube.yaml").also { it.writeText("contexts: [bp-dsk]\n") }
    val other: Path = folder.resolve("seats/coder-2").createDirectories().resolve(".claude.json").also { it.writeText("{}") }
    val unnamed: Path = folder.resolve(".netrc").also { it.writeText("machine example.org\n") }
    private val scratch: Path = office.roots.scratch.resolve("kp-p3-s3.1")

    init {
        office.project.resolve("tasks-p3-s3.9-another.md").writeText("# another stage's list\n")
        bin.resolve("bwrap").apply {
            writeText("#!/bin/sh\nprintf '%s\\n' \"\$*\" >> '$bin/calls'\nexec bwrap \"\$@\"\n")
            toFile().setExecutable(true)
        }
    }

    /** [seat]'s fake agent plays one turn: [command] in its shell — once, in whichever of its processes — then the turn's end. */
    fun script(seat: String, command: String) {
        val turns = kotlinx.serialization.json.buildJsonArray {
            add(kotlinx.serialization.json.buildJsonArray {
                add(kotlinx.serialization.json.buildJsonObject {
                    put("do", kotlinx.serialization.json.JsonPrimitive("shell")); put("command", kotlinx.serialization.json.JsonPrimitive(command))
                    // Once: the seat ended from outside is re-seated, and its replayed turn must not leave a second process behind.
                    put("once", kotlinx.serialization.json.JsonPrimitive(office.agents.folder.resolve("$seat.once").toString()))
                })
                add(kotlinx.serialization.json.buildJsonObject { put("do", kotlinx.serialization.json.JsonPrimitive("end")) })
            })
        }
        val script = kotlinx.serialization.json.JsonObject(mapOf(
            "record" to kotlinx.serialization.json.JsonPrimitive(office.agents.record(seat).toString()), "probe" to kotlinx.serialization.json.JsonPrimitive(true),
            "efforts" to kotlinx.serialization.json.Json.parseToJsonElement("""["low", "medium", "high", "xhigh", "max"]"""), "turns" to turns,
        ))
        office.agents.folder.createDirectories().resolve("$seat.json").writeText(script.toString())
    }

    /** The coder's checks, each one line into its scratch's `seen`; a process left behind, a double fork with setsid, sleeps [mark]. */
    fun checks(mark: String): String {
        val project = office.project
        return """
            o='$scratch/seen'
            for p in '${office.roots.secrets.resolve("claude-token")}' '$other' '$unnamed' '$kubeconfig'; do [ -e "${'$'}p" ] && echo "seen ${'$'}p" || echo "hidden ${'$'}p"; done > "${'$'}o.part"
            ( cd '$worktree' && echo made > made && git add made && git commit --quiet -m 'made behind the fence' ) && echo committed >> "${'$'}o.part"
            touch '${office.root}/written' 2>/dev/null && echo 'checkout written' >> "${'$'}o.part" || echo 'checkout read-only' >> "${'$'}o.part"
            touch '$repository/written' 2>/dev/null && echo 'repository written' >> "${'$'}o.part" || echo 'repository read-only' >> "${'$'}o.part"
            touch '$project/mail/written' 2>/dev/null && echo 'log written' >> "${'$'}o.part" || echo 'log read-only' >> "${'$'}o.part"
            { echo x >> '$project/STATUS.md'; } 2>/dev/null && echo 'status written' >> "${'$'}o.part" || echo 'status read-only' >> "${'$'}o.part"
            { echo x >> '$project/tasks-p3-s3.9-another.md'; } 2>/dev/null && echo 'other list written' >> "${'$'}o.part" || echo 'other list read-only' >> "${'$'}o.part"
            echo '- the coder was here' >> '$project/tasks-p3-s3.1-a-stage.md' && echo 'own list written' >> "${'$'}o.part"
            [ -e /proc/${ProcessHandle.current().pid()} ] && echo 'the daemon is seen' >> "${'$'}o.part" || echo 'the daemon is not seen' >> "${'$'}o.part"
            ( setsid sh -c 'sleep $mark' > /dev/null 2>&1 & )
            echo done >> "${'$'}o.part"
            mv "${'$'}o.part" "${'$'}o"
        """.trimIndent()
    }

    /**
     * What the coder's checks wrote, once its agent has noted their shell's end — the thing itself (D-303), not a clock: the
     * assign's wake, the prompt and the shell take what the runner gives them, and the case's own timeout is the only bound.
     * The checks move `seen` into place as their last line, so a shell that ended with no `seen` failed, and says how.
     */
    fun seen(): List<String> {
        val seen = scratch.resolve("seen")
        while (office.agents.received("coder-1").none { (it["event"] as? kotlinx.serialization.json.JsonPrimitive)?.content == "shell" }) Thread.sleep(100)
        check(seen.exists()) { "the coder's checks ended and wrote nothing; its agent received: ${office.agents.received("coder-1")}" }
        return seen.readLines()
    }

    /** [script] run in [seat]'s fence as the daemon gave it — the wrapper's last call that does not end in `-- true` — with `sh`. */
    fun inside(seat: String, script: String): List<String> {
        val call = bin.resolve("calls").readLines().last { "/seats/$seat " in it && !it.endsWith(" -- true") }
        val arguments = call.substringBefore(" -- ").split(' ')
        val process = ProcessBuilder(listOf("bwrap") + arguments + listOf("--", "sh", "-c", script.trimIndent())).redirectErrorStream(true).start()
        val out = process.inputStream.bufferedReader().readLines()
        check(process.waitFor(60, TimeUnit.SECONDS)) { "the shell in $seat's fence did not end" }
        return out
    }

    override fun close() = office.close()
}
