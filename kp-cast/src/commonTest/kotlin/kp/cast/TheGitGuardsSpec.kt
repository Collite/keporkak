package kp.cast

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import okio.Path

/**
 * Flag 6 (KT-a S2.2 T3; S2.1's found line 11): every call of git by the program shuts off what the user's configuration
 * can add to its output or to its commit. Here the user's configuration is the spec's own `HOME/.gitconfig`: it shows
 * signatures in the log, signs every commit with a `gpg` that cannot sign, runs hooks that fail from its own hooks
 * folder, names a commit template, a comment character and quoted paths. The history reads the same records with it as
 * without it, and each command writes the same commit.
 */
class TheGitGuardsSpec : FunSpec({
    val design = Writes.design
    val h = hashOf(design)

    /** The user's configuration, written under [folder]`/home`; that folder. */
    fun home(folder: Path): Path {
        val home = folder / "home"
        val shell = "#!/bin/sh\n"
        home.write("hooks/pre-commit", "${shell}echo pre-commit >> $home/hooked\nexit 1\n")
        home.write("hooks/prepare-commit-msg", "${shell}echo prepare-commit-msg >> $home/hooked\nexit 1\n")
        home.write("hooks/commit-msg", "${shell}echo commit-msg >> $home/hooked\nexit 1\n")
        home.write("hooks/post-commit", "${shell}echo post-commit >> $home/hooked\n")
        // The user's gpg: it says a signature is good, on the lines git prints into the log; it cannot sign.
        home.write("gpg", "${shell}for a in \"\$@\"; do [ \"\$a\" = --verify ] && { echo 'gpg: Good signature from someone' >&2; echo '[GNUPG:] GOODSIG 1 someone'; exit 0; }; done\nexit 1\n")
        // The spec's own signer, for a signed commit in the history.
        home.write("sign", "${shell}cat >/dev/null\necho '[GNUPG:] SIG_CREATED D' >&2\nprintf -- '-----BEGIN PGP SIGNATURE-----\\n\\nc29tZW9uZQ==\\n-----END PGP SIGNATURE-----\\n'\n")
        home.write("template", "A line of the template.\n")
        home.write(
            ".gitconfig",
            "[log]\n\tshowSignature = true\n[commit]\n\tgpgSign = true\n\ttemplate = $home/template\n" +
                "[core]\n\thooksPath = $home/hooks\n\tcommentChar = R\n\tquotePath = true\n[gpg]\n\tprogram = $home/gpg\n",
        )
        listOf("hooks/pre-commit", "hooks/prepare-commit-msg", "hooks/commit-msg", "hooks/post-commit", "gpg", "sign").forEach {
            runProgram(Call("chmod", listOf("+x", "$home/$it"), "$home")).exit shouldBe 0
        }
        return home
    }

    test("the history reads the same records with the user's configuration as without it, a signed commit among them") {
        withProject { repo, folder ->
            val home = home(folder)
            repo.write("kt/design.md", design)
            repo.commit()
            val who = listOf("GIT_AUTHOR_NAME=someone", "GIT_AUTHOR_EMAIL=${Repos.OWNER}", "GIT_COMMITTER_NAME=someone", "GIT_COMMITTER_EMAIL=${Repos.OWNER}")
            repo.git("-c", "gpg.program=$home/sign", "commit", "-q", "-S", "--allow-empty", "-m", "signed", "-m", "Ratified: kt/design.md $h", environment = who)
            repo.git("cat-file", "-p", "HEAD").lines().any { it.startsWith("gpgsig ") } shouldBe true

            val plain = readHistory("${repo.folder}", Writes.runner())
            readHistory("${repo.folder}", Writes.runner(home)) shouldBe plain
            plain.first().trailers shouldBe listOf(Trailer("Ratified", "kt/design.md $h"))
            command(folder, "marks", "kt/design.md", runner = Writes.runner(home)) shouldBe command(folder, "marks", "kt/design.md")
        }
    }

    test("ratify, reopen and grant each write the same commit with the user's configuration: no hook, no signature, no template") {
        withProject { repo, folder ->
            val home = home(folder)
            val user = Writes.runner(home)
            repo.write("kt/design.md", design)
            repo.commit()

            command(folder, "ratify", "kt/design.md", runner = user).exit shouldBe 0
            repo.written().message shouldBe "Ratified: 1 path(s)\n\nRatified: kt/design.md $h"
            repo.git("cat-file", "-p", "HEAD") shouldNotContain "gpgsig"

            command(folder, "reopen", "kt/design.md", runner = user).exit shouldBe 0
            repo.written().message shouldBe "Reopened: 1 path(s)\n\nReopened: kt/design.md"
            repo.git("cat-file", "-p", "HEAD") shouldNotContain "gpgsig"

            command(folder, "grant", "KT-a", "project-repo", runner = user).exit shouldBe 0
            repo.written().message shouldBe "Granted: KT-a project-repo\n\nGranted: KT-a project-repo"
            repo.written().changed shouldBe listOf("kt/grants.yaml")
            repo.git("cat-file", "-p", "HEAD") shouldNotContain "gpgsig"

            disk.exists(home / "hooked") shouldBe false
            command(folder, "marks", "kt/design.md", runner = user).printed.single() shouldBe
                "kt/design.md $h reopened ${repo.git("rev-parse", "HEAD^").trim().take(12)}"
        }
    }
})
