package kp.ops

import io.kotest.core.spec.style.FreeSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kp.facts.Answer
import kp.facts.RecordedGitHub

/**
 * KP/P4/S4.24 T2 — `tag.create` (contracts.md §7, Amendment 97): as `kp-merger`, on the stage's repository, the tag the
 * stage's last good build named, at the merge's commit. The seam is `kp-ops`'s performer on a local GitHub of the spec's —
 * the Apps' endpoints ([FakeApps]) and the repository's refs ([RecordedGitHub]); no request leaves the machine.
 */
class TagCreateSpec : FreeSpec({
    val merger = App("kp-merger", 5849229, 184045472)
    val at = StageOnGitHub("TOY/P0/S0.2", "Collite/kp-toy", "feat/toy-kp-toy-p0-s0.2-smoke")
    val commit = "0c6b33afb43dd4addb3147ad73edf4c53087a17a"
    val other = "83a09916860abd43cc175ba39c2f8d9afe2b6d46"
    val ref = "/repos/Collite/kp-toy/git/ref/tags/v0.2.0"
    val refs = "/repos/Collite/kp-toy/git/refs"

    fun withToy(test: (RecordedGitHub, FakeApps, TagCreate) -> Unit) {
        val keys = tempdir().toPath()
        val server = RecordedGitHub.local()
        val github = RecordedGitHub(server)
        val apps = FakeApps(server, keys).also { it.add(KP_MERGER) }
        server.start()
        try {
            test(github, apps, TagCreate(GitHubApps(keys, github.api), merger, github.api))
        } finally {
            server.stop(0)
        }
    }

    fun pointing(sha: String, type: String = "commit") = """{"ref": "refs/tags/v0.2.0", "object": {"sha": "$sha", "type": "$type"}}"""

    "a tag that is not there is made at the merge's commit, as kp-merger with a token for contents alone: ok, naming it" {
        withToy { github, apps, tag ->
            github.onRequests("GET", ref, Answer(404, """{"message": "Not Found"}"""))
            github.onRequests("POST", refs, Answer(201, pointing(commit)))

            tag.perform(at, commit, "v0.2.0") shouldBe Performed.Ok(mapOf("tag" to "v0.2.0"))
            val made = github.requests.single { it.method == "POST" }
            Json.parseToJsonElement(made.body).jsonObject.mapValues { it.value.jsonPrimitive.content } shouldBe mapOf("ref" to "refs/tags/v0.2.0", "sha" to commit)
            apps.issued.map { "${it.app.identity} ${it.repositories} ${it.permissions}" } shouldBe listOf("kp-merger [kp-toy] {contents=write}")
        }
    }

    "a tag there already at the merge's commit is ok, and GitHub is asked to change nothing — an annotated one by the commit it points at" {
        withToy { github, _, tag ->
            github.onRequests("GET", ref, Answer(200, pointing(commit)))
            tag.perform(at, commit, "v0.2.0") shouldBe Performed.Ok(mapOf("tag" to "v0.2.0"))

            github.onRequests("GET", ref, Answer(200, pointing("1111111111111111111111111111111111111111", "tag")))
            github.onRequests("GET", "/repos/Collite/kp-toy/git/tags/1111111111111111111111111111111111111111", Answer(200, """{"object": {"sha": "$commit", "type": "commit"}}"""))
            tag.perform(at, commit, "v0.2.0") shouldBe Performed.Ok(mapOf("tag" to "v0.2.0"))
            github.requests.filter { it.method != "GET" }.shouldBeEmpty()
        }
    }

    "a tag there at another commit is failed, naming both, and GitHub is asked to change nothing" {
        withToy { github, _, tag ->
            github.onRequests("GET", ref, Answer(200, pointing(other)))

            tag.perform(at, commit, "v0.2.0") shouldBe Performed.Failed("the tag v0.2.0 of Collite/kp-toy is at $other, not at the merge's commit $commit")
            github.requests.filter { it.method != "GET" }.shouldBeEmpty()
        }
    }

    "no merge that ended ok, or no built tag: failed, and nothing is asked of GitHub — not even a token" {
        withToy { github, apps, tag ->
            tag.perform(at, null, "v0.2.0") shouldBe Performed.Failed("no git.merge of TOY/P0/S0.2 ended ok: there is no commit to tag — GitHub was asked nothing")
            tag.perform(at, commit, null) shouldBe Performed.Failed("no release.build of TOY/P0/S0.2 ended ok: there is no tag to make — GitHub was asked nothing")
            github.requests.shouldBeEmpty()
            apps.issued.shouldBeEmpty()
        }
    }

    "a tag's name that is no ref name git takes is failed before any call" {
        withToy { github, apps, tag ->
            for (name in listOf("v0..2", "v 0.2", "v0.2.lock", "v0.2/", "v0.2~1", "")) {
                tag.perform(at, commit, name) shouldBe Performed.Failed("'$name' is no ref name git takes as refs/tags/$name — GitHub was asked nothing")
            }
            github.requests.shouldBeEmpty()
            apps.issued.shouldBeEmpty()
        }
    }

    "GitHub's refusal of the ref is failed with what it said, and no token is in any reason" {
        withToy { github, apps, tag ->
            github.onRequests("GET", ref, Answer(404, """{"message": "Not Found"}"""))
            github.onRequests("POST", refs, Answer(422, """{"message": "Reference already exists"}"""), Answer(403, """{"message": "Resource not accessible by integration"}"""))

            val refused = tag.perform(at, commit, "v0.2.0")
            refused shouldBe Performed.Failed("GitHub answered 422 to POST $refs: Reference already exists")
            val forbidden = tag.perform(at, commit, "v0.2.0") as Performed.Failed
            forbidden.reason shouldContain "403"
            apps.issued.forEach { issued -> (refused as Performed.Failed).reason shouldNotContain issued.token; forbidden.reason shouldNotContain issued.token }
        }
    }
})
