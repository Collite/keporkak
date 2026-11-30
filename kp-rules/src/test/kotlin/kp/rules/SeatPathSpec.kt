package kp.rules

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

/**
 * S3.17 T2 — `pool/offices.yaml`'s `seat_path` (contracts.md §9, Amendment 54): the folders of an office's build tools, as
 * the daemon's load reads them, for the next developer. The cases both validators share are `ASeatCanBuildSpec`'s.
 */
class SeatPathSpec : StringSpec({
    "master's dsk names mise's shims, as written; panda, which leaves the key out, names none" {
        val offices = (Rules.load(filesOnMaster()) as Loaded.Valid).ruleSet.pool.offices
        offices.getValue("dsk").seatPath shouldBe listOf("~/.local/share/mise/shims")
        offices.getValue("panda").seatPath shouldBe emptyList()
    }

    "an empty list passes; a null, a list with an item that is no text, and a folder of another user's home are problems" {
        problemsAfter("pool/offices.yaml", "seat_path: [\"~/.local/share/mise/shims\"]", "seat_path: []") shouldBe emptyList()
        problemsAfter("pool/offices.yaml", "seat_path: [\"~/.local/share/mise/shims\"]", "seat_path:") shouldBe listOf("pool/offices.yaml: dsk: seat_path must be a list of folders")
        problemsAfter("pool/offices.yaml", "seat_path: [\"~/.local/share/mise/shims\"]", "seat_path: [\"/opt/tools\", 5]") shouldBe
            listOf("pool/offices.yaml: dsk: seat_path must be a list of folders")
        problemsAfter("pool/offices.yaml", "seat_path: [\"~/.local/share/mise/shims\"]", "seat_path: [\"~kp/tools\", \"~/\", \"/\"]") shouldBe
            listOf("pool/offices.yaml: dsk: seat_path: '~kp/tools' is neither absolute nor ~/…")
    }
})
